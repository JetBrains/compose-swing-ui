// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.node

import com.intellij.psi.PsiElement
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.RuleFinding
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSmartCastedReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassInitializer
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a set or update block of `SwingNode` or `MenuNode` that stores a callback in a property of a component
 * that listens to itself.
 *
 * The rule checks each `set` and `update` call on the `SwingNodeUpdater` in the `update` lambda of a node call. In
 * the block of that call, it reports an assignment to a property of the component, written on the block's receiver,
 * implicit or `this`, whose assigned value has a Kotlin function type, type aliases expanded. The component class
 * must be declared in the source under analysis. A superclass of it counts when it is declared in source too, and
 * the walk up the superclasses stops at the first class from a library or the JDK. The component, or such a
 * superclass, must call a member named `add*Listener` on itself while it is built. That is the code of a
 * constructor, an `init` block or a property initializer, including a lambda that a Kotlin standard library scope
 * function such as `apply` or `run` runs at once. The argument of that call must read the assigned property, or a
 * property that it overrides, on the component. The read is in a lambda body, in the member bodies of an object
 * literal or in a member that a function reference names, and an assignment to the property is not a read. A
 * function reference counts when it has no receiver or `this`, and names a member of the component or of such a
 * superclass. A read of a private `val` of such a class counts when its initializer reads the assigned property
 * in a lambda body or in the member bodies of an object literal. The `val` must have no delegate or custom
 * getter and must not be `lateinit`. Passing that `val` directly as an argument also counts. A read of it as
 * the receiver of a member of `Any`, such as `hashCode`, is ignored. Each finding is reported at the assignment.
 *
 * Not reported are a component class from a library or the JDK, because the rule reads the class's source, a class
 * that installs no listener on itself while it is built, a listener that does not read the assigned property, a
 * registration in `with(this) { }` in an initializer or `init` block, since `with` takes the component as an argument
 * rather than as a receiver, and a function stored on a part of the component rather than on the component. Listeners
 * that a class registers on a part, or after it is built, are not looked at either, nor is a lambda that is stored
 * for later or a function that is declared in an `init` block. A listener that reaches the callback through a
 * member function it calls, or through a property that reaches it through another property, is not reported, and
 * neither is `addXListener(this)` on a class that implements the listener itself.
 *
 * The `SwingNode` documentation says to install listeners through the modifier mechanism: a listener modifier
 * attaches when the node attaches and detaches when it is released.
 *
 * The rule resolves calls, types and symbols, so it runs only under the type-resolving tasks (`detektMain`,
 * `detektTest`, `detektTestFixtures`). An expression that does not resolve is never reported.
 */
internal object SwingNodeUpdateStoresCallback : ComposeSwingRule {
    override val id: String = "SwingNodeUpdateStoresCallback"
    override val description: String =
        "Swing components publish events to listeners. A composable subscribes with a listener modifier " +
            "so events reach its current callback while the modifier is attached."
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Error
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

    private fun KaSession.findingsIn(call: KtCallExpression): List<RuleFinding> =
        nodeUpdate(call)?.blocks.orEmpty().flatMap { updater ->
            updater.component?.let { assignmentFindings(updater.block, updater.receiver, it) }.orEmpty()
        }

    private fun KaSession.assignmentFindings(
        block: KtLambdaExpression,
        receiver: KaSymbol,
        component: KaClassSymbol,
    ): List<RuleFinding> {
        val registrations by lazy(LazyThreadSafetyMode.NONE) { selfRegistrations(component) }
        return block
            .collectDescendantsOfType<KtBinaryExpression> { it.operationToken == KtTokens.EQ }
            .mapNotNull { assignment ->
                val property = storedProperty(assignment, receiver) ?: return@mapNotNull null
                val listener =
                    registrations.firstOrNull { readsProperty(it.call, property, it.owner) }
                        ?: return@mapNotNull null
                RuleFinding(
                    entity = assignment,
                    message =
                        storedCallbackMessage(
                            property.name.asString(),
                            component.name?.asString(),
                            listener.name,
                        ),
                )
            }
    }

    /** The property of the component that [assignment] writes on [receiver] a function to, or null. */
    private fun KaSession.storedProperty(
        assignment: KtBinaryExpression,
        receiver: KaSymbol,
    ): KaPropertySymbol? {
        val target = assignment.left?.let { KtPsiUtil.safeDeparenthesize(it) }
        val access: KaCallableMemberCall<*, *> =
            target?.resolveToCall()?.successfulVariableAccessCall() ?: return null
        val storesFunction = assignment.right?.expressionType?.fullyExpandedType is KaFunctionType
        return (access.symbol as? KaPropertySymbol)
            ?.takeIf { storesFunction && isReceiver(access.partiallyAppliedSymbol.dispatchReceiver, receiver) }
    }

