// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.TestConfig
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals

class DirectSchedulingInSwingNodeTest {
    @Test
    fun `configured scheduler reports in node members and apply-time updates`() {
        val source =
            HEADER +
                """
                interface Scheduler { fun invokeLater(action: Runnable) }
                class N : SwingModifier.Node() {
                    fun post(scheduler: Scheduler, action: Runnable) {
                        scheduler.invokeLater(action)
                        Elsewhere.invokeLater { action.run() }
                        requestAfterValidation { scheduler.invokeLater { action.run() } }
                        EventQueue.invokeLater { }
                    }
                }
                @Composable fun show(scheduler: Scheduler, action: Runnable) {
                    scheduler.invokeLater { action.run() }
                    SwingNode(factory = { JLabel() }, update = { update(1) { scheduler.invokeLater(action) } })
                }
                """.trimIndent()
        val config = TestConfig("additionalReportedFunctions" to listOf("sample.Scheduler.invokeLater"))
        assertEquals(listOf("invokeLater { }"), lint(source).textsIn(source))
        val findings = lint(source, config)
        assertEquals(
            listOf("invokeLater(action)", "invokeLater { }", "invokeLater(action)"),
            findings.textsIn(source),
        )
        assertEquals(
            "`sample.Scheduler.invokeLater` posts work that can run after the node detaches. To defer work " +
                "during Swing validation, use `requestAfterValidation` on the attached node with a stable callback " +
                "so pending requests coalesce. If this scheduler is required, cancel the work on detach or check " +
                "`isAttached` in its callback.",
            findings.first().message,
        )
        assertEquals(
            "`sample.Scheduler.invokeLater` posts work from a node update. The callback can run after the " +
                "component is released. Apply ordinary property changes directly in the update block. " +
                "If this scheduler is required, cancel the work from a modifier node on detach or check " +
                "`isAttached` in its callback.",
            findings.last().message,
        )
    }

    @Test
    fun `configured scheduler reports enqueue in node members`() {
        val source =
            HEADER +
                """
                interface Scheduler { fun enqueue(action: () -> Unit) }
                class N : SwingModifier.Node() {
                    fun post(scheduler: Scheduler) {
                        scheduler.enqueue { }
                    }
                }
                """.trimIndent()
        val config = TestConfig("additionalReportedFunctions" to listOf("sample.Scheduler.enqueue"))
        assertEquals(listOf("enqueue { }"), lint(source, config).textsIn(source))
    }

    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a raw deferral from a node`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        val source = "$HEADER\n$code"
        assertEquals(positions, lint(source).textsIn(source), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a deferral outside a node or another call`(
        label: String,
        code: String,
    ) {
        val source = "$HEADER\n$code"
        assertEquals(emptyList(), lint(source).textsIn(source), label)
    }

    @Test
    fun `names the call, the cause and the API to use`() {
        val source = "$HEADER\nclass N : SwingComponentNode<JLabel>() { fun run() { EventQueue.invokeLater { } } }"

        assertEquals(
            "`EventQueue.invokeLater` posts work that can run after the node detaches. To defer work during " +
                "Swing validation, use `requestAfterValidation` on the attached node with a stable callback " +
                "so pending requests coalesce. If this scheduler is required, cancel the work on detach or " +
                "check `isAttached` in its callback.",
            lint(source).single().message,
        )
    }

    @Test
    fun `tells a node update block to run the work directly`() {
        val source =
            "$HEADER\n@Composable fun show() { " +
                "SwingNode(factory = { JLabel() }, update = { update(1) { SwingUtilities.invokeLater { } } }) }"

        assertEquals(
            "`SwingUtilities.invokeLater` posts work from a node update. The callback can run after the " +
                "component is released. Apply ordinary property changes directly in the update block. " +
                "If this scheduler is required, cancel the work from a modifier node on detach or check " +
                "`isAttached` in its callback.",
            lint(source).single().message,
        )
    }

