// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.components

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.node.scopeSubject
import org.jetbrains.compose.swing.rules.runtime.ComposeFqNames
import org.jetbrains.compose.swing.rules.runtime.ExecutionSite
import org.jetbrains.compose.swing.rules.runtime.ExecutionSites
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a call that scrolls a Swing component by hand, in composable code or in an effect: `ensureIndexIsVisible`
 * on a `JList`, `scrollPathToVisible` or `scrollRowToVisible` on a `JTree`, `scrollRectToVisible` on a `JTable` or
 * `JViewport`, and `setViewPosition` on a `JViewport`, written as a call or as an assignment to `viewPosition`. A
 * `scrollRectToVisible` on any other component is not reported: it has no state holder member to use instead.
 *
 * The callee is resolved: it is the JDK member, or an override of it, of the class that declares it, so a method
 * of the same name on another type is not reported. Composable code is the body of a composable, a lambda it runs
 * in place, and the lambdas of `SideEffect`, `DisposableEffect`, `LaunchedEffect` and `produceState`. A node
 * `update`, a node `factory`, a listener and any callback are not reported, and neither is a call on a local value
 * that the same function holds with `remember` of a component constructor: that component belongs to the
 * composition and has no state holder to use. A call that does not resolve is never reported.
 *
 * A state holder follows the widget it is bound to. `ListState.revealIndex` returns false if the list is unbound or
 * lacks the index. `TableState.revealRow` translates a model row to its view position and returns false for a
 * filtered row. `TreeState.revealPath` resolves a path against the tree model.
 *
 * The rule resolves calls and types, so it runs only under the type-resolving detekt tasks.
 */