    /**
     * The `add*Listener` calls that [component], or a superclass of it declared in source, makes on itself while it
     * is built, nearest class first. A class from a library or the JDK is a black box: the walk stops there.
     */
    private fun KaSession.selfRegistrations(component: KaClassSymbol): List<SelfListenerRegistration> =
        sourceClassChain(component).flatMap { registrationsIn(it) }

    /**
     * Whether a body in [call], or a member that a function reference in it names, reads [property], or a property
     * that it overrides, on [owner], or reads a private `val` whose initializer reads it in a lambda or object
     * literal body, or is itself an argument of [call]. A read in [call] counts only inside a lambda, function or
     * accessor body, since any other read runs once, when the listener is registered.
     */
    private fun KaSession.readsProperty(
        call: KtCallExpression,
        property: KaPropertySymbol,
        owner: KaClassSymbol,
    ): Boolean {
        val chain = sourceClassChain(owner)
        val callbacks: Set<KaSymbol?> = setOf<KaSymbol?>(property) + property.allOverriddenSymbols
        val helpers by lazy(LazyThreadSafetyMode.NONE) { helperProperties(chain, callbacks) }
        val names by lazy(LazyThreadSafetyMode.NONE) { callbacks + helpers }
        val members = referencedMembers(call, chain, owner)

        fun readsAny(symbols: Set<KaSymbol?>) =
            readsInBody(call, owner, symbols) ||
                members.any { (function, declaring) -> matchingReads(function, declaring, symbols).isNotEmpty() }
        val passed by lazy(LazyThreadSafetyMode.NONE) {
            call.valueArguments
                .mapNotNull { argument -> argument.getArgumentExpression()?.let { KtPsiUtil.safeDeparenthesize(it) } }
                .map { (it as? KtDotQualifiedExpression)?.selectorExpression ?: it }
                .filterIsInstance<KtNameReferenceExpression>()
                .any { it.mainReference.resolveToSymbol() in helpers && isReadOn(it, owner) }
        }
        return readsAny(callbacks) || readsAny(names) || passed
    }

    /** The reads in [scope] of one of [symbols] on [on]: no assignment target, no receiver of a member of `Any`. */
    private fun KaSession.matchingReads(
        scope: KtElement,
        on: KaClassSymbol,
        symbols: Set<KaSymbol?>,
    ): List<KtNameReferenceExpression> =
        scope.collectDescendantsOfType<KtNameReferenceExpression> {
            it.mainReference.resolveToSymbol() in symbols && isReadOn(it, on) && !isAnyMemberReceiver(it)
        }

    /** Whether [scope] reads one of [symbols] on [on] inside a lambda, function or accessor body in it. */
    private fun KaSession.readsInBody(
        scope: KtElement,
        on: KaClassSymbol,
        symbols: Set<KaSymbol?>,
    ): Boolean =
        matchingReads(scope, on, symbols).any { read ->
            read.parents
                .takeWhile { it != scope }
                .filterIsInstance<KtDeclarationWithBody>()
                .any { body ->
                    val lambda = (body as? KtFunctionLiteral)?.parent as? KtLambdaExpression
                    lambda == null || scopeCall(lambda) == null
                }
        }

    /** The private `val`s of the classes in [chain] whose initializer reads one of [callbacks] in a body. */
    private fun KaSession.helperProperties(
        chain: List<KaClassSymbol>,
        callbacks: Set<KaSymbol?>,
    ): List<KaSymbol> =
        chain.flatMap { declaring ->
            (declaring.psi as? KtClassOrObject)
                ?.declarations
                .orEmpty()
                .filterIsInstance<KtProperty>()
                .filter { helper ->
                    helper.isHelperShape() &&
                        helper.initializer?.let { readsInBody(it, declaring, callbacks) } == true
                }.map { it.symbol }
        }