    @Test
    fun `explains when a constructed timer can outlive the node`() {
        val source = "$HEADER\nclass N : SwingModifier.Node() { fun run() { Timer(0) { } } }"

        assertEquals(
            "This node creates a zero-delay Swing timer. Once started, it can keep firing after the node detaches. " +
                "If this timer belongs to the node, start it on attach and stop it on detach.",
            lint(source).single().message,
        )
    }

    @Test
    fun `reports invokeLater renamed by an import alias`() {
        val source =
            """
            package sample

            import javax.swing.SwingUtilities.invokeLater as post
            import org.jetbrains.compose.swing.modifier.SwingModifier

            class N : SwingModifier.Node() {
                fun run() {
                    post { }
                }
            }
            """.trimIndent()

        assertEquals(listOf("post { }"), lint(source).textsIn(source))
    }

    @Test
    fun `does not report invokeLater inside a renamed requestAfterValidation`() {
        val source =
            """
            package sample

            import javax.swing.SwingUtilities
            import org.jetbrains.compose.swing.modifier.SwingModifier
            import org.jetbrains.compose.swing.node.requestAfterValidation as defer

            class N : SwingModifier.Node() {
                fun run() {
                    defer { SwingUtilities.invokeLater { } }
                }
            }
            """.trimIndent()

        assertEquals(emptyList(), lint(source).textsIn(source))
    }

    @Test
    fun `reports invokeLater beside a renamed requestAfterValidation`() {
        val source =
            """
            package sample

            import javax.swing.SwingUtilities
            import org.jetbrains.compose.swing.modifier.SwingModifier
            import org.jetbrains.compose.swing.node.requestAfterValidation as defer

            class N : SwingModifier.Node() {
                fun run() {
                    SwingUtilities.invokeLater { }
                    defer { }
                }
            }
            """.trimIndent()

        assertEquals(listOf("invokeLater { }"), lint(source).textsIn(source))
    }

    @Test
    fun `does not report an invokeLater that does not resolve`() {
        val source =
            """
            package sample

            import org.jetbrains.compose.swing.modifier.SwingModifier

            class N : SwingModifier.Node() {
                fun run() {
                    invokeLater { }
                }
            }
            """.trimIndent()

        assertEquals(emptyList(), lint(source).textsIn(source))
    }