internal object RevealApiBypassed : ComposeSwingRule {
    override val id: String = "RevealApiBypassed"
    override val description: String =
        "A Swing component should be scrolled through its state holder, not by a direct call"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Info
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val TREE = ClassId.fromString("javax/swing/JTree")
    private val VIEWPORT = ClassId.fromString("javax/swing/JViewport")
    private val DECLARING_CLASSES: Map<String, Set<ClassId>> =
        mapOf(
            "ensureIndexIsVisible" to setOf(ClassId.fromString("javax/swing/JList")),
            "scrollPathToVisible" to setOf(TREE),
            "scrollRowToVisible" to setOf(TREE),
            "scrollRectToVisible" to setOf(ClassId.fromString("javax/swing/JComponent"), VIEWPORT),
            "setViewPosition" to setOf(VIEWPORT),
        )

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                val name = expression.calleeExpression?.text ?: return
                if (name !in DECLARING_CLASSES) return
                val reported = runCatching { analyze(expression) { scrollsByCall(expression, name) } }
                if (reported.getOrDefault(false)) reporter.report(expression, REVEAL_BYPASSED_MESSAGE)
            }

            override fun visitBinaryExpression(expression: KtBinaryExpression) {
                val target = expression.left?.let { KtPsiUtil.safeDeparenthesize(it) }
                val name = (target as? KtQualifiedExpression)?.selectorExpression ?: target
                val assignsPosition = (name as? KtNameReferenceExpression)?.getReferencedName() == "viewPosition"
                if (target == null || expression.operationToken != KtTokens.EQ || !assignsPosition) return
                val reported = runCatching { analyze(expression) { scrollsByAssignment(expression, target) } }
                if (reported.getOrDefault(false)) reporter.report(expression, REVEAL_BYPASSED_MESSAGE)
            }
        }

    private fun KaSession.scrollsByCall(
        call: KtCallExpression,
        name: String,
    ): Boolean {
        val symbol = call.resolveToCall()?.successfulFunctionCallOrNull()?.symbol
        val qualifier = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === call }
        val receiver = qualifier?.receiverExpression ?: scopeReceiver(call)
        return declaredBy(symbol, name) &&
            (name != "scrollRectToVisible" || hasRevealRect(receiver)) &&
            scrollsUnowned(call, receiver)
    }

    /** Whether [receiver] is a component whose state holder reveals a rectangle: a table or a viewport. */
    private fun KaSession.hasRevealRect(receiver: KtExpression?): Boolean {
        val type = receiver?.expressionType ?: return false
        return listOf("javax/swing/JTable", "javax/swing/JViewport").any { type.isSubtypeOf(ClassId.fromString(it)) }
    }

    private fun KaSession.scrollsByAssignment(
        assignment: KtBinaryExpression,
        target: KtExpression,
    ): Boolean {
        val property = target.resolveToCall()?.successfulVariableAccessCall()?.symbol as? KaSyntheticJavaPropertySymbol
        val qualifier = target as? KtQualifiedExpression
        return declaredBy(property?.javaSetterSymbol, "setViewPosition") &&
            scrollsUnowned(assignment, qualifier?.receiverExpression ?: scopeReceiver(assignment))
    }

    private fun KaSession.declaredBy(
        symbol: KaCallableSymbol?,
        name: String,
    ): Boolean {
        val owners = DECLARING_CLASSES[name].orEmpty()
        return symbol != null &&
            (sequenceOf(symbol) + symbol.allOverriddenSymbols).any {
                it.callableId?.let { id -> id.classId in owners && id.callableName.asString() == name } == true
            }
    }

    private fun KaSession.scrollsUnowned(
        site: KtExpression,
        receiver: KtExpression?,
    ): Boolean {
        val composableSites = setOf(ExecutionSite.COMPOSITION, ExecutionSite.EFFECT)
        return ExecutionSites.of(this, site) in composableSites && !isOwnedComponent(receiver)
    }

    /** The receiver that the nearest enclosing `with`, `run` or `apply` lambda gives an unqualified [site]. */
    private fun KaSession.scopeReceiver(site: KtExpression): KtExpression? {
        site.parents.filterIsInstance<KtLambdaExpression>().forEach { lambda ->
            val call = receiverScopeCall(lambda) ?: return@forEach
            val qualified = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === call }
            return qualified?.receiverExpression ?: scopeSubject(lambda.functionLiteral)
        }
        return null
    }

    /** The `with`, `run` or `apply` call that [lambda] is the trailing lambda of, or null for any other lambda. */
    private fun KaSession.receiverScopeCall(lambda: KtLambdaExpression): KtCallExpression? {
        val call = (lambda.parent as? KtLambdaArgument)?.parent as? KtCallExpression
        val id =
            call
                ?.resolveToCall()
                ?.successfulFunctionCallOrNull()
                ?.symbol
                ?.callableId
        val receiverScopes = setOf("with", "run", "apply")
        return call?.takeIf {
            id != null && id.packageName == FqName("kotlin") && id.callableName.asString() in receiverScopes
        }
    }

    /** Whether the root of [receiver] is a local value that the function holds as `remember` of a constructor. */
    private fun KaSession.isOwnedComponent(receiver: KtExpression?): Boolean {
        var root = receiver
        while (root is KtQualifiedExpression) root = root.receiverExpression
        val property =
            (root as? KtNameReferenceExpression)?.mainReference?.resolveToSymbol()?.psi as? KtProperty
        return property != null && property.isLocal && remembersConstruction(property)
    }

    private fun KaSession.remembersConstruction(property: KtProperty): Boolean {
        val call = (property.initializer ?: property.delegateExpression) as? KtCallExpression
        val remembered =
            call
                ?.resolveToCall()
                ?.successfulFunctionCallOrNull()
                ?.symbol
                ?.callableId
        val last =
            call
                ?.lambdaArguments
                ?.singleOrNull()
                ?.getLambdaExpression()
                ?.bodyExpression
                ?.statements
                ?.lastOrNull()
        return remembered?.asSingleFqName() == ComposeFqNames.Remember && last != null && constructs(last)
    }

    private fun KaSession.constructs(expression: KtExpression): Boolean =
        when (expression) {
            is KtDotQualifiedExpression -> {
                val scope = (expression.selectorExpression as? KtCallExpression)?.calleeExpression?.text
                scope in setOf("apply", "also", "run", "let") && constructs(expression.receiverExpression)
            }

            is KtCallExpression -> {
                expression.resolveToCall()?.successfulFunctionCallOrNull()?.symbol is KaConstructorSymbol
            }

            else -> {
                false
            }
        }
}

private const val REVEAL_BYPASSED_MESSAGE =
    "This call scrolls a Swing widget directly. It ties the request to a particular widget instance. " +
        "Pass the same state holder to the widget and the caller. Use `revealIndex` for a list, " +
        "`revealRow` for a table, `revealPath` for a tree, or `revealRect` or `scroll` for a viewport."
