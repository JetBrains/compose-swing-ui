// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.node.NODE_PACKAGE_NAME
import org.jetbrains.compose.swing.rules.core.node.isReceiver
import org.jetbrains.compose.swing.rules.psi.isJdkUiDeclaration
import org.jetbrains.compose.swing.rules.runtime.ExecutionSite
import org.jetbrains.compose.swing.rules.runtime.ExecutionSites
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid

/**
 * Reports a call of `add`, `remove`, `removeAll`, `setLayout` or `setComponentZOrder` that resolves to
 * `java.awt.Container`, in composable code and in the `update` lambda of a node.
 *
 * Composable code is the body of a composable function or lambda, a lambda passed to an inline function from
 * there, and the lambdas of `SideEffect`, `DisposableEffect`, `LaunchedEffect` and `produceState`. A callback
 * such as `onClick` or a listener, a lambda handed to another thread or dispatcher, and a node `factory` are not
 * composable code, so a container built there is not reported.
 *
 * A call counts when it is on a `java.awt.Container` or a subclass such as `JPanel` or `JMenu`.
 * The method must be declared in the JDK's `java.awt` or `javax.swing` packages or be an override
 * of one. A method of the same name on another type, such as a list's `add`, or one that a library class declares
 * itself, is not reported. An assignment to the `layout` property is the same call as `setLayout` and is reported
 * too. Hosts can list other functions that change a Swing container's children by fully qualified name in
 * `additionalReportedFunctions`. An override with an empty body or one that only returns a parameter leaves
 * the tree unchanged when it is final, or when a direct call's receiver is an unqualified constructor call, whose
 * type is exact.
 *
 * Setting the layout of the node being updated, through the resolved receiver of a `set`, `update`, `reconcile`
 * or `reconcileWithChildren` block (implicit, `this`, or the scope's `component`), is not reported: the layout is
 * the node's own configuration and not part of the composition's record of its children.
 *
 * A child added or removed by hand puts the component tree out of step with the composition's record of the node's
 * children. Declare children in the node's content block. A wrapped Swing widget can manage its own internal
 * children.
 *
 * The rule resolves calls, so it runs only under the type-resolving detekt tasks, and a call that does not resolve
 * is never reported.
 */
internal object SwingComponentTreeChangedInComposition : ComposeSwingRule {
    override val id: String = "SwingComponentTreeChangedInComposition"
    override val description: String =
        "Composable code should not add, remove or lay out the children of a Swing container by hand"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Error
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val CALLS = setOf("add", "remove", "removeAll", "setLayout", "setComponentZOrder")

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            private val additionalReportedFunctions = AdditionalReportedFunctions(config)

            override fun visitCallExpression(expression: KtCallExpression) {
                if (expression.calleeExpression?.text !in CALLS &&
                    !additionalReportedFunctions.mayMatch(expression)
                ) {
                    return
                }
                if (analyze(expression) { changesTree(expression, additionalReportedFunctions) }) {
                    reporter.report(expression, TREE_CHANGED_MESSAGE)
                }
            }

