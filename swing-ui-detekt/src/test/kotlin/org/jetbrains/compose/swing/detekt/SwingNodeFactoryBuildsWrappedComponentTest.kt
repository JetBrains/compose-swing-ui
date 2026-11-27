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

class SwingNodeFactoryBuildsWrappedComponentTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a factory that builds a component the library wraps`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, positionsIn("$HEADER\n$code"), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a factory that builds anything else`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), positionsIn("$HEADER\n$code"), label)
    }

    @Test
    fun `names the class and its composable`() {
        val finding = lint("$HEADER\n@Composable fun Show() { SwingNode { JTextPane() } }").single()

        assertEquals(
            "This `factory` builds a `JTextPane`, which the library already provides as a composable. " +
                "A node built here lacks the composable's style kind. Use `TextPane` from " +
                "`org.jetbrains.compose.swing.components.text`.",
            finding.message,
        )
    }

    @Test
    fun `gives only the reason that holds for a component that reports no user changes`() {
        val finding = lint("$HEADER\n@Composable fun Show() { SwingNode(factory = { JLabel() }) }").single()

        assertEquals(
            "This `factory` builds a `JLabel`, which the library already provides as a composable. " +
                "A node built here lacks the composable's style kind. Use `Label` from " +
                "`org.jetbrains.compose.swing.components`.",
            finding.message,
        )
    }

    @Test
    fun `names the subclass and its base`() {
        val finding = lint("$HEADER\n@Composable fun Show() { SwingNode { JBTree() } }").single()

        assertEquals(
            "This `factory` builds a `JBTree`, a subclass of `JTree`, which the library already provides as a " +
                "composable. A node built here lacks the composable's style kind. Use `Tree` from " +
                "`org.jetbrains.compose.swing.components.selection` and pass the subclass as its `factory`.",
            finding.message,
        )
    }

    @Test
    fun `names a local subclass by its simple name`() {
        val finding =
            lint("$HEADER\n@Composable fun Show() { class LocalTree : JTree(); SwingNode { LocalTree() } }").single()

        assertEquals(
            "This `factory` builds a `LocalTree`, a subclass of `JTree`, which the library already provides as a " +
                "composable. A node built here lacks the composable's style kind. Use `Tree` from " +
                "`org.jetbrains.compose.swing.components.selection` and pass the subclass as its `factory`.",
            finding.message,
        )
    }

    @Test
    fun `points a subclass of a table class at the factory parameter`() {
        val finding =
            lint(
                "$HEADER\n" +
                    """
                    private class Grid : JTable()

                    @Composable fun Show() { SwingNode { Grid() } }
                    """.trimIndent(),
            ).single()

        assertEquals(
            "This `factory` builds a `Grid`, a subclass of `JTable`, which the library already provides as a " +
                "composable. A node built here lacks the composable's style kind. Use `Table` from " +
                "`org.jetbrains.compose.swing.components.selection` and pass the subclass as its `factory`.",
            finding.message,
        )
    }

    @Test
    fun `does not report in the file that declares the library's composable`() {
        assertEquals(
            emptyList(),
            positionsIn(
                """
                package org.jetbrains.compose.swing.components

                import androidx.compose.runtime.Composable
                import javax.swing.JLabel
                import org.jetbrains.compose.swing.node.SwingNode

                @Composable fun Label() {}

                @Composable fun Show() { SwingNode { JLabel() } }
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `reports in another file of the module that declares the composable`() {
        assertEquals(
            listOf("JLabel()"),
            positionsIn(
                """
                package org.jetbrains.compose.swing.components

                import androidx.compose.runtime.Composable
                import javax.swing.JLabel
                import org.jetbrains.compose.swing.node.SwingNode

                @Composable fun Show() { SwingNode { JLabel() } }
                """.trimIndent(),
                """
                package org.jetbrains.compose.swing.components

                import androidx.compose.runtime.Composable

                @Composable fun Label() {}
                """.trimIndent(),
            ),
        )
    }

    private fun positionsIn(
        code: String,
        vararg more: String,
    ) = lint(code, *more).map { positionOf(code, it.entity.location.text.start, it.entity.location.text.end) }

    private fun lint(
        code: String,
        vararg more: String,
    ) = assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("SwingNodeFactoryBuildsWrappedComponent"))
        .lintWithContext(
            environment,
            code,
            COMPOSABLE_STUBS,
            """
package org.jetbrains.compose.swing.node

import java.awt.Component

fun <T : Component> SwingNode(factory: () -> T) {}

fun <T : Component> MenuNode(factory: () -> T) {}

fun <T : Component> ExistingSwingNode(component: T) {}
""",
            """
package other

import javax.swing.JPanel

fun SwingNode(factory: () -> JPanel) {}
""",
            """
package external

import javax.swing.JComponent

open class Widget : JComponent()
""",
            """
package subclasses

import javax.swing.JTree

class JBTree : JTree()
""",
            *more,
        )

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import java.awt.Canvas
import javax.swing.JButton
import javax.swing.JColorChooser
import javax.swing.JLabel
import javax.swing.JLayer
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollBar
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.JTextPane
import javax.swing.JTree
import external.Widget
import org.jetbrains.compose.swing.node.ExistingSwingNode
import org.jetbrains.compose.swing.node.MenuNode
import org.jetbrains.compose.swing.node.SwingNode
import subclasses.JBTree
"""

        @JvmStatic
        fun reported(): List<Arguments> =
            buildList {
                addAll(reportedClasses())
                addAll(reportedForms())
                addAll(reportedSubclasses())
            }

        private fun reportedClasses(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a plain constructor call",
                    "@Composable fun Show() { SwingNode { JLabel() } }",
                    listOf("JLabel()"),
                ),
                Arguments.of(
                    "a text pane",
                    "@Composable fun Show() { SwingNode { JTextPane() } }",
                    listOf("JTextPane()"),
                ),
                Arguments.of(
                    "a generic layer",
                    "@Composable fun Show() { SwingNode { JLayer<JPanel>() } }",
                    listOf("JLayer<JPanel>()"),
                ),
                Arguments.of(
                    "a qualified table",
                    "@Composable fun Show() { SwingNode { javax.swing.JTable() } }",
                    listOf("JTable()"),
                ),
            )

        private fun reportedSubclasses(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a subclass declared in the same file",
                    """
                    private class ActionButton : JTree()

                    @Composable fun Show() { SwingNode { ActionButton() } }
                    """.trimIndent(),
                    listOf("ActionButton()"),
                ),
                Arguments.of(
                    "a subclass declared in another source file",
                    "@Composable fun Show() { SwingNode { JBTree() } }",
                    listOf("JBTree()"),
                ),
                Arguments.of(
                    "a subclass of a subclass",
                    """
                    private open class Base : JTree()
                    private class Derived : Base()

                    @Composable fun Show() { SwingNode { Derived() } }
                    """.trimIndent(),
                    listOf("Derived()"),
                ),
                Arguments.of(
                    "a subclass with constructor arguments and apply",
                    """
                    private class Field(columns: Int) : JTree()

                    @Composable fun Show() { SwingNode { Field(10).apply { isOpaque = false } } }
                    """.trimIndent(),
                    listOf("Field(10)"),
                ),
            )

        private fun reportedForms(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a JPanel with apply",
                    "@Composable fun Show() { SwingNode(factory = { JPanel().apply { isOpaque = false } }) }",
                    listOf("JPanel()"),
                ),
                Arguments.of(
                    "a constructor call followed by also",
                    "@Composable fun Show() { SwingNode { JButton().also { it.text = \"a\" } } }",
                    listOf("JButton()"),
                ),
                Arguments.of(
                    "apply followed by also",
                    "@Composable fun Show() { SwingNode { JPanel().apply { isOpaque = false }.also { } } }",
                    listOf("JPanel()"),
                ),
                Arguments.of(
                    "a qualified constructor call",
                    "@Composable fun Show() { SwingNode { javax.swing.JTextField(10) } }",
                    listOf("JTextField(10)"),
                ),
                Arguments.of(
                    "a parenthesized constructor call",
                    "@Composable fun Show() { SwingNode { (JLabel()) } }",
                    listOf("JLabel()"),
                ),
                Arguments.of(
                    "the last expression after other statements",
                    "@Composable fun Show() { SwingNode { println(); JLabel() } }",
                    listOf("JLabel()"),
                ),
                Arguments.of(
                    "a MenuNode factory",
                    "@Composable fun Show() { MenuNode { JMenuItem() } }",
                    listOf("JMenuItem()"),
                ),
                Arguments.of(
                    "a nested JDK class in a MenuNode factory",
                    "@Composable fun Show() { MenuNode { JPopupMenu.Separator() } }",
                    listOf("Separator()"),
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            buildList {
                addAll(passedSubclasses())
                addAll(passedUnwrapped())
                addAll(passedForms())
            }

        private fun passedSubclasses(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a menu subclass in a MenuNode",
                    """
                    private class Entry : JMenuItem()

                    @Composable fun Show() { MenuNode { Entry() } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a JPanel subclass with custom painting",
                    """
                    private class DecoratedPanel : JPanel() {
                        override fun paintComponent(g: java.awt.Graphics) { super.paintComponent(g) }
                    }

                    @Composable fun Show() { SwingNode { DecoratedPanel() } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a subclass of a compiled library subclass of a wrapped class",
                    """
                    private class Renderer : javax.swing.table.DefaultTableCellRenderer()

                    @Composable fun Show() { SwingNode { Renderer() } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a subclass of a class that is not a table class",
                    """
                    private class Pane : Widget()

                    @Composable fun Show() { SwingNode { Pane() } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a subclass whose composable cannot run in a MenuNode",
                    """
                    private class Name : JLabel()

                    @Composable fun Show() { MenuNode { Name() } }
                    """.trimIndent(),
                ),
            )

        private fun passedUnwrapped(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a JDK component the library does not wrap",
                    "@Composable fun Show() { SwingNode { JColorChooser() } }",
                ),
                Arguments.of(
                    "a scroll bar",
                    "@Composable fun Show() { SwingNode { JScrollBar() } }",
                ),
                Arguments.of(
                    "an awt component the library does not wrap",
                    "@Composable fun Show() { SwingNode { Canvas() } }",
                ),
                Arguments.of(
                    "a subclass of a JDK class the library does not wrap",
                    """
                    private class Chooser : JColorChooser()

                    @Composable fun Show() { SwingNode { Chooser() } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a component declared outside the JDK packages",
                    "@Composable fun Show() { SwingNode { Widget() } }",
                ),
            )

        private fun passedForms(): List<Arguments> =
            listOf(
                Arguments.of(
                    "an anonymous subclass",
                    "@Composable fun Show() { SwingNode { object : JLabel() {} } }",
                ),
                Arguments.of(
                    "a factory that returns an existing instance",
                    "@Composable fun Show(label: JLabel) { SwingNode { label } }",
                ),
                Arguments.of(
                    "a factory that builds before its last expression",
                    "@Composable fun Show(label: JLabel) { SwingNode { JLabel(); label } }",
                ),
                Arguments.of(
                    "a constructor call followed by let",
                    "@Composable fun Show() { SwingNode { JLabel().let { it } } }",
                ),
                Arguments.of(
                    "a call that is not a constructor",
                    "fun make(): JLabel = JLabel()\n@Composable fun Show() { SwingNode { make() } }",
                ),
                Arguments.of(
                    "a node of another package",
                    "@Composable fun Show() { other.SwingNode { JPanel() } }",
                ),
                Arguments.of(
                    "a component whose composable cannot run in a MenuNode",
                    "@Composable fun Show() { MenuNode { JLabel() } }",
                ),
                Arguments.of(
                    "a menu component in a SwingNode",
                    "@Composable fun Show() { SwingNode { JMenuItem() } }",
                ),
                Arguments.of(
                    "ExistingSwingNode",
                    "@Composable fun Show() { ExistingSwingNode(JLabel()) }",
                ),
                Arguments.of(
                    "a constructor call outside a node factory",
                    "@Composable fun Show() { val label = JLabel(); label.text = \"a\" }",
                ),
            )
    }
}
