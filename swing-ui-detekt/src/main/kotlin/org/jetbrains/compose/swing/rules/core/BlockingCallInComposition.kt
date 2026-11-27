// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.node.argumentExpression
import org.jetbrains.compose.swing.rules.psi.resolvedPropertyInitializer
import org.jetbrains.compose.swing.rules.runtime.ExecutionSite
import org.jetbrains.compose.swing.rules.runtime.ExecutionSites
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector

/**
 * Reports a call that blocks the thread it runs on, in composable code and in a node `update` lambda: the
 * composition body, an effect (`SideEffect`, `DisposableEffect`, `LaunchedEffect`, `produceState`), an inline
 * lambda passed from there, and the `update` lambda of a node. The calls are `Thread.sleep`, `Thread.join`,
 * `Future.get`, `CountDownLatch.await`, `Semaphore.acquire`, `Semaphore.acquireUninterruptibly`, timed
 * `Semaphore.tryAcquire`, `runBlocking`, `SwingUtilities.invokeAndWait` and `EventQueue.invokeAndWait`.
 * Configure other blocking functions by their fully qualified declaration names in `additionalReportedFunctions`.
 * Instance calls match the JDK declaration and its overrides. A future supplied by
 * `CompletableFuture.completedFuture` or `failedFuture` has already completed, so reading it never waits.
 * A semaphore's untimed `tryAcquire` overloads and calls with a known nonpositive timeout return immediately.
 *
 * A node `factory`, a callback such as a click handler or a listener, and a lambda handed to another thread or
 * dispatcher (`thread`, `launch`, `withContext`) are not composable code and are not reported. Suspend calls such
 * as `delay`, `Deferred.await` and `Job.join` do not block the thread and are not reported.
 *
 * The rule resolves calls and types, so it runs only under the type-resolving tasks (`detektMain`, `detektTest`,
 * `detektTestFixtures`). A call that does not resolve is never reported. A static call renamed by an import alias
 * is reported under its written alias, so `import java.lang.Thread.sleep as pause` followed by `pause(1)` counts.
 */
internal object BlockingCallInComposition : ComposeSwingRule {
    override val id: String = "BlockingCallInComposition"
    override val description: String = "Composable code should not block the event dispatch thread"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Error
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val thread = ClassId.fromString("java/lang/Thread")
    private val future = ClassId.fromString("java/util/concurrent/Future")
    private val semaphore = ClassId.fromString("java/util/concurrent/Semaphore")
    private val completedFutureFactories =
        setOf("completedFuture", "failedFuture").mapTo(mutableSetOf()) {
            CallableId(ClassId.fromString("java/util/concurrent/CompletableFuture"), Name.identifier(it))
        }
    private val staticCalls =
        mapOf(
            CallableId(thread, Name.identifier("sleep")) to blockingMessage("Thread.sleep"),
            CallableId(ClassId.fromString("javax/swing/SwingUtilities"), Name.identifier("invokeAndWait")) to
                invokeAndWaitMessage("SwingUtilities.invokeAndWait"),
            CallableId(ClassId.fromString("java/awt/EventQueue"), Name.identifier("invokeAndWait")) to
                invokeAndWaitMessage("EventQueue.invokeAndWait"),
            CallableId(FqName("kotlinx.coroutines"), Name.identifier("runBlocking")) to blockingMessage("runBlocking"),
        )

    /** The member name, the type that declares it and how a finding names the call. */
    private class BlockingMember(
        val receiver: ClassId,
        val label: String,
    )

    private val members =
        mapOf(
            "join" to BlockingMember(thread, "Thread.join"),
            "get" to BlockingMember(future, "Future.get"),
            "acquire" to BlockingMember(semaphore, "Semaphore.acquire"),
            "acquireUninterruptibly" to BlockingMember(semaphore, "Semaphore.acquireUninterruptibly"),
            "tryAcquire" to BlockingMember(semaphore, "Semaphore.tryAcquire"),
            "await" to
                BlockingMember(ClassId.fromString("java/util/concurrent/CountDownLatch"), "CountDownLatch.await"),
        )
    private val names = staticCalls.keys.map { it.callableName.asString() }.toSet() + members.keys
    private val staticFqNames = staticCalls.keys.map { it.asSingleFqName() }.toSet()

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            private val additionalReportedFunctions = AdditionalReportedFunctions(config)