    /** The member functions of [chain] that a callable reference in [call] names on [owner], with their classes. */
    private fun KaSession.referencedMembers(
        call: KtCallExpression,
        chain: List<KaClassSymbol>,
        owner: KaClassSymbol,
    ): List<Pair<KtFunction, KaClassSymbol>> =
        call.collectDescendantsOfType<KtCallableReferenceExpression>().mapNotNull { reference ->
            val member = reference.resolveToCall()?.successfulCallOrNull<KaCallableMemberCall<*, *>>()?.symbol
            val declaring = member?.containingDeclaration as? KaClassSymbol ?: return@mapNotNull null
            val function = member.psi as? KtFunction ?: return@mapNotNull null
            (function to declaring).takeIf { declaring in chain && isOwnerReceiver(reference, owner) }
        }

    private fun KaSession.registrationsIn(owner: KaClassSymbol): List<SelfListenerRegistration> {
        val psi = owner.psi as? KtClassOrObject ?: return emptyList()
        val building =
            psi.declarations.flatMap<_, KtElement> { declaration ->
                when (declaration) {
                    is KtClassInitializer -> listOf(declaration)
                    is KtSecondaryConstructor -> listOf(declaration)
                    is KtProperty -> listOfNotNull(declaration.initializer)
                    else -> emptyList()
                }
            }
        return building
            .flatMap { element -> BuildCalls { scopeCall(it) != null }.also { element.accept(it) }.calls }
            .mapNotNull { call ->
                val resolved: KaCallableMemberCall<*, *> =
                    call.resolveToCall()?.successfulFunctionCallOrNull() ?: return@mapNotNull null
                val name =
                    resolved.symbol.callableId
                        ?.callableName
                        ?.asString()
                name
                    ?.takeIf {
                        Regex("add\\w*Listener").matches(it) &&
                            isOwnerValue(resolved.partiallyAppliedSymbol.dispatchReceiver, owner)
                    }?.let { SelfListenerRegistration(it, call, owner) }
            }
    }

    /** An `add*Listener` call that [owner] makes on itself while it is built, named [name]. */
    private class SelfListenerRegistration(
        val name: String,
        val call: KtCallExpression,
        val owner: KaClassSymbol,
    )

    /**
     * The calls of the code a class runs while it is built. A lambda is entered only when [runsAtOnce] accepts it,
     * and a nested function or class is not entered.
     */
    private class BuildCalls(
        private val runsAtOnce: (KtLambdaExpression) -> Boolean,
    ) : KtTreeVisitorVoid() {
        val calls: MutableList<KtCallExpression> = mutableListOf()

        override fun visitCallExpression(expression: KtCallExpression) {
            calls += expression
            super.visitCallExpression(expression)
        }

        override fun visitLambdaExpression(lambdaExpression: KtLambdaExpression) {
            if (runsAtOnce(lambdaExpression)) super.visitLambdaExpression(lambdaExpression)
        }

        override fun visitNamedFunction(function: KtNamedFunction) = Unit

        override fun visitClassOrObject(classOrObject: KtClassOrObject) = Unit
    }
}

/** Whether [reference] is the receiver of a member that `Any` declares and the receiver's class does not. */
private fun KaSession.isAnyMemberReceiver(reference: KtNameReferenceExpression): Boolean {
    val receiver =
        generateSequence(reference.getQualifiedExpressionForSelectorOrThis()) {
            it.parent as? KtParenthesizedExpression
        }.last()
    val member =
        (receiver.parent as? KtQualifiedExpression)
            ?.takeIf { it.receiverExpression == receiver }
            ?.selectorExpression
            ?.resolveToCall()
            ?.successfulCallOrNull<KaCallableMemberCall<*, *>>()
            ?.symbol ?: return false

    fun KaCallableSymbol.isAny() = callableId?.classId == StandardClassIds.Any
    return member.isAny() || (member.psi == null && member.allOverriddenSymbols.any { it.isAny() })
}

/** Whether this is a private, initialized `val` with no delegate, no custom getter and no `lateinit`. */
private fun KtProperty.isHelperShape(): Boolean =
    !isVar && hasModifier(KtTokens.PRIVATE_KEYWORD) && !hasModifier(KtTokens.LATEINIT_KEYWORD) && getter == null &&
        hasInitializer() && !hasDelegate()

/** Whether [reference] has no receiver or `this` as its receiver, with [owner] as the `this`. */
private fun KaSession.isOwnerReceiver(
    reference: KtCallableReferenceExpression,
    owner: KaClassSymbol,
): Boolean {
    val receiver = reference.receiverExpression?.let { KtPsiUtil.safeDeparenthesize(it) } ?: return true
    return (receiver as? KtThisExpression)?.let { isOwnerScope(LabeledScopes.thisScope(this, it), owner) } == true
}

