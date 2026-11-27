// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.node

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.RuleFinding
import org.jetbrains.compose.swing.rules.psi.isJdkUiDeclaration
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSmartCastedReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPackageSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.startOffset

/**
 * Reports a `SwingNode` or `MenuNode` factory lambda that hands back a component declared outside it, adds one
 * to the container it builds, or hands the component it builds to a holder outside it.
 *
 * A node calls its factory afresh each time it is created, and builds a new node after one was released
 * for good. A factory that answers with a component it did not build gives every such node the same
 * instance, which the node it replaced may still be driving. Build the component inside the factory.
 *
 * Only a lambda literal passed as the factory is checked, and only what it hands back when that is a
 * reference: a simple name, `this` or `this@label`, or a property access on one of those, once parentheses,
 * `!!`, `as` and `as?` are removed. A property qualified by a package, such as `sample.panel`, is judged like the
 * simple name. The last expression, every branch of an `if`, `when`, `try` or `?:` that
 * ends it, and every labeled `return` from the lambda are searched. A name is reported when it resolves to a
 * declaration outside the factory lambda, and a `this` when the receiver it binds to belongs to a declaration
 * outside it. A call is never reported, a custom factory function included: telling what one hands back takes
 * more than the syntax shows. A factory passed as anything but a lambda literal is not checked.
 *
 * More shapes are reported inside the lambda. A call of an `add` or `addImpl` that a JDK `Container` declares, or
 * that overrides one, on a container the factory builds, such as the `this` of `apply` on a new panel or a local
 * declared in the lambda, is reported at the argument for its first component parameter when that is a reference
 * declared outside the lambda. A constraint, a name or an `add` the project declares is not
 * checked. An assignment whose value is a component the factory builds, a name declared in it or the `this` or `it`
 * of a scope function run on a new object, and whose target is a name or property access declared outside the lambda,
 * is reported at the assignment.
 * Both cases count in the factory body and in inline lambdas such as `apply`, `also`, `with`, `repeat` and `forEach`.
 * Lambdas passed to `noinline` or `crossinline` parameters, non-inline lambdas, local functions and classes are
 * left out.
 * A bare member name counts when `this.name` would count. A local `val` initialized with a component reference
 * counts in the same cases as the reference itself.
 * An argument that is a call is not reported, nor is an `add` on a container declared outside the lambda. Other ways
 * to attach a component, such as a constructor argument or `setViewportView`, are not checked.
 *
 * The rule resolves calls and symbols, so it runs only under the type-resolving tasks (`detektMain`,
 * `detektTest`, `detektTestFixtures`). A call or reference that does not resolve is never reported.
 */
