// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.node

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.AttachedEmitters
import org.jetbrains.compose.swing.rules.core.RuleFinding
import org.jetbrains.compose.swing.rules.core.hasComposableAnnotation
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a composable that calls `SwingNode`, `MenuNode` or `ExistingSwingNode` and emits anything else.
 *
 * The rule checks the body of each `@Composable` named function, top-level, member or local, and of each
 * `@Composable` property getter. A node call is a call to the top-level `SwingNode` or `MenuNode` of
 * `org.jetbrains.compose.swing.node`, anywhere in the body, including in the content lambda of another node but not
 * in a separate root or a lambda that runs in another composition. A claim is a call to the top-level
 * `ExistingSwingNode` of that package outside a node's content lambda. A call to a `@Composable` function returning
 * `Unit` counts as other content when its statically known source body contains a node call, a claim or other content.
 * The known Swing widgets and layouts also count when called from a compiled library. A composable `Unit` content slot
 * such as `content()` also counts outside a node's content lambda. The rule reports the body once, at its first node
 * call or claim in source order, when it has a node call and anything else, or a claim and a node call or other
 * content. Several claims and nothing else are not reported, because a claim configures a part of a component its
 * parent built and places nothing. Branches of `if`, `when` and `try` count together.
 *
 * The content lambda of a node or of a claim, which places its content as children of the component, and the content
 * of a separate root such as `Dialog` or `ContextMenu`, are not content of this composable. The runtime composables
 * in `androidx.compose.runtime` and `VirtualSwingNode` emit nothing, and are walked for what they contain. A lambda
 * that a value-returning call, a non-composable constructor or a `noinline` parameter takes runs in another
 * composition and is not content. A lambda held in a variable or returned is never invoked and emits nothing.
 * The rule does not descend into nested named declarations:
 * local functions, classes, objects and anonymous objects. A local `@Composable` function is its own scope. A function
 * that is not composable and a composable lambda outside a named function, such as one passed to `setContent`, are not
 * checked.
 *
 * `SwingNode` brings one component from a component library into the composition. A composable that mixes it with
 * other content has no single component that a caller's modifier can address, and the composition does not know the
 * raw component, so its layout, state and listeners stay in Swing.
 *
 * The rule runs only under the type-resolving tasks (`detektMain`, `detektTest`, `detektTestFixtures`). A call that
 * does not resolve counts as nothing.
 */
internal object SwingNodeMixedWithContent : ComposeSwingRule {
    override val id: String = "SwingNodeMixedWithContent"
    override val description: String = "A composable that wraps a raw Swing component should emit nothing else"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Error
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitNamedFunction(function: KtNamedFunction) {
                val name = function.name ?: return
                val calls = function.bodyExpression?.let { body -> BodyCalls().also(body::accept).calls }.orEmpty()
                if (calls.none { it.mayBeNodeOrClaimCall() }) return
                analyze(function) {
                    if (function.symbol.hasComposableAnnotation()) findingsIn(calls, name) else emptyList()
                }.forEach { reporter.report(it.entity, it.message) }
            }

            override fun visitProperty(property: KtProperty) {
                val name = property.name ?: return
                val calls =
                    property.getter
                        ?.bodyExpression
                        ?.let { body -> BodyCalls().also(body::accept).calls }
                        .orEmpty()
                if (calls.none { it.mayBeNodeOrClaimCall() }) return
                analyze(property) {
                    val getter = (property.symbol as? KaPropertySymbol)?.getter
                    if (getter?.hasComposableAnnotation() == true) findingsIn(calls, name) else emptyList()
                }.forEach { reporter.report(it.entity, it.message) }
            }
        }

    private fun KtCallExpression.mayBeNodeOrClaimCall(): Boolean {
        val callee = (calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        return mayBeNodeCall() ||
            callee == EXISTING_SWING_NODE.asString() ||
            containingKtFile.importDirectives.any {
                it.aliasName == callee && it.importedFqName?.shortName() == EXISTING_SWING_NODE
            }
    }

    private fun KaSession.findingsIn(
        calls: List<KtCallExpression>,
        owner: String,
    ): List<RuleFinding> {
        val emitted = calls.mapNotNull { call -> roleOf(call, mutableSetOf())?.let { call to it } }
        val first = emitted.firstOrNull { it.second != EmissionRole.Other }?.first
        val mixed = emitted.size > 1 && emitted.any { it.second != EmissionRole.Claim }
        return if (first != null && mixed) listOf(RuleFinding(first, swingNodeMixedMessage(owner))) else emptyList()
    }

    /** What [call] emits into the composition of the body it is in, or null when it emits nothing there. */
    private fun KaSession.roleOf(
        call: KtCallExpression,
        visited: MutableSet<KtExpression>,
    ): EmissionRole? {
        val resolved = call.resolveToCall()?.successfulFunctionCallOrNull() ?: return null
        val id = resolved.symbol.callableId
        return when {
            resolved.isNodeCall() -> if (isInNodeBodyContent(call)) EmissionRole.Node else null
            !isInBodyContent(call) -> null
            id.isClaimCall() -> EmissionRole.Claim
            isEmittingComposable(resolved, id, visited) || isComposableInvoke(resolved) -> EmissionRole.Other
            else -> null
        }
    }

    private fun KaSession.isEmittingComposable(
        call: KaFunctionCall<*>,
        id: CallableId?,
        visited: MutableSet<KtExpression>,
    ): Boolean {
        val fqName = id?.asSingleFqName()?.asString()
        return call.symbol.hasComposableAnnotation() &&
            call.symbol.returnType.isUnitType &&
            id?.packageName != FqName("androidx.compose.runtime") &&
            fqName != "org.jetbrains.compose.swing.node.VirtualSwingNode" &&
            fqName !in SEPARATE_ROOTS &&
            (fqName in AttachedEmitters || emitsThroughBody(call.symbol.fakeOverrideOriginal, visited))
    }

    /** An overridable body cannot establish what a call emits. */
    private fun KaSession.emitsThroughBody(
        function: KaCallableSymbol,
        visited: MutableSet<KtExpression>,
    ): Boolean {
        val declaration = function.psi as? KtNamedFunction
        val body = declaration?.bodyExpression
        val fixed =
            function.modality == KaSymbolModality.FINAL &&
                function.origin == KaSymbolOrigin.SOURCE &&
                (declaration?.containingClassOrObject as? KtClass)?.isInterface() != true
        return fixed && body != null && visited.add(body) &&
            BodyCalls().also(body::accept).calls.any { roleOf(it, visited) != null }
    }

    private fun KaSession.isComposableInvoke(call: KaCallableMemberCall<*, *>): Boolean {
        val receiver =
            call.partiallyAppliedSymbol.dispatchReceiver
                ?.type
                ?.fullyExpandedType as? KaFunctionType
        return call.symbol.callableId?.callableName == Name.identifier("invoke") &&
            receiver?.hasComposableAnnotation() == true &&
            receiver.returnType.isUnitType
    }

    /** The calls in source order, without those inside a nested named declaration. */
    private class BodyCalls : KtTreeVisitorVoid() {
        val calls: MutableList<KtCallExpression> = mutableListOf()

        override fun visitCallExpression(expression: KtCallExpression) {
            calls += expression
            super.visitCallExpression(expression)
        }

        override fun visitNamedFunction(function: KtNamedFunction) {
            if (function.name == null) super.visitNamedFunction(function)
        }

        override fun visitClassOrObject(classOrObject: KtClassOrObject) = Unit

        override fun visitPropertyAccessor(accessor: KtPropertyAccessor) = Unit
    }

    private enum class EmissionRole { Node, Claim, Other }
}

