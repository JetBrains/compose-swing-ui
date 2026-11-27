// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import com.intellij.psi.tree.IElementType
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.psi.isJdkMember
import org.jetbrains.compose.swing.rules.runtime.ComposeFqNames
import org.jetbrains.compose.swing.rules.runtime.ExecutionSite
import org.jetbrains.compose.swing.rules.runtime.ExecutionSites
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Reports code in composable code or an effect that keeps or changes by hand a value a Swing state holder owns.
 *
 * The forms below are reported, each resolved:
 * - A call of `setSize`, `setLocation` or `setBounds` on a `java.awt.Window`, of `setExtendedState` on a
 *   `java.awt.Frame`, of `setText` on a `JTextComponent`, or an assignment through the Kotlin property of one of
 *   those setters, such as `window.size = size`; a call of `insertString` or `remove` on a
 *   `javax.swing.text.Document`, or the constructor of `javax.swing.undo.UndoManager`; and a read of
 *   `selectedIndex`, `selectedIndices`, `selectedRow`, `selectedRows`, `selectionPath`, `selectionPaths`,
 *   `text` or `viewPosition` off the component that has it. The callee is the JDK's own member or an override
 *   of one. Not reported is a receiver that is a local the same function holds with `remember`, such as a
 *   window the composable creates itself.
 * - A lambda of `listSelectionListener`, `treeSelectionListener`, `caretListener` or `documentListener` of the
 *   components module that assigns a delegated `State` variable, or the `value` of a `State`, from the `dot`,
 *   `mark` or `document` of the event it receives or from one of those getters, where the enclosing function also
 *   emits `ListBox`, `Table`, `Tree`, `ScrollPane`, `TextField`, `TextArea`, `Window` or `Dialog`. The assignment
 *   is reported.
 *
 * A node `update`, a callback, a listener and a lambda handed to another thread are not composable code. A call
 * that does not resolve is never reported.
 *
 * The component's state holder owns that value: it writes the user's change back and reapplies the declared
 * value on every pass, so a second copy goes stale and a setter in an effect fights the user's own change.
 *
 * The rule resolves calls and types, so it runs only under the type-resolving detekt tasks.
 */