internal object SwingNodeFactoryReusesComponent : ComposeSwingRule {
    override val id: String = "SwingNodeFactoryReusesComponent"
    override val description: String =
        "A `SwingNode` factory should create its component, not return an existing one, add one or hand its own out"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Error
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val COMPONENT = ClassId.fromString("java/awt/Component")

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
        val (_, factory) = nodeCallWithFactory(call) ?: return emptyList()
        val returned =
            handedBack(factory)
                .filter { isDeclaredOutside(it, factory) }
                .map { RuleFinding(entity = it, message = REUSES_COMPONENT_MESSAGE) }
        val added =
            addedOutside(factory).map {
                RuleFinding(entity = it, message = ADDS_OUTSIDE_COMPONENT_MESSAGE)
            }
        val exported =
            exportedComponents(factory).map {
                RuleFinding(entity = it, message = EXPORTS_COMPONENT_MESSAGE)
            }
        return buildList {
            addAll(returned)
            addAll(added)
            addAll(exported)
        }.sortedBy { it.entity.startOffset }
    }

    /**
     * The arguments declared outside [factory] that the Swing attach calls on a container it builds pass for their
     * component parameter, the first one of component type; a constraint or a name is never one.
     */
    private fun KaSession.addedOutside(factory: KtLambdaExpression): List<KtExpression> =
        factory
            .collectDescendantsOfType<KtCallExpression> { it.calleeExpression?.text in setOf("add", "addImpl") }
            .filter { runsInline(it, factory) }
            .flatMap { call ->
                val resolved = call.resolveToCall()?.successfulFunctionCallOrNull()
                val member: KaCallableMemberCall<*, *>? = resolved
                val attached = resolved?.symbol?.valueParameters?.firstOrNull { it.returnType.isSubtypeOf(COMPONENT) }
                if (resolved != null && isSwingAttach(resolved.symbol) &&
                    receiverBuiltInside(member?.partiallyAppliedSymbol?.dispatchReceiver, factory)
                ) {
                    resolved.valueArgumentMapping.filterValues { it.symbol == attached }.keys.filter {
                        isDeclaredOutside(it, factory)
                    }
                } else {
                    emptyList()
                }
            }

    /** The assignments in [factory] of a component it builds to a name or property declared outside it. */
    private fun KaSession.exportedComponents(factory: KtLambdaExpression): List<KtExpression> =
        factory
            .collectDescendantsOfType<KtBinaryExpression> { it.operationToken == KtTokens.EQ }
            .filter { runsInline(it, factory) }
            .filter { assignment ->
                val value = assignment.right?.let { KtPsiUtil.deparenthesize(it) }
                val target = assignment.left
                val isReference = value is KtThisExpression || value is KtNameReferenceExpression
                value != null && isReference && target != null &&
                    value.expressionType?.isSubtypeOf(COMPONENT) == true &&
                    builtInside(value, factory) &&
                    isDeclaredOutside(target, factory)
            }

    /** Whether the receiver [value] of a call is a container [factory] builds. */
    private fun KaSession.receiverBuiltInside(
        value: KaReceiverValue?,
        factory: KtLambdaExpression,
    ): Boolean =
        when (value) {
            is KaSmartCastedReceiverValue -> receiverBuiltInside(value.original, factory)
            is KaImplicitReceiverValue -> builtInside(value.symbol, factory)
            is KaExplicitReceiverValue -> builtInside(value.expression, factory)
            else -> false
        }

    /**
     * Whether [expression] is a value [factory] builds: a call, a name declared in it, or the receiver or parameter
     * of a scope function run on such a value. An unresolved name is not.
     */
    private fun KaSession.builtInside(
        expression: KtExpression,
        factory: KtLambdaExpression,
    ): Boolean =
        when (val deparenthesized = KtPsiUtil.deparenthesize(expression)) {
            null -> {
                false
            }

            is KtThisExpression -> {
                referencedSymbol(deparenthesized.instanceReference)?.let { builtInside(it, factory) } ==
                    true
            }

            is KtNameReferenceExpression -> {
                val symbol = deparenthesized.mainReference.resolveToSymbol()
                val declaration = symbol?.psi
                val alias =
                    declaration is KtProperty && !declaration.isVar && declaration.delegate == null &&
                        declaration.isLocal && !symbol.declaredOutside(factory)
                val initializer = (declaration as? KtProperty)?.initializer
                if (alias && initializer != null) {
                    builtInside(initializer, factory)
                } else {
                    symbol?.let { builtInside(it, factory) } == true
                }
            }

            else -> {
                !isDeclaredOutside(deparenthesized, factory)
            }
        }

    private fun KaSession.builtInside(
        symbol: KaSymbol,
        factory: KtLambdaExpression,
    ): Boolean {
        val literal = scopeLiteral(symbol)
        val subject = literal?.let { scopeSubject(it) }
        return !symbol.declaredOutside(factory) &&
            (literal == null || subject?.let { builtInside(it, factory) } == true)
    }

    /** The expressions [factory] answers with: where it ends and each `return` to it by label. */
    private fun KaSession.handedBack(factory: KtLambdaExpression): List<KtExpression> {
        val returned =
            factory
                .collectDescendantsOfType<KtReturnExpression> { returnsFrom(it, factory.functionLiteral.symbol) }
                .mapNotNull { it.returnedExpression }
        return (listOfNotNull(factory.bodyExpression?.statements?.lastOrNull()) + returned).flatMap { it.results() }
    }

    /** Whether [expression] names something declared outside [factory], seen through parentheses, `!!` and casts. */
    private fun KaSession.isDeclaredOutside(
        expression: KtExpression,
        factory: KtLambdaExpression,
    ): Boolean =
        when (val deparenthesized = KtPsiUtil.deparenthesize(expression)) {
            is KtPostfixExpression -> {
                deparenthesized.operationToken == KtTokens.EXCLEXCL &&
                    deparenthesized.baseExpression?.let { isDeclaredOutside(it, factory) } == true
            }

            is KtBinaryExpressionWithTypeRHS -> {
                isDeclaredOutside(deparenthesized.left, factory)
            }

            is KtThisExpression -> {
                referencedSymbol(deparenthesized.instanceReference)?.declaredOutside(factory) == true
            }

            is KtNameReferenceExpression -> {
                isNameDeclaredOutside(deparenthesized, factory)
            }

            is KtQualifiedExpression -> {
                isQualifiedDeclaredOutside(deparenthesized, factory)
            }

            else -> {
                false
            }
        }

    /** Whether the name [name] is declared outside [factory]; a local `val` counts when its initializer is. */
    private fun KaSession.isNameDeclaredOutside(
        name: KtNameReferenceExpression,
        factory: KtLambdaExpression,
    ): Boolean {
        val symbol = name.mainReference.resolveToSymbol()
        val access: KaCallableMemberCall<*, *>? = name.resolveToCall()?.successfulVariableAccessCall()
        var receiver = access?.partiallyAppliedSymbol?.dispatchReceiver
        while (receiver is KaSmartCastedReceiverValue) receiver = receiver.original
        val declaration = symbol?.psi
        return when {
            receiver is KaImplicitReceiverValue -> {
                !receiverBuiltInside(receiver, factory)
            }

            declaration is KtProperty && !declaration.isVar && declaration.delegate == null && declaration.isLocal &&
                !symbol.declaredOutside(factory) -> {
                declaration.initializer?.let { isDeclaredOutside(it, factory) } == true
            }

            else -> {
                symbol?.declaredOutside(factory) == true
            }
        }
    }

    /** Whether the qualified [expression] names a package member declared outside [factory], or has such a receiver. */
    private fun KaSession.isQualifiedDeclaredOutside(
        expression: KtQualifiedExpression,
        factory: KtLambdaExpression,
    ): Boolean {
        val selector = expression.selectorExpression as? KtNameReferenceExpression
        val receiver = expression.receiverExpression
        return when {
            selector == null -> false
            namesPackage(receiver) -> selector.mainReference.resolveToSymbol()?.declaredOutside(factory) == true
            else -> isDeclaredOutside(receiver, factory)
        }
    }
}

