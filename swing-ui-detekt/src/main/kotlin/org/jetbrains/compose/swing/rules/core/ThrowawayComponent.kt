// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.node.argumentExpression
import org.jetbrains.compose.swing.rules.core.node.isNodeCall
import org.jetbrains.compose.swing.rules.core.node.mayBeNodeCall
import org.jetbrains.compose.swing.rules.core.node.referencedSymbol
import org.jetbrains.compose.swing.rules.runtime.composeRuntimeResolves
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelectorOrThis
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a `java.awt.Component` built only to read something from it.
 *
 * A constructor call of a `Component` subtype is reported when its result is used only as the receiver of member
 * reads, directly as in `JLabel().getFontMetrics(font)` or `JButton().background`, or through a local `val` whose
 * every use is a member read or write and at least one is a read, as in
 * `val probe = JLabel(); probe.text = text; probe.preferredSize`. A read is a member property read or a call of a
 * member whose name starts with `get` or `is`; a write is a member property write or a call of a member whose name
 * starts with `set`. Showing the component with `setVisible` or the `isVisible` property is not a write. A read of a
 * part that is itself a component, as in `root.contentPane.preferredSize`, counts as a use of the component, so the
 * next step of the chain is classified in its place.
 *
 * A throwaway component answers for a component nobody shows. Its look-and-feel defaults are those installed when it
 * was built, not those of the component they are applied to, and a look-and-feel change never reaches it. Its font
 * metrics use a default rendering context, not the target component's. In composable code it is built again on every
 * recomposition unless remembered. The fix leaves a default undeclared, so the component keeps what its look and feel
 * installs, or reads it from the component the node owns, and measures metrics or a size in layout, from the
 * component that is placed.
 *
 * Not reported: a component that is stored, returned, passed as an argument, added to a container, shown, used as the
 * receiver of an extension such as `apply`, or used by any other member call. Also not reported is a component given
 * another component through a call argument or an assignment, on itself or on one of its parts, as in
 * `root.contentPane.add(child)` or `root.defaultButton = button`, a part that escapes instead of being read further,
 * and a component built inside the `factory` argument of a `SwingNode` or `MenuNode` call, whatever expression it is.
 * A local `var` is not checked.
 *
 * The rule runs in every source set of a module where `androidx.compose.runtime.Composable` resolves, in composable
 * and other code alike. It resolves calls and types, so it runs only under the type-resolving tasks. A call that does
 * not resolve is never reported.
 */
internal object ThrowawayComponent : ComposeSwingRule {
    override val id: String = "ThrowawayComponent"
    override val description: String =
        "Read a default, a metric or a size from the component that is shown, not from one built only to be read"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                val site = expression.readSite() ?: return
                val throwaway =
                    expression.composeRuntimeResolves() &&
                        analyze(expression) {
                            isComponentConstructor(expression) && !isInNodeFactory(expression) &&
                                onlyRead(if (site is KtProperty) usesOf(site) else listOf(site))
                        }
                if (throwaway) reporter.report(expression, MESSAGE)
            }
        }

    /**
     * The local `val` that [this] call initializes, or the qualified expression it is the receiver of, or null when
     * the call is used any other way.
     */
    private fun KtCallExpression.readSite(): KtExpression? {
        if (calleeExpression !is KtNameReferenceExpression) return null
        val built = getQualifiedExpressionForSelectorOrThis().outermostParentheses()
        return when (val parent = built.parent) {
            is KtQualifiedExpression -> parent.takeIf { it.receiverExpression === built }
            is KtProperty -> parent.takeIf { it.isLocal && !it.isVar && it.initializer === built }
            else -> null
        }
    }

    private fun KaSession.isComponentConstructor(call: KtCallExpression): Boolean =
        call.resolveToCall()?.successfulFunctionCallOrNull()?.symbol is KaConstructorSymbol &&
            call.expressionType?.isSubtypeOf(COMPONENT) == true

    private fun KaSession.isInNodeFactory(call: KtCallExpression): Boolean =
        call.parents.filterIsInstance<KtCallExpression>().any { node ->
            val factory =
                node
                    .takeIf { it.mayBeNodeCall() }
                    ?.resolveToCall()
                    ?.successfulFunctionCallOrNull()
                    ?.takeIf { it.isNodeCall() }
                    ?.argumentExpression(Name.identifier("factory"))
            factory != null && factory.isAncestor(call, strict = true)
        }

    /** The qualified expressions that use [local] as their receiver, or null when any other use is made of it. */
    private fun KaSession.usesOf(local: KtProperty): List<KtQualifiedExpression>? {
        val symbol = local.symbol
        val references =
            local.parent
                .collectDescendantsOfType<KtNameReferenceExpression> { it.getReferencedName() == local.name }
                .filter { referencedSymbol(it) == symbol }
        val uses =
            references.mapNotNull { reference ->
                val received = reference.outermostParentheses()
                (received.parent as? KtQualifiedExpression)?.takeIf { it.receiverExpression === received }
            }
        return uses.takeIf { it.size == references.size }
    }

    /** Whether every one of [uses] reads or writes a member and at least one reads. */
    private fun KaSession.onlyRead(uses: List<KtExpression>?): Boolean {
        val classifier = UseClassifier(this)
        val accesses =
            uses?.map { (it as? KtQualifiedExpression)?.let { use -> classifier.accessOf(use) } ?: Access.OTHER }
        return accesses != null && Access.OTHER !in accesses && Access.READ in accesses
    }
}