internal object StateHolderApiBypassed : ComposeSwingRule {
    override val id: String = "StateHolderApiBypassed"
    override val description: String =
        "A value a Swing state holder owns should be read and changed through the holder"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Info
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                targets(expression) { callTargets(expression) }.forEach {
                    reporter.report(it, STATE_HOLDER_BYPASSED_MESSAGE)
                }
            }

            override fun visitBinaryExpression(expression: KtBinaryExpression) {
                if (!expression.operationToken.isAssignment()) return
                val target = expression.left ?: return
                targets(expression) { listOfNotNull(expression.takeIf { assignsSetter(it, target) }) }.forEach {
                    reporter.report(it, STATE_HOLDER_BYPASSED_MESSAGE)
                }
            }

            override fun visitSimpleNameExpression(expression: KtSimpleNameExpression) {
                val name = expression as? KtNameReferenceExpression ?: return
                targets(name) { listOfNotNull(name.takeIf { readsHolderProperty(it) }) }.forEach {
                    reporter.report(it, STATE_HOLDER_BYPASSED_MESSAGE)
                }
            }
        }

    private fun targets(
        element: KtElement,
        find: KaSession.() -> List<KtElement>,
    ): List<KtElement> = runCatching { analyze(element) { find() } }.getOrDefault(emptyList())

    private fun KaSession.callTargets(call: KtCallExpression): List<KtElement> =
        when {
            ListenerCopies.isListenerModifier(this, call) -> {
                if (isComposableCode(call)) ListenerCopies.copiesIn(this, call) else emptyList()
            }

            isComposableCode(call) && (callsSetter(call) || readsHolderGetter(call)) -> {
                listOf(call)
            }

            else -> {
                emptyList()
            }
        }

    private fun KaSession.callsSetter(call: KtCallExpression): Boolean {
        val applied = call.resolveToCall()?.successfulFunctionCallOrNull() ?: return false
        val symbol = applied.symbol
        val member: KaCallableMemberCall<*, *> = applied
        val receiver =
            (member.partiallyAppliedSymbol.dispatchReceiver ?: member.partiallyAppliedSymbol.extensionReceiver)?.type
        return if (symbol is KaConstructorSymbol) {
            symbol.containingClassId == ClassId.fromString("javax/swing/undo/UndoManager")
        } else {
            isSetter(symbol, receiver) && !HolderApi.isOwnedByComposable(this, call.receiverOf())
        }
    }

    /** Whether [target] of [assignment] writes, through a Kotlin property, a value that a setter below replaces. */
    private fun KaSession.assignsSetter(
        assignment: KtBinaryExpression,
        target: KtExpression,
    ): Boolean {
        val isOperatorCall =
            assignment.operationToken != KtTokens.EQ &&
                assignment.resolveToCall()?.successfulFunctionCallOrNull() != null
        val access = target.resolveToCall()?.successfulVariableAccessCall()
        val property = access?.symbol as? KaSyntheticJavaPropertySymbol
        if (isOperatorCall || property == null) {
            return false
        }
        val member: KaCallableMemberCall<*, *> = access
        val receiver =
            (member.partiallyAppliedSymbol.dispatchReceiver ?: member.partiallyAppliedSymbol.extensionReceiver)?.type
        val name = (target as? KtQualifiedExpression)?.selectorExpression ?: target
        return isSetter(property.javaSetterSymbol, receiver) &&
            isComposableCode(assignment) &&
            !HolderApi.isOwnedByComposable(this, name.receiverOf())
    }

    private fun KaSession.isSetter(
        symbol: KaCallableSymbol?,
        receiver: KaType?,
    ): Boolean {
        val owner =
            when ((symbol as? KaNamedFunctionSymbol)?.name?.asString()) {
                "setSize", "setLocation", "setBounds" -> "java/awt/Window"
                "setExtendedState" -> "java/awt/Frame"
                "setText" -> "javax/swing/text/JTextComponent"
                "insertString", "remove" -> "javax/swing/text/Document"
                else -> return false
            }
        return isJdkMember(symbol) && receiver?.isSubtypeOf(ClassId.fromString(owner)) == true
    }

    private fun KaSession.readsHolderGetter(call: KtCallExpression): Boolean {
        val symbol = call.resolveToCall()?.successfulFunctionCallOrNull()?.symbol
        return HolderApi.isHolderGetter(this, symbol) && !HolderApi.isOwnedByComposable(this, call.receiverOf())
    }

    private fun KaSession.readsHolderProperty(name: KtNameReferenceExpression): Boolean {
        val property = name.resolveToCall()?.successfulVariableAccessCall()?.symbol
        val assignment = name.assignmentOfTarget()
        val isSetterWrite =
            assignment != null &&
                (
                    assignment.operationToken == KtTokens.EQ ||
                        assignment.left?.let {
                            assignsSetter(
                                assignment,
                                it,
                            )
                        } == true
                )
        return !isSetterWrite &&
            HolderApi.isHolderGetter(this, property) &&
            isComposableCode(name) &&
            !HolderApi.isOwnedByComposable(this, name.receiverOf())
    }

    private fun KtNameReferenceExpression.assignmentOfTarget(): KtBinaryExpression? {
        val assigned = (parent as? KtDotQualifiedExpression)?.takeIf { it.selectorExpression === this } ?: this
        val assignment = assigned.parent as? KtBinaryExpression
        return assignment?.takeIf { it.operationToken.isAssignment() && it.left === assigned }
    }

    private fun IElementType.isAssignment(): Boolean = this == KtTokens.EQ || this in KtTokens.AUGMENTED_ASSIGNMENTS

    private fun KaSession.isComposableCode(element: KtElement): Boolean =
        ExecutionSites.of(this, element).let { it == ExecutionSite.COMPOSITION || it == ExecutionSite.EFFECT }
}