/** Whether [function] is, or overrides, an `add` or `addImpl` that a `Container` subtype from the JDK declares. */
private fun KaSession.isSwingAttach(function: KaFunctionSymbol): Boolean =
    (listOf(function) + function.allOverriddenSymbols).any { candidate ->
        candidate.callableId?.callableName?.asString() in setOf("add", "addImpl") &&
            candidate.isJdkUiDeclaration() &&
            (candidate.containingSymbol as? KaClassSymbol)
                ?.defaultType
                ?.isSubtypeOf(ClassId.fromString("java/awt/Container")) == true
    }

/** Whether the declaration of [this] symbol, or of the callable that owns a receiver, lies outside [factory]. */
private fun KaSymbol.declaredOutside(factory: KtLambdaExpression): Boolean {
    val declaration: PsiElement? = (this as? KaReceiverParameterSymbol)?.owningCallableSymbol?.psi ?: psi
    return declaration != null && !PsiTreeUtil.isAncestor(factory, declaration, false)
}

/** Whether [receiver], once parentheses are removed, is a package name such as `sample` or `org.sample`. */
private fun KaSession.namesPackage(receiver: KtExpression): Boolean {
    val deparenthesized = KtPsiUtil.deparenthesize(receiver)
    val name = (deparenthesized as? KtQualifiedExpression)?.selectorExpression ?: deparenthesized
    val symbols = (name as? KtNameReferenceExpression)?.mainReference?.resolveToSymbols()
    return symbols?.singleOrNull() is KaPackageSymbol
}

/** The expressions an expression may evaluate to: its branches where it chooses, itself otherwise. */
private fun KtExpression.results(): List<KtExpression> =
    when (val expression = KtPsiUtil.deparenthesize(this)) {
        is KtPostfixExpression -> {
            if (expression.operationToken == KtTokens.EXCLEXCL) {
                expression.baseExpression.resultsThrough(expression)
            } else {
                listOf(expression)
            }
        }

        is KtBinaryExpressionWithTypeRHS -> {
            expression.left.resultsThrough(expression)
        }

        is KtBlockExpression -> {
            listOfNotNull(expression.statements.lastOrNull()).flatMap { it.results() }
        }

        is KtIfExpression -> {
            listOfNotNull(expression.then, expression.`else`).flatMap { it.results() }
        }

        is KtWhenExpression -> {
            expression.entries.mapNotNull { it.expression }.flatMap { it.results() }
        }

        is KtTryExpression -> {
            (listOf(expression.tryBlock) + expression.catchClauses.mapNotNull(KtCatchClause::getCatchBody))
                .flatMap { it.results() }
        }

        is KtBinaryExpression -> {
            if (expression.operationToken == KtTokens.ELVIS) {
                listOfNotNull(expression.left, expression.right).flatMap { it.results() }
            } else {
                listOf(expression)
            }
        }

        else -> {
            listOfNotNull(expression)
        }
    }

/**
 * The results of [this] operand, seen through [wrapper], a `!!` or a cast. An operand that is a single value
 * keeps [wrapper] as its result, so the finding covers the expression as written.
 */
private fun KtExpression?.resultsThrough(wrapper: KtExpression): List<KtExpression> {
    val operand = this?.let { KtPsiUtil.deparenthesize(it) } ?: return listOf(wrapper)
    val results = operand.results()
    return if (results.singleOrNull() === operand) listOf(wrapper) else results
}

private const val REUSES_COMPONENT_MESSAGE =
    "This `factory` returns a component it did not build. A node that is released and rebuilt calls " +
        "`factory` again, so the new node gets the same component another node still holds. Build the " +
        "component inside `factory`. To show a component that the caller keeps, use `movableComponentOf`. " +
        "To configure a part its parent built and keeps, use " +
        "`ExistingSwingNode`."

private const val ADDS_OUTSIDE_COMPONENT_MESSAGE =
    "This `factory` adds a component it did not build to the container it creates. " +
        "When the node is rebuilt, its old container loses the component. " +
        "Declare the child in composable content. " +
        "To show a component that the caller keeps, use `movableComponentOf`."

private const val EXPORTS_COMPONENT_MESSAGE =
    "This `factory` hands the component it builds to code outside it. A reference kept " +
        "outside the node goes stale when `factory` runs again for a rebuilt node. Keep the " +
        "component inside the node and expose what other code needs through a state holder or " +
        "a modifier. To show a component that the caller builds and keeps, use " +
        "`movableComponentOf`."