private val EXISTING_SWING_NODE: Name = Name.identifier("ExistingSwingNode")

private val SEPARATE_ROOTS: Set<String> =
    setOf(
        "org.jetbrains.compose.swing.components.Tray",
        "org.jetbrains.compose.swing.components.menu.ContextMenu",
        "org.jetbrains.compose.swing.components.menu.PopupMenu",
        "org.jetbrains.compose.swing.window.Dialog",
        "org.jetbrains.compose.swing.window.MenuBar",
        "org.jetbrains.compose.swing.window.Window",
    )

/**
 * Whether [call] sits in content that this body emits: none of the lambdas around it is a node's content, a
 * separate root's content or a lambda that runs in another composition.
 */
private fun KaSession.isInBodyContent(call: KtCallExpression): Boolean =
    enclosingLambdas(call).all { isBodyContent(it) }

/** Like [isInBodyContent], but a node's content lambda is let through, so that a node call in it still counts. */
private fun KaSession.isInNodeBodyContent(call: KtCallExpression): Boolean =
    enclosingLambdas(call).all { isNodeContent(it) || isBodyContent(it) }

private fun enclosingLambdas(call: KtCallExpression): List<KtLambdaExpression> =
    call.parents
        .takeWhile { it !is KtNamedFunction && it !is KtPropertyAccessor }
        .filterIsInstance<KtLambdaExpression>()
        .toList()

private fun hostCall(lambda: KtLambdaExpression): KtCallExpression? =
    lambda.parents
        .takeWhile { it !is KtDeclaration && it !is KtLambdaExpression }
        .filterIsInstance<KtCallExpression>()
        .firstOrNull()

/** Whether [this] is the top-level `ExistingSwingNode` of the node package. */
private fun CallableId?.isClaimCall(): Boolean =
    this != null && packageName == NODE_PACKAGE_NAME && classId == null && callableName == EXISTING_SWING_NODE

/** Whether [lambda] is the content of a node or of a claim, which places its content as the children of the node. */
private fun KaSession.isNodeContent(lambda: KtLambdaExpression): Boolean {
    val host = hostCall(lambda)?.resolveToCall()?.successfulFunctionCallOrNull()
    return host != null && (host.isNodeCall() || host.symbol.callableId.isClaimCall())
}

private fun KaSession.isBodyContent(lambda: KtLambdaExpression): Boolean {
    val host = hostCall(lambda)
    val resolved = host?.resolveToCall()?.successfulFunctionCallOrNull()
    val symbol = resolved?.symbol
    return when {
        host == null || resolved == null || symbol == null -> false
        resolved.isNodeCall() || symbol.callableId.isClaimCall() -> false
        symbol.callableId?.asSingleFqName()?.asString() in SEPARATE_ROOTS -> false
        symbol.hasComposableAnnotation() && symbol.returnType.isUnitType -> true
        else -> (symbol as? KaNamedFunctionSymbol)?.isInline == true && !isNoinlineArgument(resolved, lambda)
    }
}

private fun isNoinlineArgument(
    call: KaFunctionCall<*>,
    lambda: KtLambdaExpression,
): Boolean =
    call.valueArgumentMapping.entries
        .firstOrNull { KtPsiUtil.safeDeparenthesize(it.key) == lambda }
        ?.value
        ?.symbol
        ?.isNoinline == true

private fun swingNodeMixedMessage(owner: String): String =
    "`$owner` emits a raw Swing component together with other content. A Swing component placed directly " +
        "in a layout keeps its layout, state and listeners out of the composition's reach. " +
        "Move each component into its own composable that does nothing else, and build `$owner` " +
        "from component composables and the library's layouts."