/** Whether [reference] reads a property of [owner]: it is no assignment target and its receiver is [owner]. */
private fun KaSession.isReadOn(
    reference: KtNameReferenceExpression,
    owner: KaClassSymbol,
): Boolean {
    val access =
        generateSequence(reference.getQualifiedExpressionForSelectorOrThis()) {
            it.parent as? KtParenthesizedExpression
        }.last()
    val target = (access.parent as? KtBinaryExpression)?.takeIf { it.left == access }
    if (target?.operationToken == KtTokens.EQ) return false
    val resolved = reference.resolveToCall()
    val member: KaCallableMemberCall<*, *>? =
        resolved?.successfulFunctionCallOrNull() ?: resolved?.successfulVariableAccessCall()
    return isOwnerValue(member?.partiallyAppliedSymbol?.dispatchReceiver, owner)
}

/** The resolved call of the scope function that [lambda] is the argument of, or null. */
private fun KaSession.scopeCall(lambda: KtLambdaExpression): KaCallableMemberCall<*, *>? {
    val argument = lambda.parent as? KtValueArgument
    val call = (argument?.parent as? KtValueArgumentList ?: argument)?.parent as? KtCallExpression
    return call?.let { stdlibScopeCall(it) }
}

/**
 * Whether [value] is [owner]: as an implicit receiver or an explicit `this`, or as the receiver of a scope
 * function that [owner] is the receiver of, such as `apply`, at any depth.
 */
private fun KaSession.isOwnerValue(
    value: KaReceiverValue?,
    owner: KaClassSymbol,
): Boolean =
    when (value) {
        is KaSmartCastedReceiverValue -> {
            isOwnerValue(value.original, owner)
        }

        is KaImplicitReceiverValue -> {
            isOwnerSymbol(value.symbol, owner)
        }

        is KaExplicitReceiverValue -> {
            val receiver = KtPsiUtil.safeDeparenthesize(value.expression) as? KtThisExpression
            receiver?.let { isOwnerScope(LabeledScopes.thisScope(this, it), owner) } == true
        }

        else -> {
            false
        }
    }

/** Whether a `this` that resolves to [symbol] is [owner], or the receiver of a scope function run on [owner]. */
private fun KaSession.isOwnerSymbol(
    symbol: KaSymbol,
    owner: KaClassSymbol,
): Boolean {
    if (symbol == owner) return true
    val literal = (symbol as? KaReceiverParameterSymbol)?.owningCallableSymbol?.psi as? KtFunctionLiteral
    return isOwnerScope(literal?.parent, owner)
}

/** Whether a `this` that names [scope] is [owner], or the receiver of a scope function run on [owner]. */
private fun KaSession.isOwnerScope(
    scope: PsiElement?,
    owner: KaClassSymbol,
): Boolean =
    when (scope) {
        is KtClassOrObject -> scope == owner.psi
        is KtLambdaExpression -> isOwnerValue(scopeCall(scope)?.partiallyAppliedSymbol?.extensionReceiver, owner)
        else -> false
    }

/**
 * The modifier that `addXListener` maps to, `xListener`, when `SwingModifier` declares it, from the files of its
 * `modifier/listener` package.
 */
private fun modifierFor(registration: String): String? {
    val declared =
        setOf(
            "actionListener",
            "adjustmentListener",
            "caretListener",
            "changeListener",
            "componentListener",
            "containerListener",
            "documentListener",
            "focusListener",
            "hierarchyListener",
            "hyperlinkListener",
            "internalFrameListener",
            "itemListener",
            "keyListener",
            "listSelectionListener",
            "mouseListener",
            "mouseMotionListener",
            "mouseWheelListener",
            "propertyChangeListener",
            "treeExpansionListener",
            "treeSelectionListener",
            "treeWillExpandListener",
        )
    return registration
        .removePrefix("add")
        .replaceFirstChar { it.lowercaseChar() }
        .takeIf { it in declared }
}

private fun storedCallbackMessage(
    property: String,
    component: String?,
    registration: String,
): String {
    val advice =
        modifierFor(registration)?.let { "`SwingModifier.$it`" }
            ?: "`SwingModifier.listener` with a `CallbackRegistration`"
    val owner = component?.let { "`$it`" } ?: "The component"
    return "$owner listens to its own events to call `$property`. Swing components publish events to listeners. " +
        "Replace the callback property and self-registration with $advice in the composable. The modifier " +
        "calls the latest callback after recomposition and removes the listener on detach."
}
