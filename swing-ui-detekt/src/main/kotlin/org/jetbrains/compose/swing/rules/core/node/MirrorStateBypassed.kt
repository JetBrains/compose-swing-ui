// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.node

import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.RuleFinding
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis
import org.jetbrains.kotlin.psi.psiUtil.startOffset

/**
 * Reports a `SwingNode` or `MenuNode` that binds a value of its component by hand, in a composable that uses no
 * `MirrorState`.
 *
 * A listener is a lambda passed to a call whose name ends in `Listener`, such as the `actionListener` modifier or
 * an `addItemListener` call in an `init` block, anywhere in the node call. A property is a Kotlin or Java property
 * of a `java.awt.Component`, where `isSelected`, `getSelected` and `setSelected` name the same one. The composable
 * that holds the node call is its nearest enclosing named function. Only the first shape below needs an `update`
 * lambda literal.
 *
 * Each shape is reported, at the write that the composition makes.
 * - The `update` of the node writes a property of its component in a `set` or `update` block, by assignment, as in
 * `isSelected = it` or `if (isSelected != it) isSelected = it`, or by a setter call, and a listener of the node
 * reads that property, by a property access or a getter call, and then either assigns it to snapshot state, a
 * delegated `MutableState` variable or the `value` of a `MutableState`, or passes it as an argument to a call of a
 * value of a function type. The report is at the write in `update`.
 * - A listener of the node assigns snapshot state from a read of a property, and a `SideEffect` or `LaunchedEffect`
 * of the composable writes that property from that same state on the component that the factory of the node answers
 * with, when it is a single name of a `val`. The report is at the assignment in the listener. A write through any
 * other receiver is not known to address that component and is not reported.
 *
 * Never reported are
 * - a composable that calls `rememberMirrorState`, `declare`, `applyMirror` or `report` on a `MirrorState`, or any
 * member of `MirrorState`, anywhere in its body, which includes a write inside `MirrorState.write`,
 * - a property that no listener of the node reads, such as a node whose listener reads the position of a mouse event
 * and whose `update` pushes a rating in, since the component never changes that property itself,
 * - a listener that reads the property and neither assigns it to snapshot state nor passes it to a function value,
 * - a state that is assigned in a listener from something other than a property of a component, and
 * - a node whose call, listener, property or type does not resolve.
 *
 * A widget that the user can change is a second writer of its own property. Listening for the change, copying it
 * into state and writing it back from `update` rebuilds what the mirror does, without the part that tells the
 * composition's write from the user's. Wrapping a library component needs none of this: its wrapper already holds a
 * mirror, so a value passed in and a callback passed out are all the caller writes.
 *
 * The rule resolves calls, symbols and types, so it runs only under the type-resolving tasks (`detektMain`,
 * `detektTest`, `detektTestFixtures`).
 */