    companion object {
        private const val HEADER =
            """
            package sample

            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.LaunchedEffect
            import java.awt.EventQueue
            import javax.swing.JLabel
            import javax.swing.SwingUtilities
            import javax.swing.Timer
            import javax.swing.Timer as DeferredTimer
            import org.jetbrains.compose.swing.modifier.SwingModifier
            import org.jetbrains.compose.swing.node.SwingComponentNode
            import org.jetbrains.compose.swing.node.SwingNode
            import org.jetbrains.compose.swing.node.requestAfterValidation

            object Elsewhere {
                fun invokeLater(block: () -> Unit) {}
            }
            """

        private fun lint(
            source: String,
            config: Config = Config.empty,
        ) = ComposeSwingRuleLint.lint(
            "DirectSchedulingInSwingNode",
            source,
            config,
            dependencyContents =
                arrayOf(
                    """
                    package org.jetbrains.compose.swing.modifier

                    interface SwingModifier {
                        abstract class Node
                    }
                    """.trimIndent(),
                    """
                    package org.jetbrains.compose.swing.node

                    import androidx.compose.runtime.Composable
                    import java.awt.Component
                    import org.jetbrains.compose.swing.modifier.SwingModifier

                    open class SwingComponentNode<out C : Component>

                    class SwingNodeUpdater<T : Component> {
                        fun <V> update(value: V, block: T.(V) -> Unit) {}
                    }

                    fun <T : SwingModifier.Node> T.requestAfterValidation(action: (T) -> Unit) {}

                    fun <N : SwingComponentNode<*>> N.requestAfterValidation(action: (N) -> Unit) {}

                    @Composable
                    fun <T : Component> SwingNode(factory: () -> T, update: SwingNodeUpdater<T>.() -> Unit = {}) {}
                    """.trimIndent(),
                ),
        )

        private fun case(
            label: String,
            code: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, code, positions.toList())

        private fun clean(
            label: String,
            code: String,
        ): Arguments = Arguments.of(label, code)

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(
                case(
                    "SwingUtilities.invokeLater in a modifier node function",
                    "class N : SwingModifier.Node() { fun run() { SwingUtilities.invokeLater { } } }",
                    "invokeLater { }",
                ),
                case(
                    "EventQueue.invokeLater in a component node function",
                    "class N : SwingComponentNode<JLabel>() { fun run() { EventQueue.invokeLater { } } }",
                    "invokeLater { }",
                ),
                case(
                    "Timer renamed by an import alias",
                    "class N : SwingModifier.Node() { fun run() { DeferredTimer(0) { } } }",
                    "DeferredTimer(0) { }",
                ),
                case(
                    "invokeLater in a node property getter",
                    "class N : SwingModifier.Node() { " +
                        "val action: Int get() { SwingUtilities.invokeLater { }; return 1 } }",
                    "invokeLater { }",
                ),
                case(
                    "invokeLater in a lambda inside a node function",
                    "class N : SwingModifier.Node() { " +
                        "fun run() { listOf(1).forEach { SwingUtilities.invokeLater { } } } }",
                    "invokeLater { }",
                ),
                case(
                    "invokeLater in a node update block",
                    "@Composable fun show() { " +
                        "SwingNode(factory = { JLabel() }, " +
                        "update = { update(1) { SwingUtilities.invokeLater { } } }) }",
                    "invokeLater { }",
                ),
                case(
                    "invokeLater evaluated before requestAfterValidation is called",
                    "class N : SwingModifier.Node() { " +
                        "fun run() { requestAfterValidation(run { SwingUtilities.invokeLater { }; { n: N -> } }) } }",
                    "invokeLater { }",
                ),
                case(
                    "Timer with a zero delay in a node function",
                    "class N : SwingModifier.Node() { fun run() { Timer(0) { } } }",
                    "Timer(0) { }",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            listOf(
                clean(
                    "invokeLater in a composable body",
                    "@Composable fun show() { SwingUtilities.invokeLater { } }",
                ),
                clean(
                    "invokeLater in an effect",
                    "@Composable fun show() { LaunchedEffect(Unit) { SwingUtilities.invokeLater { } } }",
                ),
                clean(
                    "invokeLater in a node factory",
                    "@Composable fun show() { SwingNode(factory = { SwingUtilities.invokeLater { }; JLabel() }) }",
                ),
                clean("invokeLater in a top-level function", "fun schedule() { SwingUtilities.invokeLater { } }"),
                clean(
                    "invokeLater in a class that is not a node",
                    "class Plain { fun run() { SwingUtilities.invokeLater { } } }",
                ),
                clean(
                    "invokeLater in a class nested in a node",
                    "class N : SwingModifier.Node() { class Inner { fun run() { SwingUtilities.invokeLater { } } } }",
                ),
                clean(
                    "invokeLater in the node update lambda, which belongs to WorkScheduledDuringComposition",
                    "@Composable fun show() { " +
                        "SwingNode(factory = { JLabel() }, update = { SwingUtilities.invokeLater { } }) }",
                ),
                clean(
                    "invokeLater in a node init block",
                    "class N : SwingModifier.Node() { init { SwingUtilities.invokeLater { } } }",
                ),
                clean(
                    "another invokeLater in a node function",
                    "class N : SwingModifier.Node() { fun run() { Elsewhere.invokeLater { } } }",
                ),
                clean(
                    "invokeAndWait in a node function",
                    "class N : SwingModifier.Node() { fun run() { SwingUtilities.invokeAndWait { } } }",
                ),
                clean(
                    "a Timer with a delay in a node function",
                    "class N : SwingModifier.Node() { fun run() { Timer(100) { } } }",
                ),
                clean(
                    "invokeLater in the lambda handed to requestAfterValidation",
                    "class N : SwingModifier.Node() { " +
                        "fun run() { requestAfterValidation { SwingUtilities.invokeLater { } } } }",
                ),
            )
    }
}