/** The shared reads of [StateHolderApiBypassed]: which JDK members a state holder replaces, and who owns a receiver. */
private object HolderApi {
    private val getters: Map<ClassId, Set<String>> =
        mapOf(
            ClassId.fromString("javax/swing/JList") to setOf("getSelectedIndex", "getSelectedIndices"),
            ClassId.fromString("javax/swing/JTable") to setOf("getSelectedRow", "getSelectedRows"),
            ClassId.fromString("javax/swing/JTree") to setOf("getSelectionPath", "getSelectionPaths"),
            ClassId.fromString("javax/swing/text/JTextComponent") to setOf("getText"),
            ClassId.fromString("javax/swing/JViewport") to setOf("getViewPosition"),
        )

    /** Whether [symbol], or the getter behind a synthetic property, is a no-argument getter of [getters]. */
    fun isHolderGetter(
        session: KaSession,
        symbol: KaCallableSymbol?,
    ): Boolean =
        with(session) {
            val getter = (symbol as? KaSyntheticJavaPropertySymbol)?.javaGetterSymbol ?: symbol
            val id = getter?.callableId
            val owner = id?.classId?.let { findClass(it) }?.defaultType
            getter is KaNamedFunctionSymbol &&
                getter.valueParameters.isEmpty() &&
                id != null &&
                owner != null &&
                isJdkMember(getter) &&
                getters.any { (type, names) -> id.callableName.asString() in names && owner.isSubtypeOf(type) }
        }

    /** Whether the `remember` lambda ends in a plain reference, so it holds a value another owner created. */
    private fun KtCallExpression.returnsExistingValue(): Boolean {
        val last =
            lambdaArguments
                .lastOrNull()
                ?.getLambdaExpression()
                ?.bodyExpression
                ?.statements
                ?.lastOrNull()
        val result = last?.let { KtPsiUtil.deparenthesize(it) }
        return result is KtNameReferenceExpression ||
            (result as? KtDotQualifiedExpression)?.selectorExpression is KtNameReferenceExpression
    }

    /** Whether the root of [receiver] is a local the function holds with `remember`, so the composable owns it. */
    fun isOwnedByComposable(
        session: KaSession,
        receiver: KtExpression?,
    ): Boolean =
        with(session) {
            var root = receiver?.let { KtPsiUtil.deparenthesize(it) }
            while (root is KtQualifiedExpression) root = root.receiverExpression.let { KtPsiUtil.deparenthesize(it) }
            val property = (root as? KtNameReferenceExpression)?.mainReference?.resolve() as? KtProperty
            val initializer =
                (property?.initializer ?: property?.delegateExpression)?.let { KtPsiUtil.deparenthesize(it) }
            val held = ((initializer as? KtQualifiedExpression)?.selectorExpression ?: initializer) as? KtCallExpression
            val id =
                held
                    ?.resolveToCall()
                    ?.successfulFunctionCallOrNull()
                    ?.symbol
                    ?.callableId
            property?.isLocal == true &&
                id?.packageName == ComposeFqNames.runtime &&
                id.callableName.asString() == "remember" &&
                !held.returnsExistingValue()
        }
}

/** The listener-copy form of [StateHolderApiBypassed]. */
private object ListenerCopies {
    private val modifiers = setOf("listSelectionListener", "treeSelectionListener", "caretListener", "documentListener")
    private val holderEmitters =
        setOf(
            "ListBox",
            "Table",
            "Tree",
            "ScrollPane",
            "TextField",
            "TextArea",
            "EditorPane",
            "TextPane",
            "Window",
            "Dialog",
        )
    private val state = ClassId.fromString("androidx/compose/runtime/State")