internal object MirrorStateBypassed : ComposeSwingRule {
    override val id: String = "MirrorStateBypassed"
    override val description: String =
        "A node should not copy a value its component changes into state and write it back by hand"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                if (!expression.mayBeNodeCall()) return
                analyze(expression) { findingsIn(expression) }.forEach { reporter.report(it.entity, it.message) }
            }
        }

    private fun KaSession.findingsIn(call: KtCallExpression): List<RuleFinding> {
        val node = nodeUpdate(call)
        val isNode = node != null || call.resolveToCall()?.successfulFunctionCallOrNull()?.isNodeCall() == true
        val scope = call.getParentOfType<KtNamedFunction>(true)
        if (!isNode || scope == null || usesMirror(scope)) return emptyList()
        val listeners = with(ListenerScan) { listenersIn(call) }
        val component = nodeCallWithFactory(call)?.second?.let { builtComponent(it) }
        return (updateFindings(node, listeners) + effectFindings(scope, listeners, component)).distinctBy { it.entity }
    }

    /** Whether [scope] calls anything of the mirror: its factory, its declaration, its report or a member. */
    private fun KaSession.usesMirror(scope: KtNamedFunction): Boolean =
        scope.collectDescendantsOfType<KtCallExpression>().any { call ->
            val resolved = call.resolveToCall()?.successfulFunctionCallOrNull() ?: return@any false
            val id = resolved.symbol.callableId ?: return@any false
            val name = id.callableName.asString()
            val mirrorCall =
                name in setOf("rememberMirrorState", "declare", "applyMirror", "report") &&
                    (name != "report" || onMirrorState(resolved))
            id.packageName == NODE_PACKAGE_NAME && (id.classId == MIRROR_STATE || mirrorCall)
        }

    /** Whether [call] is made on a `MirrorState`, as a member or an extension. */
    private fun KaSession.onMirrorState(call: KaCallableMemberCall<*, *>): Boolean {
        val receiver = call.partiallyAppliedSymbol.dispatchReceiver ?: call.partiallyAppliedSymbol.extensionReceiver
        return receiver?.type?.isSubtypeOf(MIRROR_STATE) == true
    }

    /** The writes in the `set` and `update` blocks of [node] of a property that a listener reads and reports. */
    private fun KaSession.updateFindings(
        node: NodeUpdate?,
        listeners: List<NodeListener>,
    ): List<RuleFinding> {
        val reported = listeners.flatMap { it.reads }.toSet()
        return node
            ?.blocks
            .orEmpty()
            .flatMap { updater ->
                with(ComponentProperties) {
                    componentWrites(updater.block) { dispatch, extension ->
                        isOnUpdater(dispatch, extension, updater.receiver)
                    }
                }
            }.filter { it.key in reported }
            .distinctBy { it.key }
            .map { RuleFinding(entity = it.site, message = MIRROR_STATE_BYPASSED_MESSAGE) }
    }

    /**
     * The immutable variable that [factory] answers with when its only statement is a name, which is the one
     * component an effect can address; null when the factory builds it or answers otherwise.
     */
    private fun KaSession.builtComponent(factory: KtLambdaExpression): KaSymbol? {
        val statement = factory.bodyExpression?.statements?.singleOrNull()
        val name = statement?.let { KtPsiUtil.safeDeparenthesize(it) }
        return (name as? KtNameReferenceExpression)
            ?.mainReference
            ?.resolveToSymbol()
            ?.takeIf { (it as? KaVariableSymbol)?.isVal == true }
    }

    /**
     * The listener assignments whose state a `SideEffect` or `LaunchedEffect` of [scope] writes back to [component],
     * the variable the node's factory answers with. A write to anything else is not known to address the same one.
     */
    private fun KaSession.effectFindings(
        scope: KtNamedFunction,
        listeners: List<NodeListener>,
        component: KaSymbol?,
    ): List<RuleFinding> {
        val copies = listeners.flatMap { it.copies }
        if (copies.isEmpty() || component == null) return emptyList()
        val writes =
            effectLambdas(scope)
                .flatMap { effect ->
                    with(ComponentProperties) {
                        componentWrites(effect) { dispatch, extension -> isOnComponent(dispatch, extension) }
                    }
                }.filter { write ->
                    (write.receiver?.let { KtPsiUtil.safeDeparenthesize(it) } as? KtNameReferenceExpression)
                        ?.mainReference
                        ?.resolveToSymbol() == component
                }
        return copies
            .filter { copy ->
                writes.any { write ->
                    write.key in copy.keys &&
                        write.value?.let { value ->
                            with(ComponentProperties) { references(value) }.any {
                                it.mainReference.resolveToSymbol() ==
                                    copy.state
                            }
                        } == true
                }
            }.map { RuleFinding(entity = it.site, message = MIRROR_STATE_BYPASSED_MESSAGE) }
    }

    private fun KaSession.effectLambdas(scope: KtNamedFunction): List<KtLambdaExpression> =
        scope
            .collectDescendantsOfType<KtCallExpression>()
            .filter { call ->
                val id =
                    call
                        .resolveToCall()
                        ?.successfulFunctionCallOrNull()
                        ?.symbol
                        ?.callableId
                id != null && id.packageName == FqName("androidx.compose.runtime") &&
                    id.callableName.asString() in setOf("SideEffect", "LaunchedEffect")
            }.flatMap { lambdaArguments(it) }
}

private val MIRROR_STATE: ClassId = ClassId(NODE_PACKAGE_NAME, Name.identifier("MirrorState"))

/**
 * A listener lambda of a node: the keys of the component properties it hands on, as an argument of a call of a
 * function value or in a copy, and the [copies] of component values it makes into snapshot state.
 */
private class NodeListener(
    val reads: Set<String>,
    val copies: List<StateCopy>,
)

/** An assignment [site] in a listener that sets [state] from a read of the properties [keys] of a component. */
private class StateCopy(
    val site: KtBinaryExpression,
    val state: KaSymbol,
    val keys: Set<String>,
)

/** A write of the property [key] of a component at [site], of [value] and through [receiver] when it names them. */
private class PropertyWrite(
    val site: KtExpression,
    val key: String,
    val value: KtExpression?,
    val receiver: KtExpression?,
)

/** The lambda literals that [call] passes as arguments, inside or outside its parentheses. */
private fun lambdaArguments(call: KtCallExpression): List<KtLambdaExpression> =
    call.valueArguments.mapNotNull { argument ->
        argument.getArgumentExpression()?.let { KtPsiUtil.safeDeparenthesize(it) } as? KtLambdaExpression
    }

