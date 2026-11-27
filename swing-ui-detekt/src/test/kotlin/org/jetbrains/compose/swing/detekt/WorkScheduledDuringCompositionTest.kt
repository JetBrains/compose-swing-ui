// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.TestConfig
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkScheduledDuringCompositionTest {
    @Test
    fun `configured scheduler is additive and only reports while composing`() {
        val source =
            """
            package sample

            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.LaunchedEffect
            import java.awt.EventQueue

            interface Scheduler {
                fun invokeLater(action: Runnable)
                fun invokeLater(action: Runnable, priority: Int)
            }
            interface Other { fun invokeLater(action: Runnable) }

            @Composable fun show(scheduler: Scheduler, other: Other, priority: Int, action: Runnable) {
                scheduler.invokeLater(action)
                scheduler.invokeLater(action, priority)
                other.invokeLater { action.run() }
                LaunchedEffect(scheduler) { scheduler.invokeLater({ action.run() }, priority) }
                EventQueue.invokeLater { }
            }
            """.trimIndent()
        val id = "WorkScheduledDuringComposition"
        val config = TestConfig("additionalReportedFunctions" to listOf("sample.Scheduler.invokeLater"))
        assertEquals(listOf("invokeLater { }"), ComposeSwingRuleLint.lint(id, source).textsIn(source))
        assertEquals(
            listOf("invokeLater(action)", "invokeLater(action, priority)", "invokeLater { }"),
            ComposeSwingRuleLint.lint(id, source, config).textsIn(source),
        )
    }

    @Test
    fun `configured scheduler reports enqueue directly in composition`() {
        val source =
            """
            package sample

            import androidx.compose.runtime.Composable

            interface Scheduler { fun enqueue(action: () -> Unit) }

            @Composable fun show(scheduler: Scheduler) {
                scheduler.enqueue { }
            }
            """.trimIndent()
        val config = TestConfig("additionalReportedFunctions" to listOf("sample.Scheduler.enqueue"))
        val findings = ComposeSwingRuleLint.lint("WorkScheduledDuringComposition", source, config)
        assertEquals(listOf("enqueue { }"), findings.textsIn(source))
    }

    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports scheduling from the composition body`(
        label: String,
        body: String,
        positions: List<String>,
    ) {
        assertEquals(positions, lint(body).textsIn(source(body)), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report scheduling outside the composition body`(
        label: String,
        body: String,
    ) {
        assertEquals(emptyList(), lint(body).textsIn(source(body)), label)
    }

    @Test
    fun `names the call, the cause and the effects to use`() {
        val finding = lint("SwingUtilities.invokeLater { }").single()

        assertEquals(
            "`SwingUtilities.invokeLater` is called while composing. Scheduled work can run even if Compose " +
                "abandons this pass, and recomposition can schedule it again. Move the work into a " +
                "`LaunchedEffect` keyed on its inputs.",
            finding.message,
        )
    }

    @Test
    fun `tells the caller how to manage the timer lifetime`() {
        assertEquals(
            "`Timer.start` is called while composing. Scheduled work can run even if Compose abandons this pass, " +
                "and recomposition can schedule it again. Start the timer in a `DisposableEffect` keyed on the " +
                "timer and stop it in `onDispose`.",
            lint("Timer(100) { }.start()").single().message,
        )
    }

    @Test
    fun `reports invokeLater renamed by an import alias`() {
        val code =
            """
            package sample

            import androidx.compose.runtime.Composable
            import javax.swing.SwingUtilities.invokeLater as post

            @Composable
            fun show() {
                post { }
            }
            """.trimIndent()

        val findings = ComposeSwingRuleLint.lint("WorkScheduledDuringComposition", code)
        assertEquals(listOf("post { }"), findings.textsIn(code))
    }

    @Test
    fun `does not report in a function that is not composable`() {
        val code =
            """
            import java.awt.EventQueue

            fun schedule() {
                EventQueue.invokeLater { }
            }
            """.trimIndent()

        assertEquals(emptyList(), ComposeSwingRuleLint.lint("WorkScheduledDuringComposition", code).textsIn(code))
    }

    companion object {
        private fun source(body: String): String =
            """
            package sample

            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.DisposableEffect
            import androidx.compose.runtime.LaunchedEffect
            import androidx.compose.runtime.SideEffect
            import androidx.compose.runtime.remember
            import java.awt.EventQueue
            import javax.swing.JLabel
            import javax.swing.SwingUtilities
            import javax.swing.Timer
            import org.jetbrains.compose.swing.node.SwingNode

            class Ticker(delay: Int) : Timer(delay, null) {
                fun start(name: String) {}
            }

            fun onClick(action: () -> Unit) {}

            @Composable
            fun show() {
                $body
            }
            """.trimIndent()

        private fun lint(body: String) =
            ComposeSwingRuleLint.lint(
                "WorkScheduledDuringComposition",
                source(body),
                dependencyContents = arrayOf(NODE_UPDATER_STUBS, UPDATING_NODE_STUBS),
            )

        private fun case(
            label: String,
            body: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, body, positions.toList())

        private fun clean(
            label: String,
            body: String,
        ): Arguments = Arguments.of(label, body)

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(
                case(
                    "SwingUtilities.invokeLater in the body",
                    "SwingUtilities.invokeLater { println() }",
                    "invokeLater { println() }",
                ),
                case(
                    "EventQueue.invokeLater in the body",
                    "EventQueue.invokeLater { println() }",
                    "invokeLater { println() }",
                ),
                case("Timer.start in the body", "Timer(100) { }.start()", "start()"),
                case("a timer in a local, started in the body", "val t = Timer(100) { }; t.start()", "start()"),
                case("start on a subclass of Timer", "Ticker(100).start()", "start()"),
                case(
                    "invokeLater in a remember calculation",
                    "remember { SwingUtilities.invokeLater { }; 1 }",
                    "invokeLater { }",
                ),
                case(
                    "Timer.start in a remember calculation",
                    "remember { Timer(1) { }.also { it.start() } }",
                    "start()",
                ),
                case(
                    "invokeLater in a let on the composition path",
                    "1.let { SwingUtilities.invokeLater { } }",
                    "invokeLater { }",
                ),
                case("invokeLater in an if branch", "if (true) SwingUtilities.invokeLater { }", "invokeLater { }"),
                case(
                    "invokeLater directly in a node update lambda",
                    "SwingNode(factory = { JLabel() }, update = { SwingUtilities.invokeLater { } })",
                    "invokeLater { }",
                ),
                case(
                    "invokeLater in a destructuring initializer",
                    "val (a, b) = run { SwingUtilities.invokeLater { }; Pair(1, 2) }",
                    "invokeLater { }",
                ),
                case(
                    "invokeLater in the initializer of an object expression",
                    "object { init { SwingUtilities.invokeLater { } } }",
                    "invokeLater { }",
                ),
                case(
                    "invokeLater in a lambda invoked in parentheses",
                    "({ SwingUtilities.invokeLater { } })()",
                    "invokeLater { }",
                ),
                case(
                    "invokeLater in a lambda invoked by name",
                    "{ SwingUtilities.invokeLater { } }.invoke()",
                    "invokeLater { }",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            listOf(
                clean("invokeLater in a LaunchedEffect", "LaunchedEffect(Unit) { SwingUtilities.invokeLater { } }"),
                clean(
                    "Timer.start in a DisposableEffect",
                    "DisposableEffect(Unit) { val t = Timer(1) { }; t.start(); onDispose { t.stop() } }",
                ),
                clean("invokeLater in a SideEffect", "SideEffect { EventQueue.invokeLater { } }"),
                clean("an unrelated start overload on a subclass of Timer", "Ticker(100).start(\"name\")"),
                clean("constructing a Timer", "val t = remember { Timer(100) { } }"),
                clean("invokeLater in a click callback", "onClick { SwingUtilities.invokeLater { } }"),
                clean("Timer.start in a listener lambda", "onClick { Timer(1) { }.start() }"),
                clean(
                    "invokeLater in a node factory",
                    "SwingNode(factory = { SwingUtilities.invokeLater { }; JLabel() })",
                ),
                clean("a start call on another type", "Thread { }.start()"),
                clean(
                    "an invokeLater of another type",
                    "object { fun invokeLater(block: () -> Unit) {} }.invokeLater { }",
                ),
                clean("invokeLater in a thread body", "Thread { SwingUtilities.invokeLater { } }"),
                clean(
                    "invokeLater in a set block of a node update",
                    "SwingNode(factory = { JLabel() }, update = { set(1) { SwingUtilities.invokeLater { } } })",
                ),
                clean(
                    "invokeLater in a lambda passed as a remember key",
                    "remember({ SwingUtilities.invokeLater { } }) { 0 }",
                ),
                clean(
                    "invokeLater in a lambda passed as the value of a set",
                    "SwingNode(factory = { JLabel() }, update = { set({ SwingUtilities.invokeLater { } }) { } })",
                ),
                clean("invokeLater in a lambda kept in a local", "val later = { SwingUtilities.invokeLater { } }"),
                clean(
                    "invokeLater in a method of an object expression",
                    "object { fun later() { SwingUtilities.invokeLater { } } }",
                ),
            )
    }
}