            override fun visitBinaryExpression(expression: KtBinaryExpression) {
                val target = expression.layoutAssignmentTarget() ?: return
                if (analyze(expression) { setsLayout(target, expression) }) {
                    reporter.report(expression, TREE_CHANGED_MESSAGE)
                }
            }
        }

    private fun KtBinaryExpression.layoutAssignmentTarget(): KtExpression? {
        val target = left?.let { KtPsiUtil.safeDeparenthesize(it) }
        val name = (target as? KtQualifiedExpression)?.selectorExpression ?: target
        val assignsLayout = (name as? KtNameReferenceExpression)?.getReferencedName() == "layout"
        return target.takeIf { operationToken == KtTokens.EQ && assignsLayout }
    }

    private fun KaSession.changesTree(
        call: KtCallExpression,
        additionalReportedFunctions: AdditionalReportedFunctions,
    ): Boolean {
        val resolved = call.resolveToCall()?.successfulFunctionCallOrNull()
        val function = resolved?.symbol as? KaNamedFunctionSymbol ?: return false
        val member: KaCallableMemberCall<*, *> = resolved
        val receiver = member.partiallyAppliedSymbol.dispatchReceiver as? KaExplicitReceiverValue
        val constructed = receiver?.expression?.let { KtPsiUtil.safeDeparenthesize(it) } as? KtCallExpression
        val exact = constructed?.resolveToCall()?.successfulFunctionCallOrNull()?.symbol is KaConstructorSymbol
        val changesTree =
            if (isContainerMember(function, exact)) {
                function.name.asString() != "setLayout" ||
                    !isOnUpdatedNode(member.partiallyAppliedSymbol.dispatchReceiver, call)
            } else {
                additionalReportedFunctions.match(this, function) != null &&
                    !isEmptyOrReturnsParameter(function.fakeOverrideOriginal, exact)
            }
        return changesTree && isComposableCode(call)
    }

    private fun KaSession.setsLayout(
        target: KtElement,
        assignment: KtBinaryExpression,
    ): Boolean {
        val access: KaCallableMemberCall<*, *>? = target.resolveToCall()?.successfulVariableAccessCall()
        val property = access?.symbol as? KaSyntheticJavaPropertySymbol
        return isContainerMember(property?.javaSetterSymbol, false) &&
            isComposableCode(assignment) &&
            !isOnUpdatedNode(access?.partiallyAppliedSymbol?.dispatchReceiver, assignment)
    }

    /**
     * Whether [dispatchReceiver], that of a call or access, is the node being updated in the block of an updater
     * call: it is the block's receiver, as the implicit receiver or a `this`, or is the `component` of the scope that
     * `reconcileWithChildren` hands its block. The layout is not part of the composition's record of the node's
     * children. A receiver that only reads the same, such as an outer container, is not the node.
     */
    private fun KaSession.isOnUpdatedNode(
        dispatchReceiver: KaReceiverValue?,
        element: KtElement,
    ): Boolean {
        val receiver = ExecutionSites.nodeUpdaterReceiver(this, element) ?: return false
        return isReceiver(dispatchReceiver, receiver) || isOnScopeComponent(dispatchReceiver, receiver)
    }

    private fun KaSession.isOnScopeComponent(
        dispatchReceiver: KaReceiverValue?,
        scope: KaSymbol,
    ): Boolean {
        val receiver = dispatchReceiver as? KaExplicitReceiverValue
        val expression = receiver?.expression?.let { KtPsiUtil.safeDeparenthesize(it) }
        val component = (expression as? KtQualifiedExpression)?.selectorExpression ?: expression
        val read: KaCallableMemberCall<*, *>? = component?.resolveToCall()?.successfulVariableAccessCall()
        val scopeComponent =
            CallableId(
                ClassId(NODE_PACKAGE_NAME, Name.identifier("ReconcileWithChildrenScope")),
                Name.identifier("component"),
            )
        return read?.symbol?.callableId == scopeComponent &&
            isReceiver(read.partiallyAppliedSymbol.dispatchReceiver, scope)
    }

    private fun KaSession.isContainerMember(
        symbol: KaCallableSymbol?,
        exactReceiver: Boolean,
    ): Boolean {
        val function = symbol as? KaNamedFunctionSymbol ?: return false
        return function.name.asString() in CALLS &&
            jdkDeclarations(function).any { isContainerClass(it.callableId?.classId) } &&
            !isEmptyOrReturnsParameter(function.fakeOverrideOriginal, exactReceiver)
    }

    private fun KaSession.isEmptyOrReturnsParameter(
        function: KaCallableSymbol,
        exactReceiver: Boolean,
    ): Boolean {
        val declaration = function.psi as? KtNamedFunction ?: return false
        val owner = function.containingDeclaration as? KaClassSymbol
        val fixed =
            exactReceiver ||
                function.modality == KaSymbolModality.FINAL ||
                owner?.modality == KaSymbolModality.FINAL
        val body = declaration.bodyExpression
        val result =
            if (body is KtBlockExpression) {
                (body.statements.singleOrNull() as? KtReturnExpression)?.returnedExpression
            } else {
                body
            }
        val reference = KtPsiUtil.deparenthesize(result) as? KtNameReferenceExpression
        val parameter = reference?.mainReference?.resolveToSymbol()?.psi
        val empty = body is KtBlockExpression && body.statements.isEmpty()
        return fixed && (empty || parameter in declaration.valueParameters)
    }

    private fun KaSession.jdkDeclarations(symbol: KaCallableSymbol): List<KaCallableSymbol> =
        (listOf(symbol) + symbol.allOverriddenSymbols).filter { declaration ->
            declaration.isJdkUiDeclaration() &&
                declaration.callableId?.classId?.packageFqName in setOf(FqName("java.awt"), FqName("javax.swing"))
        }

    private fun KaSession.isContainerClass(classId: ClassId?): Boolean =
        classId?.let { findClass(it) }?.defaultType?.isSubtypeOf(ClassId.fromString("java/awt/Container")) == true

    private fun KaSession.isComposableCode(element: KtElement): Boolean =
        ExecutionSites.of(this, element) != ExecutionSite.OUTSIDE
}

private const val TREE_CHANGED_MESSAGE =
    "This call changes a container's children or layout by hand inside composable code. " +
        "The composition keeps its own record of each node's children, so a change it did not make leaves the " +
        "component tree out of step with it, and later updates land on the wrong child or fail. " +
        "Declare children in the node's content block. When wrapping a Swing widget that creates its " +
        "own children, let the widget manage them."