/** How a use treats the component: it reads a member, writes one, or does anything else with it. */
private enum class Access { READ, WRITE, OTHER }

private fun KtExpression.outermostParentheses(): KtExpression =
    generateSequence(this) { it.parent as? KtParenthesizedExpression }.last()

/** Classifies the steps of a qualified chain that starts at a use of a component, resolving in [session]. */
private class UseClassifier(
    private val session: KaSession,
) {
    /**
     * The access [step] makes. A step that gives the component another component is [Access.OTHER]. A read of a part
     * that is itself a component counts as the component, so the next step is classified in its place, and a part
     * that is not the receiver of a further step escapes.
     */
    fun accessOf(step: KtQualifiedExpression): Access {
        val access = if (givesComponent(step)) Access.OTHER else memberAccessOf(step)
        if (access != Access.READ || !isComponent(step)) return access
        val received = step.outermostParentheses()
        val next = (received.parent as? KtQualifiedExpression)?.takeIf { it.receiverExpression === received }
        return if (next == null) Access.OTHER else accessOf(next)
    }

    private fun isComponent(expression: KtExpression): Boolean =
        with(session) { expression.expressionType?.isSubtypeOf(COMPONENT) == true }

    /** Whether [step] calls with a component argument or is assigned a component, as `root.defaultButton = button`. */
    private fun givesComponent(step: KtQualifiedExpression): Boolean {
        val arguments = (step.selectorExpression as? KtCallExpression)?.valueArguments.orEmpty()
        val assigned =
            (step.parent as? KtBinaryExpression)
                ?.takeIf { it.left === step && it.operationToken in KtTokens.ALL_ASSIGNMENTS }
                ?.right
        return arguments.any { it.getArgumentExpression()?.let(::isComponent) == true } ||
            assigned?.let(::isComponent) == true
    }

    private fun memberAccessOf(use: KtQualifiedExpression): Access =
        with(session) {
            when (val selector = use.selectorExpression) {
                is KtCallExpression -> {
                    selector
                        .resolveToCall()
                        ?.successfulFunctionCallOrNull()
                        ?.symbol
                        ?.takeIf { it.receiverParameter == null }
                        ?.callableId
                        ?.callableName
                        ?.asString()
                        .let { memberCallAccess(it) }
                }

                is KtNameReferenceExpression -> {
                    val property = use.resolveToCall()?.successfulVariableAccessCall()?.symbol
                    val assignment = (use.parent as? KtBinaryExpression)?.takeIf { it.left === use }
                    when {
                        property == null || property.receiverParameter != null -> Access.OTHER
                        assignment?.operationToken !in KtTokens.ALL_ASSIGNMENTS -> Access.READ
                        selector.getReferencedName() == "isVisible" -> Access.OTHER
                        else -> Access.WRITE
                    }
                }

                else -> {
                    Access.OTHER
                }
            }
        }

    private fun memberCallAccess(name: String?): Access =
        when {
            name == null || name == "setVisible" -> Access.OTHER
            name.startsWith("get") || name.startsWith("is") -> Access.READ
            name.startsWith("set") -> Access.WRITE
            else -> Access.OTHER
        }
}

private val COMPONENT: ClassId = ClassId.fromString("java/awt/Component")

private const val MESSAGE: String =
    "This component is built only to read something from it, so the value belongs to a component nobody shows. " +
        "Its look-and-feel defaults and font metrics can differ from those of the component the value is used for. " +
        "Leave a default undeclared so the component keeps its own, and measure the component that is placed, in " +
        "layout."