            override fun visitCallExpression(expression: KtCallExpression) {
                val name = expression.calleeExpression?.text
                if (name !in names &&
                    !additionalReportedFunctions.mayMatch(expression) &&
                    name !in expression.containingKtFile.aliasesFor(staticFqNames)
                ) {
                    return
                }
                val message =
                    runCatching {
                        analyze(expression) {
                            val call = expression.resolveToCall()?.successfulFunctionCallOrNull() ?: return@analyze null
                            val diagnostic =
                                builtInMessage(expression, call)
                                    ?: additionalReportedFunctions.match(this, call.symbol)?.let(::blockingMessage)
                            diagnostic?.takeIf { ExecutionSites.of(this, expression) != ExecutionSite.OUTSIDE }
                        }
                    }.getOrNull() ?: return
                reporter.report(expression, message)
            }
        }

    private fun KaSession.builtInMessage(
        expression: KtCallExpression,
        call: KaFunctionCall<*>,
    ): String? {
        val callee = call.symbol.callableId ?: return null
        return staticCalls[callee] ?: members[callee.callableName.asString()]
            ?.takeIf { member ->
                val callMember: KaCallableMemberCall<*, *> = call
                callMember.partiallyAppliedSymbol.dispatchReceiver
                    ?.type
                    ?.isSubtypeOf(member.receiver) == true &&
                    isOrOverrides(call.symbol, CallableId(member.receiver, callee.callableName))
            }?.takeUnless { it.receiver == future && readsCompletedFuture(expression) }
            ?.takeUnless { callee.callableName.asString() == "tryAcquire" && !mayWaitForPermits(call) }
            ?.let { blockingMessage(it.label) }
    }

    private fun KaSession.mayWaitForPermits(call: KaFunctionCall<*>): Boolean {
        val parameters = call.symbol.valueParameters
        // Both timed overloads end in (long timeout, TimeUnit unit).
        val timeout = parameters.getOrNull(parameters.size - 2) ?: return false
        val duration = call.argumentExpression(timeout.name)?.evaluate()?.value as? Number
        return duration == null || duration.toLong() > 0
    }

    private fun KaSession.readsCompletedFuture(call: KtCallExpression): Boolean {
        var receiver = KtPsiUtil.deparenthesize(call.getQualifiedExpressionForSelector()?.receiverExpression)
        while (receiver is KtSimpleNameExpression) {
            val initializer =
                receiver.resolvedPropertyInitializer()?.takeIf { it.textOffset < receiver.textOffset }
            receiver = KtPsiUtil.deparenthesize(initializer)
        }
        val factory =
            receiver
                ?.resolveToCall()
                ?.successfulFunctionCallOrNull()
                ?.symbol
                ?.callableId
        return factory in completedFutureFactories
    }
}

/** The import aliases for [declarations] in this file. */
internal fun KtFile.aliasesFor(declarations: Set<FqName>): Set<String> =
    importDirectives
        .filter { it.aliasName != null && it.importedFqName in declarations }
        .mapNotNull { it.aliasName }
        .toSet()

/** Whether [symbol] is [declared] or overrides it. */
internal fun KaSession.isOrOverrides(
    symbol: KaFunctionSymbol,
    declared: CallableId,
): Boolean =
    symbol.callableId == declared ||
        (symbol as? KaNamedFunctionSymbol)?.let { named ->
            named.fakeOverrideOriginal.callableId == declared ||
                named.allOverriddenSymbols.any { it.callableId == declared }
        } == true

private fun blockingMessage(call: String): String =
    "`$call` can block the event dispatch thread. While it waits, the window cannot repaint or handle input. " +
        "Use a suspending call in `LaunchedEffect` or `produceState`, or move blocking work to a background " +
        "dispatcher with `withContext`."

private fun invokeAndWaitMessage(call: String): String =
    "`$call` throws when called from the event dispatch thread. Run the UI action directly in the effect that owns it."
