// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.runtime.ExecutionSite
import org.jetbrains.compose.swing.rules.runtime.ExecutionSites
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid

/**
 * Reports `SwingUtilities.invokeLater`, `EventQueue.invokeLater` and `javax.swing.Timer.start` called while
 * composing: in the composition body, in a `remember` calculation, and directly in the `update` lambda of a node,
 * which Compose Runtime calls during composition. Code that runs right where it is written counts too: an inline
 * lambda, an immediately invoked lambda, a destructuring initializer, an object expression's initializer and a
 * `coroutineScope` block. Calls in an effect, in a `set`, `update` or `reconcile` block of a node `update` lambda
 * (deferred to apply time), in a node `factory` and in a callback such as a click handler or a listener are not
 * reported. A lambda passed as a value, such as a `remember` key, is a callback and is not reported. Constructing
 * a `Timer` schedules nothing and is not reported either. A `start` call is matched on the receiver type and the
 * declaration, so a subclass of `Timer` counts when the call resolves to `Timer.start` or an override of it, not
 * to an unrelated overload. Configure additional scheduling functions by fully qualified name in
 * `additionalReportedFunctions`.
 *
 * The rule resolves calls and types, so it runs only under the type-resolving tasks (`detektMain`, `detektTest`,
 * `detektTestFixtures`). A call that does not resolve is never reported.
 */
internal object WorkScheduledDuringComposition : ComposeSwingRule {
    override val id: String = "WorkScheduledDuringComposition"
    override val description: String =
        "Posting a Swing event or starting a Swing timer during composition can schedule work for a discarded pass"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val invokeLater = Name.identifier("invokeLater")
    private val start = Name.identifier("start")
    private val schedulers =
        setOf(
            CallableId(ClassId.fromString("javax/swing/SwingUtilities"), invokeLater),
            CallableId(ClassId.fromString("java/awt/EventQueue"), invokeLater),
        )
    private val timer = ClassId.fromString("javax/swing/Timer")

    private val schedulerFqNames = schedulers.map { it.asSingleFqName() }.toSet()

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            private val additionalReportedFunctions = AdditionalReportedFunctions(config)

            override fun visitCallExpression(expression: KtCallExpression) {
                val name = expression.calleeExpression?.text
                val named = name == invokeLater.asString() || name == start.asString()
                if (!named &&
                    !additionalReportedFunctions.mayMatch(expression) &&
                    name !in expression.containingKtFile.aliasesFor(schedulerFqNames)
                ) {
                    return
                }
                val message =
                    runCatching {
                        analyze(expression) {
                            val call =
                                expression.resolveToCall()?.successfulFunctionCallOrNull()
                                    ?: return@analyze null
                            val diagnostic =
                                builtInMessage(call)
                                    ?: additionalReportedFunctions
                                        .match(
                                            this,
                                            call.symbol,
                                        )?.let(::configuredSchedulingMessage)
                            val composing = setOf(ExecutionSite.COMPOSITION, ExecutionSite.NODE_UPDATE_LAMBDA)
                            diagnostic?.takeIf { ExecutionSites.of(this, expression) in composing }
                        }
                    }.getOrNull() ?: return
                reporter.report(expression, message)
            }
        }

    private fun KaSession.builtInMessage(call: KaFunctionCall<*>): String? {
        val callee = call.symbol.callableId ?: return null
        return when {
            callee in schedulers -> schedulingMessage("${callee.classId?.shortClassName}.invokeLater", LAUNCHED_EFFECT)

            callee.callableName == start && isTimerStart(call) &&
                isOrOverrides(call.symbol, CallableId(timer, start)) -> schedulingMessage("Timer.start", TIMER_EFFECT)

            else -> null
        }
    }

    private fun KaSession.isTimerStart(call: KaCallableMemberCall<*, *>): Boolean =
        call.partiallyAppliedSymbol.dispatchReceiver
            ?.type
            ?.isSubtypeOf(timer) == true
}

private const val LAUNCHED_EFFECT = "Move the work into a `LaunchedEffect` keyed on its inputs."
private const val TIMER_EFFECT =
    "Start the timer in a `DisposableEffect` keyed on the timer and stop it in `onDispose`."

private fun schedulingMessage(
    call: String,
    remedy: String,
): String =
    "`$call` is called while composing. Scheduled work can run even if Compose abandons this pass, " +
        "and recomposition can schedule it again. $remedy"

private fun configuredSchedulingMessage(call: String): String =
    "`$call` is called while composing. Recomposition can enqueue work repeatedly or discard the composition. " +
        "Schedule the work from a keyed effect after composition applies."
