// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.TestConfig
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class BlockingCallInCompositionTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a blocking call in composable code`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        val source = "$HEADER\n$code"
        assertEquals(positions, lint(source).textsIn(source), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a call that cannot block composition`(
        label: String,
        code: String,
    ) {
        val source = "$HEADER\n$code"
        assertEquals(emptyList(), lint(source).textsIn(source), label)
    }

    @Test
    fun `names the call, the thread and the way out`() {
        val source = "$HEADER\n@Composable fun Sample() { Thread.sleep(10) }"

        assertEquals(
            "`Thread.sleep` can block the event dispatch thread. While it waits, the window cannot repaint or " +
                "handle input. Use a suspending call in `LaunchedEffect` or `produceState`, or move blocking " +
                "work to a background dispatcher with `withContext`.",
            lint(source).single().message,
        )
    }

    @ParameterizedTest(name = "{0}.invokeAndWait")
    @ValueSource(strings = ["SwingUtilities", "EventQueue"])
    fun `invokeAndWait on the event dispatch thread directs the caller to run the UI action there`(owner: String) {
        val source = "$HEADER\n@Composable fun Sample() { $owner.invokeAndWait { Unit } }"

        assertEquals(
            "`$owner.invokeAndWait` throws when called from the event dispatch thread. " +
                "Run the UI action directly in the effect that owns it.",
            lint(source).single().message,
        )
    }

    @Test
    fun `a configured invokeAndWait with the same display name receives ordinary blocking guidance`() {
        val source =
            """
            package SwingUtilities
            import androidx.compose.runtime.Composable
            fun invokeAndWait() {}
            @Composable fun Sample() { invokeAndWait() }
            """.trimIndent()
        val config = TestConfig("additionalReportedFunctions" to listOf("SwingUtilities.invokeAndWait"))

        assertEquals(
            "`SwingUtilities.invokeAndWait` can block the event dispatch thread. While it waits, the window " +
                "cannot repaint or handle input. Use a suspending call in `LaunchedEffect` or `produceState`, " +
                "or move blocking work to a background dispatcher with `withContext`.",
            lint(source, config).single().message,
        )
    }

    @Test
    fun `reports a static call renamed by an import alias`() {
        val source =
            """
            package sample

            import androidx.compose.runtime.Composable
            import java.lang.Thread.sleep as pause

            @Composable
            fun Sample() {
                pause(10)
            }
            """.trimIndent()

        assertEquals(listOf("pause(10)"), lint(source).textsIn(source))
    }

    @Test
    fun `reports semaphore acquires and timed attempts that may wait on the dispatch thread`() {
        val source =
            """
            $HEADER
            class Gatekeeper : java.util.concurrent.Semaphore(0) {
                override fun acquire() = super.acquire()
                fun acquire(key: String) {}
                fun tryAcquire(key: String, timeout: Long) = true
            }

            @Composable
            fun Sample(gate: Gatekeeper, timeout: Long) {
                gate.acquire()
                gate.acquire(2)
                gate.acquireUninterruptibly()
                SideEffect { gate.acquireUninterruptibly(3) }
                gate.tryAcquire(1, TimeUnit.SECONDS)
                gate.tryAcquire(2, timeout, TimeUnit.SECONDS)
                gate.tryAcquire()
                gate.tryAcquire(2)
                gate.tryAcquire(0L, TimeUnit.SECONDS)
                gate.tryAcquire(2, -1L, TimeUnit.SECONDS)
                gate.acquire("key")
                gate.tryAcquire("key", 2L)
                Clickable { gate.acquire(4) }
            }
            """.trimIndent()

        assertEquals(
            listOf(
                "acquire()",
                "acquire(2)",
                "acquireUninterruptibly()",
                "acquireUninterruptibly(3)",
                "tryAcquire(1, TimeUnit.SECONDS)",
                "tryAcquire(2, timeout, TimeUnit.SECONDS)",
            ),
            lint(source).textsIn(source),
        )
    }

    @Test
    fun `reports configured declarations and overrides only where composition can block`() {
        val source =
            """
            package sample

            import androidx.compose.runtime.Composable
            import sample.waitForService as waitNow

            interface Service { fun fetch(key: Int) }
            class Remote : Service { override fun fetch(key: Int) {} }
            class Cache { fun fetch(key: Int) {} }
            fun waitForService() {}
            fun onClick(action: () -> Unit) {}

            @Composable
            fun Screen() {
                Remote().fetch(1)
                Cache().fetch(2)
                waitNow()
                onClick { Remote().fetch(3) }
                Thread.sleep(1)
            }
            """.trimIndent()

        assertEquals(listOf("sleep(1)"), lint(source).textsIn(source))

        val config =
            TestConfig("additionalReportedFunctions" to listOf("sample.Service.fetch", "sample.waitForService"))
        val findings = lint(source, config)
        assertEquals(listOf("fetch(1)", "waitNow()", "sleep(1)"), findings.textsIn(source))
        assertEquals(
            listOf("sample.Service.fetch", "sample.waitForService", "Thread.sleep"),
            findings.map { it.message.substringAfter('`').substringBefore('`') },
        )
    }

    private fun lint(
        source: String,
        config: Config = Config.empty,
    ) = assertIs<AnalysisComposeSwingRuleAdapter>(detektRuleFactory("BlockingCallInComposition")(config))
        .lintWithContext(environment, source, NODE_UPDATER_STUBS, UPDATING_NODE_STUBS)

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import java.awt.EventQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.jetbrains.compose.swing.node.SwingNode