/** The listeners a node call registers, and what each does with the value it reads. */
private object ListenerScan {
    fun KaSession.listenersIn(call: KtCallExpression): List<NodeListener> =
        call
            .collectDescendantsOfType<KtCallExpression>()
            .filter { registersListener(it) }
            .flatMap { lambdaArguments(it) }
            .map { listenerOf(it) }

    private fun KaSession.registersListener(call: KtCallExpression): Boolean {
        val name = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return false
        return name.endsWith("Listener") && call.resolveToCall()?.successfulFunctionCallOrNull() != null
    }

    private fun KaSession.listenerOf(lambda: KtLambdaExpression): NodeListener =
        with(ComponentProperties) {
            val copies =
                lambda
                    .collectDescendantsOfType<KtBinaryExpression> { KtPsiUtil.isAssignment(it) }
                    .mapNotNull { stateCopy(it, lambda) }
            val passed =
                lambda
                    .collectDescendantsOfType<KtCallExpression>()
                    .filter { callsFunctionValue(it) }
                    .flatMap { call -> call.valueArguments.mapNotNull { it.getArgumentExpression() } }
                    .flatMap { componentReads(it, lambda) }
            NodeListener(reads = passed.toSet() + copies.flatMap { it.keys }, copies = copies)
        }

    private fun KaSession.stateCopy(
        assignment: KtBinaryExpression,
        listener: KtLambdaExpression,
    ): StateCopy? {
        val target = assignment.left?.let { KtPsiUtil.safeDeparenthesize(it) }
        val right = assignment.right
        val state = target?.let { stateSymbol(it) }
        return if (right != null && state != null) {
            StateCopy(assignment, state, with(ComponentProperties) { componentReads(right, listener) })
        } else {
            null
        }
    }

    /** The variable that holds the snapshot state [target] assigns, or null when [target] assigns no state. */
    private fun KaSession.stateSymbol(target: KtExpression): KaSymbol? {
        val delegated = (target as? KtNameReferenceExpression)?.mainReference?.resolveToSymbol()
        val delegate = (delegated?.psi as? KtProperty)?.delegateExpression
        val qualified = target as? KtDotQualifiedExpression
        val selector = (qualified?.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
        val receiver = qualified?.receiverExpression as? KtNameReferenceExpression
        val mutableState = ClassId.fromString("androidx/compose/runtime/MutableState")
        return if (delegate?.expressionType?.isSubtypeOf(mutableState) == true) {
            delegated
        } else {
            receiver
                ?.takeIf { selector == "value" && it.expressionType?.isSubtypeOf(mutableState) == true }
                ?.mainReference
                ?.resolveToSymbol()
        }
    }

    private fun KaSession.callsFunctionValue(call: KtCallExpression): Boolean {
        val resolved = call.resolveToCall()?.successfulFunctionCallOrNull() ?: return false
        val member: KaCallableMemberCall<*, *> = resolved
        val callee = resolved.symbol.callableId
        val onFunction =
            member.partiallyAppliedSymbol.dispatchReceiver
                ?.type
                ?.fullyExpandedType is KaFunctionType
        return callee?.callableName?.asString() == "invoke" && onFunction
    }
}

/** The reads and writes of properties of a `java.awt.Component`, matched by a key that ignores the accessor form. */
private object ComponentProperties {
    /**
     * The keys of the component properties [scope] reads, in [listener]. A read through a name declared outside
     * [listener] addresses a component the listener captured, not the one it was registered on.
     */
    fun KaSession.componentReads(
        scope: KtExpression,
        listener: KtLambdaExpression,
    ): Set<String> =
        references(scope).mapNotNullTo(mutableSetOf()) { reference ->
            val access = reference.resolveToCall()?.successfulVariableAccessCall() ?: return@mapNotNullTo null
            val member: KaCallableMemberCall<*, *> = access
            (access.symbol as? KaPropertySymbol)
                ?.takeIf {
                    isOnComponent(
                        member.partiallyAppliedSymbol.dispatchReceiver,
                        member.partiallyAppliedSymbol.extensionReceiver,
                    ) &&
                        !isOnCaptured(reference, listener)
                }?.let { propertyKey(it.name.asString()) }
        } + getterReads(scope, listener)

    private fun KaSession.isOnCaptured(
        read: KtExpression,
        listener: KtLambdaExpression,
    ): Boolean {
        val receiver = read.getQualifiedExpressionForSelector()?.receiverExpression as? KtNameReferenceExpression
        val declaration = receiver?.mainReference?.resolveToSymbol()?.psi
        return declaration != null && !PsiTreeUtil.isAncestor(listener, declaration, true)
    }

