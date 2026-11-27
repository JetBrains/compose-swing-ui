// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.psi.isJdkUiDeclaration
import org.jetbrains.compose.swing.rules.runtime.ExecutionSite
import org.jetbrains.compose.swing.rules.runtime.ExecutionSites
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid

/**
 * Reports a call of `revalidate`, `repaint`, `invalidate`, `validate`, `doLayout` or `paintImmediately` on a
 * `java.awt.Component` in composable code: the body of a composable function or lambda, an inline lambda passed
 * from there, the lambdas of `SideEffect`, `DisposableEffect`, `LaunchedEffect` and `produceState`, and the statements
 * written directly in a node `update` lambda, which run during composition.
 *
 * The built-in calls must be members of the JDK's `java.awt` or `javax.swing`, or overrides of them, on a
 * `java.awt.Component` subtype. Configure `additionalReportedFunctions` with the fully qualified names of layout
 * or validation functions subject to the same restrictions.
 * Callbacks, listeners and node `factory` lambdas are not composable code and are not reported. The `set`,
 * `update` and `reconcile` blocks inside a node `update` lambda run at apply time and are checked by
 * `SwingNodeUpdateRepeatsInvalidation`.
 *
 * A call from the composition body reaches Swing before the pass applies. A call from an effect can repeat a
 * setter's request or hide a missing request in a custom setter. An effect may repaint state that no Swing
 * property write tracks.
 *
 * The rule resolves calls, so it runs only under the type-resolving tasks. A call that does not resolve is never
 * reported.
 */
internal object SwingInvalidationInComposition : ComposeSwingRule {
    override val id: String = "SwingInvalidationInComposition"
    override val description: String = "Composable code should not request a layout or a paint on a Swing component"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Error
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val names = setOf("revalidate", "repaint", "invalidate", "validate", "doLayout", "paintImmediately")
    private val composing = setOf(ExecutionSite.COMPOSITION, ExecutionSite.EFFECT, ExecutionSite.NODE_UPDATE_LAMBDA)

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            private val additionalReportedFunctions = AdditionalReportedFunctions(config)

            override fun visitCallExpression(expression: KtCallExpression) {
                val name = (expression.calleeExpression as? KtSimpleNameExpression)?.getReferencedName()
                if (name !in names && !additionalReportedFunctions.mayMatch(expression)) return
                val message =
                    runCatching {
                        analyze(expression) {
                            val site = ExecutionSites.of(this, expression)
                            if (site !in composing) return@analyze null
                            val call = expression.resolveToCall()?.successfulFunctionCallOrNull() ?: return@analyze null
                            val memberName =
                                call.symbol.callableId
                                    ?.callableName
                                    ?.asString()
                            val label =
                                if (memberName in names && isComponentMethod(call)) {
                                    memberName.takeUnless { site == ExecutionSite.EFFECT && it == "repaint" }
                                } else {
                                    additionalReportedFunctions.match(this, call.symbol)
                                }
                            label?.let { invalidationInCompositionMessage(it, site) }
                        }
                    }.getOrNull() ?: return
                reporter.report(expression, message)
            }
        }

    private fun KaSession.isComponentMethod(call: KaFunctionCall<*>): Boolean {
        val symbol = call.symbol
        val member: KaCallableMemberCall<*, *> = call
        return (listOf(symbol) + symbol.allOverriddenSymbols).any { declaration ->
            declaration.isJdkUiDeclaration() &&
                declaration.callableId?.classId?.packageFqName in setOf(FqName("java.awt"), FqName("javax.swing"))
        } &&
            member.partiallyAppliedSymbol.dispatchReceiver
                ?.type
                ?.isSubtypeOf(ClassId.fromString("java/awt/Component")) == true
    }
}

private fun invalidationInCompositionMessage(
    name: String,
    site: ExecutionSite,
): String {
    val problem =
        if (site == ExecutionSite.EFFECT) {
            "Calling `$name` in an effect can repeat a setter's request or hide a missing request in the setter."
        } else {
            "Calling `$name` while composing reaches Swing before the changes apply, even if Compose abandons the pass."
        }
    return "$problem Apply the change through its composable, a modifier or a node updater. " +
        "In a custom setter, call `revalidate()` when preferred size changes or `repaint()` for a paint-only change."
}
