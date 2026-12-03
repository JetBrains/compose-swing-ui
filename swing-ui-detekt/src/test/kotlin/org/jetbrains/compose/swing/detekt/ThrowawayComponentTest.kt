// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import org.jetbrains.compose.swing.rules.runtime.ComposeFqNames
import org.jetbrains.kotlin.name.FqName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals

class ThrowawayComponentTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a component built only to read something from it`(
        label: String,
        body: String,
        positions: List<String>,
    ) {
        val code = source(body)
        assertEquals(positions, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed", "handedIn")
    fun `does not report a component that is used`(
        label: String,
        body: String,
    ) {
        val code = source(body)
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `reports outside a composable and passes a returned local`() {
        val code =
            source("") +
                """

                fun lineHeight(font: Font): Int = JLabel().getFontMetrics(font).height

                fun label(text: String): JLabel {
                    val label = JLabel(text)
                    label.text = text
                    val size = label.preferredSize
                    return label
                }
                """.trimIndent()

        assertEquals(listOf("JLabel()"), lint(code).textsIn(code))
    }

    @Test
    fun `does not report in a module without the Compose runtime`() {
        val previous = ComposeFqNames.runtime
        try {
            ComposeFqNames.runtime = FqName("com.example.compose.missing")

            assertEquals(emptyList(), lint(source("val height = JLabel().getFontMetrics(font).height")))
        } finally {
            ComposeFqNames.runtime = previous
        }
    }

    @Test
    fun `says what is wrong, why, and the fix`() {
        val finding = lint(source("val color = JButton().background")).single()

        assertEquals(
            "This component is built only to read something from it, so the value belongs to a component nobody " +
                "shows. Its look-and-feel defaults and font metrics can differ from those of the component the " +
                "value is used for. Leave a default undeclared so the component keeps its own, and measure the " +
                "component that is placed, in layout.",
            finding.message,
        )
    }

    private fun lint(code: String) = ComposeSwingRuleLint.lint("ThrowawayComponent", code)

    companion object {
        private fun source(body: String): String =
            """
            package sample

            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.remember
            import java.awt.Font
            import java.awt.Frame
            import javax.swing.*
            import org.jetbrains.compose.swing.node.MenuNode
            import org.jetbrains.compose.swing.node.SwingNode

            class Gauge : JPanel() {
                var level: Int = 0
            }

            fun keep(component: java.awt.Component) {}

            @Composable
            fun show(
                font: Font,
                text: String,
                parent: JPanel,
                frame: Frame,
                popup: JPopupMenu,
                button: JButton,
                child: JComponent,
                flag: Boolean,
            ) {
                $body
            }
            """.trimIndent()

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
                case("a getter call", "val metrics = JLabel().getFontMetrics(font)", "JLabel()"),
                case("a chained read of a getter result", "val h = JLabel().getFontMetrics(font).height", "JLabel()"),
                case("a property read", "val color = JButton().background", "JButton()"),
                case("an is call", "val opaque = JLabel().isOpaque", "JLabel()"),
                case("a parenthesized constructor", "val color = (JButton()).background", "JButton()"),
                case("a constructor with an argument", "val size = JLabel(text).preferredSize", "JLabel(text)"),
                case("a qualified constructor", "val size = javax.swing.JLabel().preferredSize", "JLabel()"),
                case(
                    "a metric read through a chain that takes no component",
                    "val width = JLabel().getFontMetrics(font).stringWidth(text)",
                    "JLabel()",
                ),
                case(
                    "a remembered read",
                    "val metrics = remember(font) { JLabel().getFontMetrics(font) }",
                    "JLabel()",
                ),
                case("a property of a subclass", "val level = Gauge().level", "Gauge()"),
                case("a local only read", "val probe = JLabel(); val size = probe.preferredSize", "JLabel()"),
                case(
                    "a local written, then read",
                    "val probe = JLabel(); probe.text = text; probe.setFont(font); val size = probe.preferredSize",
                    "JLabel()",
                ),
                case(
                    "a local read in a nested lambda",
                    "val probe = JLabel(); val size = remember { probe.preferredSize }",
                    "JLabel()",
                ),
                case(
                    "a read inside parentheses",
                    "val probe = JLabel(); if ((probe).isOpaque) probe.preferredSize",
                    "JLabel()",
                ),
                case("an is call as a function", "val opaque = JLabel().isOpaque()", "JLabel()"),
                case(
                    "a read through a part that is a component",
                    "val root = JRootPane(); val size = root.contentPane.preferredSize",
                    "JRootPane()",
                ),
                case(
                    "a read through a parenthesized part",
                    "val size = (JFrame().getRootPane()).preferredSize",
                    "JFrame()",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            listOf(
                clean("a component passed as an argument", "keep(JLabel())"),
                clean("a component added to a container", "parent.add(JLabel())"),
                clean("a component built in a node factory", "SwingNode(factory = { JLabel(JLabel().text) })"),
                clean("a component configured through apply", "keep(JLabel().apply { toolTipText = \"a\" })"),
                clean(
                    "a read through an extension",
                    "val probe = JLabel().apply { toolTipText = \"a\" }.preferredSize",
                ),
                clean("a component only written", "JLabel().text = text"),
                clean("a local that is stored", "val probe = JLabel(); keep(probe); val size = probe.preferredSize"),
                clean("a local added to a container", "val probe = JLabel(); parent.add(probe); probe.preferredSize"),
                clean("a local only written", "val probe = JLabel(); probe.text = text"),
                clean(
                    "a local given a component through one of its parts",
                    "val root = JRootPane(); root.contentPane.add(parent); val button = root.defaultButton",
                ),
                clean(
                    "a local given a component by a setter",
                    "val pane = JScrollPane(); pane.setViewportView(parent); val size = pane.preferredSize",
                ),
                clean("a local var", "var probe = JLabel(); val size = probe.preferredSize"),
                clean("a local shown", "val dialog = JDialog(frame); dialog.isVisible = true; dialog.size"),
                clean(
                    "a local shown through setVisible",
                    "val dialog = JDialog(frame); dialog.setVisible(true); dialog.size",
                ),
                clean("a popup shown", "val popup = JPopupMenu(); popup.show(parent, 0, 0); popup.size"),
                clean("a file chooser shown", "val result = JFileChooser().showOpenDialog(parent)"),
                clean("a component that is not one", "val size = java.awt.Dimension().width"),
                clean(
                    "a component built in a factory chosen by a condition",
                    "SwingNode(factory = if (flag) { { JLabel(JLabel().text) } } else { { JLabel() } })",
                ),
                clean("a component built in a menu node factory", "MenuNode(factory = { JMenu(JMenu().text) })"),
                clean("a local only written through a setter", "val label = JLabel(); label.setText(text)"),
                clean(
                    "a local dialog that is packed",
                    "val dialog = JDialog(frame); dialog.pack(); dialog.preferredSize",
                ),
            )

        @JvmStatic
        fun handedIn(): List<Arguments> =
            listOf(
                clean(
                    "a local given a popup by a property",
                    "val panel = JPanel(); panel.componentPopupMenu = popup; val size = panel.preferredSize",
                ),
                clean(
                    "a local given a default button by a property",
                    "val root = JRootPane(); root.defaultButton = button; val size = root.preferredSize",
                ),
                clean(
                    "a local given a view through a part",
                    "val pane = JScrollPane(); pane.viewport.view = child; val size = pane.preferredSize",
                ),
                clean(
                    "a local configured through apply on a part",
                    "val root = JRootPane(); root.contentPane.apply { add(child) }; val size = root.preferredSize",
                ),
                clean("a parenthesized part given a component", "(JFrame().getRootPane()).add(child)"),
                clean(
                    "a part that escapes",
                    "val root = JRootPane(); keep(root.contentPane); val size = root.preferredSize",
                ),
            )
    }
}
