// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RevealApiBypassedTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a component scrolled by hand in composable code`(
        label: String,
        body: String,
        positions: List<String>,
    ) {
        val code = source(body)
        assertEquals(positions, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a scroll outside composable code or on another receiver`(
        label: String,
        body: String,
    ) {
        val code = source(body)
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `does not report a scroll in a function that is not composable`() {
        val code = "$HEADER\nfun scroll(list: JList<String>) { list.ensureIndexIsVisible(1) }"
        assertEquals(emptyList(), lint(code).textsIn(code))
    }

    @Test
    fun `names the problem, the reason and the way out`() {
        val finding = lint(source("SideEffect { list.ensureIndexIsVisible(1) }")).single()

        assertEquals(
            "This call scrolls a Swing widget directly. It ties the request to a particular widget instance. " +
                "Pass the same state holder to the widget and the caller. Use `revealIndex` for a list, " +
                "`revealRow` for a table, `revealPath` for a tree, or `revealRect` or `scroll` for a viewport.",
            finding.message,
        )
    }

    private fun lint(code: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("RevealApiBypassed"))
            .lintWithContext(
                environment,
                code,
                COMPOSABLE_STUBS,
                NODE_UPDATER_STUBS,
                UPDATING_NODE_STUBS,
                """
            package androidx.compose.runtime

            @Composable
            inline fun <T> remember(calculation: () -> T): T = calculation()

            @Composable
            fun SideEffect(effect: () -> Unit) {}
        """,
            )

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
            package sample

            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.LaunchedEffect
            import androidx.compose.runtime.SideEffect
            import androidx.compose.runtime.remember
            import java.awt.Point
            import java.awt.Rectangle
            import javax.swing.JComponent
            import javax.swing.JList
            import javax.swing.JPanel
            import javax.swing.JScrollPane
import javax.swing.JTextArea
            import javax.swing.JTable
            import javax.swing.JTree
            import javax.swing.JViewport
            import javax.swing.tree.TreePath
            import org.jetbrains.compose.swing.node.SwingNode

            class Feed {
                fun ensureIndexIsVisible(index: Int) {}

                fun scrollRectToVisible(rect: Rectangle) {}
            }

            class ListState {
                fun revealIndex(index: Int): Boolean = true
            }

            class NamedList : JList<String>()

            class Canvas : JPanel() {
                override fun scrollRectToVisible(aRect: Rectangle) {}
            }
        """

        private fun source(body: String): String =
            """
            $HEADER

            @Composable
            fun show(
                list: JList<String>,
                namedList: NamedList,
                tree: JTree,
                table: JTable,
                area: JTextArea,
                pane: JScrollPane,
                viewport: JViewport,
                component: JComponent,
                canvas: Canvas,
                feed: Feed,
                state: ListState,
                items: List<Int>,
                path: TreePath,
                rect: Rectangle,
            ) {
                $body
            }
            """.trimIndent()

        @JvmStatic
        fun reported(): List<Arguments> = reportedCalls() + reportedSites()

        private fun reportedCalls(): List<Arguments> =
            listOf(
                Arguments.of(
                    "an ensureIndexIsVisible on a list from a parameter",
                    "SideEffect { list.ensureIndexIsVisible(1) }",
                    listOf("ensureIndexIsVisible(1)"),
                ),
                Arguments.of(
                    "a scrollPathToVisible on a tree",
                    "LaunchedEffect(1) { tree.scrollPathToVisible(path) }",
                    listOf("scrollPathToVisible(path)"),
                ),
                Arguments.of(
                    "a scrollRowToVisible on a tree",
                    "LaunchedEffect(1) { tree.scrollRowToVisible(0) }",
                    listOf("scrollRowToVisible(0)"),
                ),
                Arguments.of(
                    "a scrollRectToVisible on a table",
                    "LaunchedEffect(1) { table.scrollRectToVisible(table.getCellRect(0, 0, true)) }",
                    listOf("scrollRectToVisible(table.getCellRect(0, 0, true))"),
                ),
                Arguments.of(
                    "a scrollRectToVisible on a viewport",
                    "viewport.scrollRectToVisible(rect)",
                    listOf("scrollRectToVisible(rect)"),
                ),
                Arguments.of(
                    "an assignment to viewPosition through a scroll pane",
                    "pane.viewport.viewPosition = Point(0, 5)",
                    listOf("pane.viewport.viewPosition = Point(0, 5)"),
                ),
                Arguments.of(
                    "a setViewPosition call",
                    "viewport.setViewPosition(Point(0, 1))",
                    listOf("setViewPosition(Point(0, 1))"),
                ),
                Arguments.of(
                    "an assignment to viewPosition in an effect",
                    "SideEffect { viewport.viewPosition = Point(0, 5) }",
                    listOf("viewport.viewPosition = Point(0, 5)"),
                ),
            )

        private fun reportedSites(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a call in a nested inline lambda on a list subclass",
                    "items.forEach { value -> items.let { namedList.ensureIndexIsVisible(value) } }",
                    listOf("ensureIndexIsVisible(value)"),
                ),
                Arguments.of(
                    "a scrollRectToVisible in a with on a table",
                    "with(table) { scrollRectToVisible(rect) }",
                    listOf("scrollRectToVisible(rect)"),
                ),
                Arguments.of(
                    "a call on an implicit receiver",
                    "with(list) { ensureIndexIsVisible(0) }",
                    listOf("ensureIndexIsVisible(0)"),
                ),
                Arguments.of(
                    "a call on a with receiver that is a parameter",
                    "with(namedList) { ensureIndexIsVisible(0) }",
                    listOf("ensureIndexIsVisible(0)"),
                ),
                Arguments.of(
                    "a call in a with on a value that remember only passes through",
                    "val held = remember { list }\nwith(held) { ensureIndexIsVisible(0) }",
                    listOf("ensureIndexIsVisible(0)"),
                ),
                Arguments.of(
                    "an assignment in a with on a parameter nested in a with on an owned value",
                    "val own = remember { JScrollPane() }\n" +
                        "SideEffect { with(own) { with(viewport) { viewPosition = Point(0, 1) } } }",
                    listOf("viewPosition = Point(0, 1)"),
                ),
                Arguments.of(
                    "a call on a value that remember only passes through",
                    "val held = remember { list }\nheld.ensureIndexIsVisible(0)",
                    listOf("ensureIndexIsVisible(0)"),
                ),
                Arguments.of(
                    "each scroll of several",
                    "list.ensureIndexIsVisible(0)\ntree.scrollRowToVisible(1)",
                    listOf("ensureIndexIsVisible(0)", "scrollRowToVisible(1)"),
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = passedSites() + passedReceivers()

        private fun passedSites(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a node update",
                    "SwingNode(factory = { JList<String>() }, update = { set(1) { ensureIndexIsVisible(it) } })",
                ),
                Arguments.of("a listener", "list.addListSelectionListener { list.ensureIndexIsVisible(0) }"),
                Arguments.of("a callback variable", "val onClick: () -> Unit = { list.ensureIndexIsVisible(0) }"),
                Arguments.of("a local function", "fun reveal() { list.ensureIndexIsVisible(0) }"),
                Arguments.of(
                    "a node factory",
                    "SwingNode(factory = { JList<String>().also { it.ensureIndexIsVisible(0) } })",
                ),
                Arguments.of("a lambda handed to a thread", "Thread { list.ensureIndexIsVisible(0) }.start()"),
            )

        private fun passedReceivers(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a list the function builds with remember",
                    "val own = remember { JList<String>() }\nSideEffect { own.ensureIndexIsVisible(0) }",
                ),
                Arguments.of(
                    "a scroll pane the function builds with remember",
                    "val own = remember { JScrollPane().apply { } }\n" +
                        "SideEffect { own.viewport.viewPosition = Point(0, 1) }",
                ),
                Arguments.of(
                    "an unqualified call in a with on an owned list",
                    "val own = remember { JList<String>() }\nSideEffect { with(own) { ensureIndexIsVisible(0) } }",
                ),
                Arguments.of(
                    "an unqualified call in an apply on an owned list",
                    "val own = remember { JList<String>() }\nSideEffect { own.apply { ensureIndexIsVisible(0) } }",
                ),
                Arguments.of(
                    "an unqualified assignment in a with on an owned viewport",
                    "val own = remember { JScrollPane().apply { } }\n" +
                        "SideEffect { with(own.viewport) { viewPosition = Point(0, 1) } }",
                ),
                Arguments.of("a method of the same name on another class", "feed.ensureIndexIsVisible(1)"),
                Arguments.of("a scrollRectToVisible on another class", "feed.scrollRectToVisible(rect)"),
                Arguments.of("a scrollRectToVisible on a text area without a reveal", "area.scrollRectToVisible(rect)"),
                Arguments.of("a scrollRectToVisible on a component type", "component.scrollRectToVisible(rect)"),
                Arguments.of(
                    "a call on a subclass that overrides scrollRectToVisible",
                    "canvas.scrollRectToVisible(rect)",
                ),
                Arguments.of("a reveal on a state holder", "state.revealIndex(1)"),
                Arguments.of("a read of viewPosition", "val position = viewport.viewPosition"),
                Arguments.of("an assignment to another property", "pane.viewport.view = list"),
                Arguments.of(
                    "a call on a receiver that does not resolve",
                    "SideEffect { missing.ensureIndexIsVisible(1) }",
                ),
            )
    }
}