    fun isListenerModifier(
        session: KaSession,
        call: KtCallExpression,
    ): Boolean =
        with(session) {
            val id =
                call
                    .resolveToCall()
                    ?.successfulFunctionCallOrNull()
                    ?.symbol
                    ?.callableId
            id?.packageName?.asString() == "org.jetbrains.compose.swing.components.modifier.listener" &&
                id.callableName.asString() in modifiers
        }

    /** The assignments in the lambda of [call] that copy an event or holder value into state. */
    fun copiesIn(
        session: KaSession,
        call: KtCallExpression,
    ): List<KtElement> {
        val lambdas = call.valueArguments.mapNotNull { it.getArgumentExpression() as? KtLambdaExpression }
        if (lambdas.isEmpty() || !emitsHolderComponent(session, call)) return emptyList()
        return lambdas.flatMap { lambda ->
            lambda.collectDescendantsOfType<KtBinaryExpression> {
                it.operationToken == KtTokens.EQ &&
                    writesState(session, it.left) &&
                    copiesValue(session, it.right, lambda)
            }
        }
    }

    private fun emitsHolderComponent(
        session: KaSession,
        call: KtCallExpression,
    ): Boolean =
        with(session) {
            call
                .getStrictParentOfType<KtNamedFunction>()
                ?.collectDescendantsOfType<KtCallExpression> { emitter ->
                    emitter.calleeExpression?.text in holderEmitters &&
                        emitter
                            .resolveToCall()
                            ?.successfulFunctionCallOrNull()
                            ?.symbol
                            ?.callableId
                            ?.packageName
                            ?.asString()
                            ?.startsWith("org.jetbrains.compose.swing") == true
                }?.isNotEmpty() == true
        }

    private fun writesState(
        session: KaSession,
        target: KtExpression?,
    ): Boolean =
        with(session) {
            when (val left = target?.let { KtPsiUtil.deparenthesize(it) }) {
                is KtNameReferenceExpression -> {
                    val delegate = (left.mainReference.resolve() as? KtProperty)?.delegateExpression
                    delegate?.expressionType?.isSubtypeOf(state) == true
                }

                is KtDotQualifiedExpression -> {
                    (left.selectorExpression as? KtNameReferenceExpression)?.getReferencedName() == "value" &&
                        left.receiverExpression.expressionType?.isSubtypeOf(state) == true
                }

                else -> {
                    false
                }
            }
        }

    private fun copiesValue(
        session: KaSession,
        value: KtExpression?,
        lambda: KtLambdaExpression,
    ): Boolean =
        with(session) {
            val eventName =
                lambda.functionLiteral.valueParameters
                    .singleOrNull()
                    ?.name ?: "it"
            val names =
                listOfNotNull(value as? KtNameReferenceExpression) +
                    value?.collectDescendantsOfType<KtNameReferenceExpression>().orEmpty()
            names.any { name ->
                val isSelector = (name.parent as? KtQualifiedExpression)?.selectorExpression === name
                val eventValue =
                    (name.parent as? KtQualifiedExpression)?.selectorExpression as? KtNameReferenceExpression
                val isEvent =
                    name.getReferencedName() == eventName &&
                        !isSelector &&
                        eventValue?.getReferencedName() in setOf("dot", "mark", "document") &&
                        name.getStrictParentOfType<KtFunctionLiteral>() === lambda.functionLiteral
                val getterCall = (name.parent as? KtCallExpression)?.takeIf { it.calleeExpression === name }
                isEvent ||
                    HolderApi.isHolderGetter(
                        session,
                        getterCall?.resolveToCall()?.successfulFunctionCallOrNull()?.symbol
                            ?: name.resolveToCall()?.successfulVariableAccessCall()?.symbol,
                    )
            }
        }
}

private fun KtElement.receiverOf(): KtExpression? =
    (parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === this }?.receiverExpression

private const val STATE_HOLDER_BYPASSED_MESSAGE =
    "This copies or writes a value that a Swing state holder already owns, so the two can disagree after a " +
        "sort, a filter or a change the user makes. Pass the state holder to the component and read or change " +
        "the value there."