class Worker : Thread() {
    fun join(name: String) {}
}

class Result : java.util.concurrent.CompletableFuture<Int>() {
    fun get(name: String): Int = 1
}

class Gate : java.util.concurrent.CountDownLatch(1) {
    fun await(name: String) {}
}

class Pending {
    fun get(): Int = 1

    fun await() {}

    fun join() {}
}

fun runBlocking(name: String) {}

operator fun (() -> Unit).invoke(token: Int) {}

fun Clickable(onClick: () -> Unit) {}
"""

        private fun case(
            label: String,
            code: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, code.trimIndent(), positions.toList())

        private fun composable(body: String): String = "@Composable\nfun Sample() {\n$body\n}"

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(reportedCalls(), reportedSites(), reportedReceivers(), reportedEagerPaths()).flatten()

        private fun reportedCalls(): List<Arguments> =
            listOf(
                case("Thread.sleep", composable("Thread.sleep(10)"), "sleep(10)"),
                case("Thread.join", composable("Thread().join()"), "join()"),
                case("Thread.join with a timeout", composable("Thread().join(10)"), "join(10)"),
                case(
                    "Future.get",
                    "@Composable fun Sample(future: Future<Int>) { future.get() }",
                    "get()",
                ),
                case(
                    "Future.get with a timeout",
                    "@Composable fun Sample(future: Future<Int>) { future.get(1, TimeUnit.SECONDS) }",
                    "get(1, TimeUnit.SECONDS)",
                ),
                case("CountDownLatch.await", composable("CountDownLatch(1).await()"), "await()"),
                case("runBlocking", composable("runBlocking { delay(1) }"), "runBlocking { delay(1) }"),
                case(
                    "SwingUtilities.invokeAndWait",
                    composable("SwingUtilities.invokeAndWait { Unit }"),
                    "invokeAndWait { Unit }",
                ),
                case(
                    "EventQueue.invokeAndWait",
                    composable("EventQueue.invokeAndWait { Unit }"),
                    "invokeAndWait { Unit }",
                ),
            )

        private fun reportedSites(): List<Arguments> =
            listOf(
                case(
                    "a call in LaunchedEffect",
                    composable("LaunchedEffect(Unit) { Thread.sleep(10) }"),
                    "sleep(10)",
                ),
                case("a call in SideEffect", composable("SideEffect { Thread.sleep(10) }"), "sleep(10)"),
                case(
                    "a call in DisposableEffect",
                    composable("DisposableEffect(Unit) {\nThread.sleep(10)\nonDispose {}\n}"),
                    "sleep(10)",
                ),
                case(
                    "a call in onDispose",
                    composable("DisposableEffect(Unit) {\nonDispose { Thread.sleep(10) }\n}"),
                    "sleep(10)",
                ),
                case(
                    "a call in produceState",
                    composable("val state = produceState(0) { Thread.sleep(10) }"),
                    "sleep(10)",
                ),
                case("a call in remember", composable("remember { Thread.sleep(10) }"), "sleep(10)"),
                case(
                    "a call in rememberSaveable",
                    composable("rememberSaveable { Thread.sleep(10) }"),
                    "sleep(10)",
                ),
                case("a call in retain", composable("retain { Thread.sleep(10) }"), "sleep(10)"),
            ) + reportedInlineAndNodeSites()

        private fun reportedInlineAndNodeSites(): List<Arguments> =
            listOf(
                case("a call in an inline lambda", composable("listOf(1).forEach { Thread.sleep(10) }"), "sleep(10)"),
                case(
                    "a call in an effect through an inline lambda",
                    composable("LaunchedEffect(Unit) { listOf(1).forEach { Thread.sleep(10) } }"),
                    "sleep(10)",
                ),
                case(
                    "a call in the update lambda of a node",
                    composable("SwingNode(factory = { JLabel() }, update = { Thread.sleep(10) })"),
                    "sleep(10)",
                ),
                case(
                    "a call in a set block of a node update",
                    composable("SwingNode(factory = { JLabel() }, update = { set(1) { Thread().join() } })"),
                    "join()",
                ),
                case(
                    "a call in a composable lambda",
                    "val content: @Composable () -> Unit = { Thread.sleep(10) }",
                    "sleep(10)",
                ),
                case(
                    "a call in a composable function with an expression body",
                    "@Composable fun Sample() = Thread.sleep(10)",
                    "sleep(10)",
                ),
                case(
                    "several calls",
                    composable("Thread.sleep(10)\nrunBlocking { 1 }"),
                    "sleep(10)",
                    "runBlocking { 1 }",
                ),
            )

        private fun reportedEagerPaths(): List<Arguments> =
            listOf(
                case(
                    "a destructuring initializer",
                    composable("val (a, b) = run { Thread.sleep(1); Pair(1, 2) }"),
                    "sleep(1)",
                ),
                case(
                    "the initializer of an object expression",
                    composable("object { init { Thread.sleep(1) } }"),
                    "sleep(1)",
                ),
                case(
                    "a property initializer of an object expression",
                    composable("object { val slept = Thread.sleep(1) }"),
                    "sleep(1)",
                ),
                case("a lambda invoked in parentheses", composable("({ Thread.sleep(1) })()"), "sleep(1)"),
                case("a lambda invoked by name", composable("{ Thread.sleep(1) }.invoke()"), "sleep(1)"),
                case(
                    "a coroutineScope in an effect",
                    composable("LaunchedEffect(Unit) { coroutineScope { Thread.sleep(1) } }"),
                    "sleep(1)",
                ),
                case(
                    "a supervisorScope in an effect",
                    composable("LaunchedEffect(Unit) { supervisorScope { Thread.sleep(1) } }"),
                    "sleep(1)",
                ),
            )

        private fun reportedReceivers(): List<Arguments> =
            listOf(
                case("a Thread subclass", composable("Worker().join()"), "join()"),
                case(
                    "a Future subclass",
                    composable("Result().get()"),
                    "get()",
                ),
                case(
                    "a reassigned Future",
                    composable("var future = CompletableFuture.completedFuture(1)\nfuture = Result()\nfuture.get()"),
                    "get()",
                ),
                case(
                    "a user-defined factory named completedFuture",
                    composable("fun completedFuture() = Result()\ncompletedFuture().get()"),
                    "get()",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = listOf(passedSites(), passedCalls(), passedValues()).flatten()

        private fun passedSites(): List<Arguments> =
            listOf(
                case("a function that is not composable", "fun work() { Thread.sleep(10) }"),
                case("a property initializer", "val blocked = runBlocking { 1 }"),
                case("a plain lambda", "val work = { Thread.sleep(10) }"),
                case(
                    "an onClick callback",
                    composable("Clickable(onClick = { Thread.sleep(10) })"),
                ),
                case(
                    "a trailing click callback",
                    composable("Clickable { Thread.sleep(10) }"),
                ),
                case(
                    "a listener",
                    composable("JButton().addActionListener { Thread.sleep(10) }"),
                ),
                case(
                    "a node factory",
                    composable("SwingNode(factory = {\nThread.sleep(10)\nJLabel()\n})"),
                ),
                case(
                    "a callback inside rememberSaveable",
                    composable("rememberSaveable { Clickable { Thread.sleep(10) } }"),
                ),
                case(
                    "a callback inside retain",
                    composable("retain { Clickable { Thread.sleep(10) } }"),
                ),
                case(
                    "a callback inside an effect",
                    composable("LaunchedEffect(Unit) { Clickable { Thread.sleep(10) } }"),
                ),
                case(
                    "a lambda handed to another thread",
                    composable("thread { Thread.sleep(10) }"),
                ),
                case(
                    "a lambda handed to another dispatcher",
                    composable("LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Thread.sleep(10) } }"),
                ),
                case(
                    "a coroutine launched on another dispatcher",
                    composable("LaunchedEffect(Unit) { launch(Dispatchers.IO) { runBlocking { 1 } } }"),
                ),
                case(
                    "a lambda run by Runnable",
                    composable("Thread { Thread.sleep(10) }.start()"),
                ),
                case(
                    "an object expression in a composable",
                    composable("val task = object : Runnable { override fun run() { Thread.sleep(10) } }"),
                ),
                case(
                    "a local function in a composable",
                    composable("fun later() { Thread.sleep(10) }"),
                ),
            )

        private fun passedValues(): List<Arguments> =
            listOf(
                case("a lambda passed as a remember key", composable("remember({ Thread.sleep(1) }) { 0 }")),
                case("a lambda passed as a LaunchedEffect key", composable("LaunchedEffect({ Thread.sleep(1) }) {}")),
                case(
                    "a lambda passed as a DisposableEffect key",
                    composable("DisposableEffect({ Thread.sleep(1) }) { onDispose {} }"),
                ),
                case(
                    "a lambda passed as a produceState key",
                    composable("val state = produceState(0, { Thread.sleep(1) }) { }"),
                ),
                case(
                    "a lambda passed as the value of a set",
                    composable("SwingNode(factory = { JLabel() }, update = { set({ Thread.sleep(1) }) { } })"),
                ),
                case(
                    "a lambda that is the receiver of an invoke extension",
                    composable("({ Thread.sleep(1) }).invoke(1)"),
                ),
                case(
                    "a lambda called through an invoke extension operator",
                    composable("({ Thread.sleep(1) })(1)"),
                ),
                case("a lambda kept in a local", composable("val later = { Thread.sleep(1) }")),
                case(
                    "a method of an object expression",
                    composable("object { fun later() { Thread.sleep(1) } }"),
                ),
                case(
                    "a coroutine on another dispatcher inside coroutineScope",
                    composable(
                        "LaunchedEffect(Unit) { coroutineScope { withContext(Dispatchers.IO) { Thread.sleep(1) } } }",
                    ),
                ),
            )

        private fun passedCalls(): List<Arguments> =
            listOf(
                case("delay in an effect", composable("LaunchedEffect(Unit) { delay(10) }")),
                case(
                    "Deferred.await in an effect",
                    composable("LaunchedEffect(Unit) { async { 1 }.await() }"),
                ),
                case(
                    "Job.join in an effect",
                    composable("LaunchedEffect(Unit) { launch { }.join() }"),
                ),
                case("invokeLater", composable("SwingUtilities.invokeLater {}")),
                case("an already completed future", composable("CompletableFuture.completedFuture(1).get()")),
                case(
                    "a completed future held through local aliases",
                    composable(
                        "val ready = CompletableFuture.completedFuture(1)\nval alias: Future<Int> = ready\n" +
                            "alias.get(1, TimeUnit.SECONDS)",
                    ),
                ),
                case(
                    "an exceptionally completed future",
                    composable("CompletableFuture.failedFuture<Int>(IllegalStateException()).get()"),
                ),
                case(
                    "a Future call that does not wait",
                    composable("val future: Future<Int> = CompletableFuture.completedFuture(1)\nfuture.isDone"),
                ),
                case("a receiver that is not a Thread", composable("Pending().join()")),
                case("a receiver that is not a Future", composable("Pending().get()")),
                case("a receiver that is not a CountDownLatch", composable("Pending().await()")),
                case("an unrelated join overload on a Thread subclass", composable("Worker().join(\"name\")")),
                case("an unrelated get overload on a Future subclass", composable("Result().get(\"name\")")),
                case("an unrelated await overload on a CountDownLatch subclass", composable("Gate().await(\"name\")")),
                case("a function named runBlocking of another origin", composable("runBlocking(\"name\")")),
                case("Thread.currentThread", composable("Thread.currentThread()")),
            )
    }
}