    private fun KaSession.getterReads(
        scope: KtExpression,
        listener: KtLambdaExpression,
    ): Set<String> =
        (listOfNotNull(scope as? KtCallExpression) + scope.collectDescendantsOfType<KtCallExpression>())
            .mapNotNullTo(mutableSetOf()) { call ->
                val name = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
                val resolved: KaCallableMemberCall<*, *>? = call.resolveToCall()?.successfulFunctionCallOrNull()
                name
                    ?.takeIf {
                        call.valueArguments.isEmpty() && it.isGetterName() && resolved != null &&
                            isOnComponent(
                                resolved.partiallyAppliedSymbol.dispatchReceiver,
                                resolved.partiallyAppliedSymbol.extensionReceiver,
                            ) &&
                            !isOnCaptured(call, listener)
                    }?.let { propertyKey(it) }
            }

    /** The writes in [scope] to a property or by a setter, on the receiver that [reached] accepts, in source order. */
    fun KaSession.componentWrites(
        scope: KtElement,
        reached: (dispatchReceiver: KaReceiverValue?, extensionReceiver: KaReceiverValue?) -> Boolean,
    ): List<PropertyWrite> {
        val assignments =
            scope.collectDescendantsOfType<KtBinaryExpression> { KtPsiUtil.isAssignment(it) }.mapNotNull { assignment ->
                val target = assignment.left?.let { KtPsiUtil.safeDeparenthesize(it) }
                val access = target?.resolveToCall()?.successfulVariableAccessCall() ?: return@mapNotNull null
                val member: KaCallableMemberCall<*, *> = access
                val property = access.symbol as? KaPropertySymbol
                property
                    ?.takeIf {
                        reached(
                            member.partiallyAppliedSymbol.dispatchReceiver,
                            member.partiallyAppliedSymbol.extensionReceiver,
                        )
                    }?.let {
                        val receiver = (target as? KtQualifiedExpression)?.receiverExpression
                        PropertyWrite(assignment, propertyKey(it.name.asString()), assignment.right, receiver)
                    }
            }
        val setters =
            scope.collectDescendantsOfType<KtCallExpression>().mapNotNull { call ->
                val name = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
                val written =
                    call
                        .resolveToCall()
                        ?.successfulFunctionCallOrNull()
                        ?.takeIf { member: KaCallableMemberCall<*, *> ->
                            name != null && name.isSetterName() &&
                                reached(
                                    member.partiallyAppliedSymbol.dispatchReceiver,
                                    member.partiallyAppliedSymbol.extensionReceiver,
                                )
                        }
                if (name == null || written == null) return@mapNotNull null
                val value = call.valueArguments.firstOrNull()?.getArgumentExpression()
                val site = call.getQualifiedExpressionForSelectorOrThis()
                PropertyWrite(site, propertyKey(name), value, (site as? KtQualifiedExpression)?.receiverExpression)
            }
        return (assignments + setters).sortedBy { it.site.startOffset }
    }

    /** Whether a call with these receivers is made on a `java.awt.Component`, as a member or an extension. */
    fun KaSession.isOnComponent(
        dispatchReceiver: KaReceiverValue?,
        extensionReceiver: KaReceiverValue?,
    ): Boolean {
        val receiver = dispatchReceiver ?: extensionReceiver
        return receiver?.type?.isSubtypeOf(ClassId.fromString("java/awt/Component")) == true
    }

    /** [expression], when it names something, and every name reference inside it. */
    fun references(expression: KtExpression): List<KtNameReferenceExpression> =
        listOfNotNull(expression as? KtNameReferenceExpression) +
            expression.collectDescendantsOfType<KtNameReferenceExpression>()

    private fun String.isGetterName(): Boolean =
        listOf("is", "get").any { startsWith(it) && getOrNull(it.length)?.isUpperCase() == true }

    /** The name of the property that [accessor] reads or writes, so `isSelected` and `setSelected` are one. */
    private fun propertyKey(accessor: String): String {
        val prefix =
            listOf("is", "get", "set").firstOrNull {
                accessor.startsWith(it) && accessor.getOrNull(it.length)?.isUpperCase() == true
            }
        return (prefix?.let { accessor.removePrefix(it) } ?: accessor).replaceFirstChar { it.lowercaseChar() }
    }
}

private const val MIRROR_STATE_BYPASSED_MESSAGE =
    "This node copies a value the component holds out of a listener and writes it back from the composition, " +
        "without a `MirrorState`. The component is a second writer of that value, and a hand-written guard cannot " +
        "tell the composition's own write from the user's, so a change the caller does not adopt either stands " +
        "against the declaration or is overwritten and lost. Keep the value in a mirror state: report the " +
        "component's change through it from the listener and declare the value through it in the update."
