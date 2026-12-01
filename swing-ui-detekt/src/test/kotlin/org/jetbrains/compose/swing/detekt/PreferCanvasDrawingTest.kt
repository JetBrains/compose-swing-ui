// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.foundation.PreferCanvasDrawing
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PreferCanvasDrawingTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a factory that builds a component that draws itself`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, positionsIn("$HEADER\n$code"), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a factory that builds a component that does not draw itself`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), positionsIn("$HEADER\n$code"), label)
    }

    @Test
    fun `reports a component declared in another file of the module`() {
        val declaring =
            """
            package sample

            import java.awt.Graphics
            import javax.swing.JComponent

            class Dot : JComponent() {
                override fun paintComponent(graphics: Graphics) {
                    graphics.fillOval(0, 0, width, height)
                }
            }
            """.trimIndent()
        val source =
            """
            package sample

            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.node.SwingNode

            @Composable fun Show() { SwingNode(factory = { Dot() }) {} }
            """.trimIndent()

        assertEquals(listOf("Dot()"), lint(source, declaring).textsIn(source))
    }

    @Test
    fun `does not report a Decoratable component that draws itself`() {
        val code =
            "$HEADER\n${DECORATABLE_IMPORTS}\n" +
                "class Panel : JPanel(), Decoratable {\n" +
                " override var decoration: Decoration = Decoration.None\n" +
                " override fun paintComponent(g: Graphics) { g.fillRect(0, 0, 1, 1) }\n}\n" +
                "@Composable fun Show() { SwingNode(factory = { Panel() }) {} }"

        assertEquals(emptyList(), lint(code).map { it.message })
    }

    @Test
    fun `reports a plain JComponent override next to Decoratable in the module`() {
        val code =
            "$HEADER\n${DECORATABLE_IMPORTS}\n$DOT\n" +
                "class Panel : JPanel(), Decoratable { override var decoration: Decoration = Decoration.None }\n" +
                "@Composable fun Show() { SwingNode(factory = { Dot() }) {} }"

        assertEquals(1, lint(code).size)
    }

    @Test
    fun `says what to do instead`() {
        val finding = lint("$HEADER\n${DOT}\n@Composable fun Show() { SwingNode(factory = { Dot() }) {} }").single()

        assertEquals(
            "This `factory` builds `Dot` for custom drawing in `paintComponent`. Swing gives the override the " +
                "component's full bounds, while `Canvas` draws inside the border in modifier order. Use " +
                "`Canvas` for standalone drawing. To draw around content, use `drawBehind` or " +
                "`drawWithContent` on a `Decoratable` component.",
            finding.message,
        )
    }

    private fun positionsIn(code: String) =
        lint(code).map { positionOf(code, it.entity.location.text.start, it.entity.location.text.end) }

    private fun lint(
        code: String,
        vararg more: String,
    ) = assertIs<AnalysisComposeSwingRuleAdapter>(PreferCanvasDrawing.toDetektRule(Config.empty))
        .lintWithContext(
            environment,
            code,
            """
package other

import androidx.compose.runtime.Composable
import javax.swing.JComponent

@Composable
fun SwingNode(factory: () -> JComponent) {}
""",
            *more,
        )

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.plaf.basic.BasicPanelUI
import org.jetbrains.compose.swing.node.MenuNode
import org.jetbrains.compose.swing.node.SwingNode
"""

        private const val DOT = """
class Dot : JComponent() {
    override fun paintComponent(graphics: Graphics) {
        graphics.color = Color.BLUE
        graphics.fillOval(0, 0, width, height)
    }
}
"""

        private const val OBJECT_LITERAL =
            "object : JComponent() { override fun paintComponent(g: Graphics) { g.drawLine(0, 0, 1, 1) } }"

        private const val SUPER_PAINTING_OBJECT =
            "object : Widget() { override fun paintComponent(g: Graphics) { super.paintComponent(g) } }"

        private const val DECORATABLE_IMPORTS = """
import org.jetbrains.compose.swing.foundation.graphics.Decoratable
import org.jetbrains.compose.swing.foundation.graphics.Decoration
"""

        private fun component(
            supertype: String,
            body: String,
            members: String = "",
        ) = """
open class Widget : $supertype() {
    override fun paintComponent(g: Graphics) {
$body
    }
$members
}
"""

        private fun show(factory: String) = "@Composable fun Show() { SwingNode(factory = { $factory }) {} }"

        @JvmStatic
        fun reported(): List<Arguments> =
            buildList {
                addAll(reportedClasses())
                addAll(reportedInheritedPainting())
                addAll(reportedForms())
            }

        private fun reportedInheritedPainting(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a subclass that calls super and inherits the drawing of its base",
                    component("JComponent", "g.fillRect(0, 0, 1, 1)") +
                        "class Sub : Widget() {\n" +
                        " override fun paintComponent(g: Graphics) { super.paintComponent(g) }\n}\n" +
                        show("Sub()"),
                    listOf("Sub()"),
                ),
                Arguments.of(
                    "an object literal that calls super and inherits the drawing of its base",
                    component("JComponent", "g.fillRect(0, 0, 1, 1)") +
                        show(SUPER_PAINTING_OBJECT),
                    listOf(SUPER_PAINTING_OBJECT),
                ),
            )

        private fun reportedClasses(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a named class that fills a shape",
                    "$DOT\n${show("Dot()")}",
                    listOf("Dot()"),
                ),
                Arguments.of(
                    "a class that extends a JPanel and draws through a created Graphics2D",
                    component("JPanel", "val g2 = g.create() as Graphics2D\n g2.fill(Rectangle())") +
                        show("Widget()"),
                    listOf("Widget()"),
                ),
                Arguments.of(
                    "a class that only sets the color before calling super",
                    component("JComponent", "g.color = Color.RED\n super.paintComponent(g)") + show("Widget()"),
                    listOf("Widget()"),
                ),
                Arguments.of(
                    "a class that draws with a call whose name starts with draw",
                    component("JComponent", "g.drawLine(0, 0, 1, 1)") + show("Widget()"),
                    listOf("Widget()"),
                ),
                Arguments.of(
                    "a class that changes the drawing state with a setter call",
                    component("JComponent", "g.setColor(Color.RED)") + show("Widget()"),
                    listOf("Widget()"),
                ),
                Arguments.of(
                    "a class that inherits the drawing without overriding",
                    component("JComponent", "g.fillRect(0, 0, 1, 1)") + "class Sub : Widget()\n" + show("Sub()"),
                    listOf("Sub()"),
                ),
                Arguments.of(
                    "an override that calls super of a drawing class",
                    component("JComponent", "g.fillRect(0, 0, 1, 1)") +
                        "class Sub : Widget() {\n override fun paintComponent(g: Graphics) {\n" +
                        " super.paintComponent(g)\n }\n}\n" +
                        show("Sub()"),
                    listOf("Sub()"),
                ),
                Arguments.of(
                    "a drawing class with a same-name overload of updateUI",
                    component("JComponent", "g.fillRect(0, 0, 1, 1)", "fun updateUI(reason: String) {}") +
                        show("Widget()"),
                    listOf("Widget()"),
                ),
                Arguments.of(
                    "a class that only clears the area",
                    component("JComponent", "g.clearRect(0, 0, 1, 1)") + show("Widget()"),
                    listOf("Widget()"),
                ),
                Arguments.of(
                    "a class that copies an area",
                    component("JComponent", "g.copyArea(0, 0, 1, 1, 1, 1)") + show("Widget()"),
                    listOf("Widget()"),
                ),
            )

        private fun reportedForms(): List<Arguments> =
            listOf(
                Arguments.of(
                    "an object literal",
                    show(OBJECT_LITERAL),
                    listOf(OBJECT_LITERAL),
                ),
                Arguments.of(
                    "a constructor call followed by apply",
                    DOT + show("Dot().apply { isOpaque = false }"),
                    listOf("Dot()"),
                ),
                Arguments.of(
                    "a constructor call followed by also",
                    DOT + show("Dot().also { it.isOpaque = false }"),
                    listOf("Dot()"),
                ),
                Arguments.of(
                    "drawing in a lambda that an inline function runs in place",
                    component("JComponent", "listOf(1).forEach { g.fillRect(0, 0, it, 1) }") + show("Widget()"),
                    listOf("Widget()"),
                ),
                Arguments.of(
                    "a MenuNode factory",
                    component("JMenuItem", "g.fillRect(0, 0, 1, 1)") +
                        "@Composable fun Menu() { MenuNode(factory = { Widget() }) }",
                    listOf("Widget()"),
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            buildList {
                addAll(passedClasses())
                addAll(passedForms())
                addAll(passedUnrelatedDrawing())
            }

        private fun passedClasses(): List<Arguments> =
            listOf(
                Arguments.of(
                    "an override that only calls super",
                    component("JComponent", "super.paintComponent(g)") + show("Widget()"),
                ),
                Arguments.of(
                    "an override that records the clip",
                    component("JComponent", "val clip: Rectangle? = g.clipBounds\n println(clip)") + show("Widget()"),
                ),
                Arguments.of(
                    "an override that throws",
                    component("JComponent", "error(\"no painting\")") + show("Widget()"),
                ),
                Arguments.of(
                    "an override that reads the color",
                    component("JComponent", "println(g.color)") + show("Widget()"),
                ),
                Arguments.of(
                    "a class that installs its own UI delegate",
                    component("JComponent", "g.fillRect(0, 0, 1, 1)", "override fun updateUI() {}") + show("Widget()"),
                ),
                Arguments.of(
                    "a class that names its own UI class",
                    component("JComponent", "g.fillRect(0, 0, 1, 1)", "override fun getUIClassID() = \"WidgetUI\"") +
                        show("Widget()"),
                ),
                Arguments.of(
                    "a subclass that overrides with an empty body and hides the drawing of its parent",
                    component("JComponent", "g.fillRect(0, 0, 1, 1)") +
                        "class Sub : Widget() {\n override fun paintComponent(g: Graphics) {}\n}\n" +
                        show("Sub()"),
                ),
                Arguments.of(
                    "a draw call without an explicit receiver",
                    component("JComponent", "with(g) { fillRect(0, 0, 1, 1) }") + show("Widget()"),
                ),
                Arguments.of(
                    "a class that overrides only paintChildren",
                    "class Widget : JPanel() {\n" +
                        " override fun paintChildren(g: Graphics) { g.fillRect(0, 0, 1, 1) }\n}\n" +
                        show("Widget()"),
                ),
                Arguments.of(
                    "a class that overrides only paintBorder",
                    "class Widget : JPanel() {\n" +
                        " override fun paintBorder(g: Graphics) { g.fillRect(0, 0, 1, 1) }\n}\n" +
                        show("Widget()"),
                ),
                Arguments.of(
                    "a component without a paint override",
                    "class Widget : JPanel()\n" + show("Widget()"),
                ),
            )

        private fun passedForms(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a private paintComponent overload on Graphics2D that Swing never calls",
                    "class Widget : JComponent() {\n" +
                        " private fun paintComponent(g: Graphics2D) { g.fillRect(0, 0, 1, 1) }\n}\n" +
                        show("Widget()"),
                ),
                Arguments.of(
                    "drawing in a lambda that is never invoked",
                    component("JComponent", "val unused = { g.fillRect(0, 0, 1, 1) }") + show("Widget()"),
                ),
                Arguments.of(
                    "drawing in a lambda handed to a function that runs it later",
                    component("JComponent", "javax.swing.SwingUtilities.invokeLater { g.fillRect(0, 0, 1, 1) }") +
                        show("Widget()"),
                ),
                Arguments.of(
                    "a class from the JDK",
                    show("JLabel()"),
                ),
                Arguments.of(
                    "a factory that returns an existing instance",
                    "$DOT@Composable fun Show(dot: Dot) { SwingNode(factory = { dot }) {} }",
                ),
                Arguments.of(
                    "a drawing component that is never given to a node",
                    DOT + "fun make() = Dot()",
                ),
                Arguments.of(
                    "a node of another package",
                    "$DOT@Composable fun Show() { other.SwingNode { Dot() } }",
                ),
            )

        private fun passedUnrelatedDrawing(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a subclass that overrides paintComponent and calls another member of super",
                    component("JComponent", "g.fillRect(0, 0, 1, 1)") +
                        "class Sub : Widget() {\n override fun paintComponent(g: Graphics) { super.toString() }\n}\n" +
                        show("Sub()"),
                ),
                Arguments.of(
                    "an object literal that paints nothing over a base that paints nothing",
                    component("JComponent", "super.paintComponent(g)") +
                        show(SUPER_PAINTING_OBJECT),
                ),
                Arguments.of(
                    "a factory that throws",
                    "@Composable fun Show() { SwingNode<JLabel>(factory = { error(\"unused\") }) {} }",
                ),
                Arguments.of(
                    "a factory that builds through a function",
                    DOT + "fun make() = Dot()\n" + show("make()"),
                ),
                Arguments.of(
                    "a factory that builds through a scope function that does not return the receiver",
                    DOT + show("Dot().let { it }"),
                ),
                Arguments.of(
                    "a draw call on a value that is not a Graphics",
                    component("JComponent", "Rectangle().translate(1, 1)") + show("Widget()"),
                ),
                Arguments.of(
                    "a property set on a value that is not a Graphics",
                    "class Pen { var color = 0 }\n" +
                        component("JComponent", "val pen = Pen()\n pen.color = 1") + show("Widget()"),
                ),
                Arguments.of(
                    "a local assigned in the override",
                    component("JComponent", "var count = 0\n count = 1") + show("Widget()"),
                ),
                Arguments.of(
                    "a property of a Graphics that is not drawing state",
                    component("JComponent", "g.hashCode()\n val box = g.clipBounds\n box.x = 1") + show("Widget()"),
                ),
                Arguments.of(
                    "a component that is not a JComponent",
                    "class Surface : java.awt.Canvas() {\n" +
                        " override fun paint(g: Graphics) { g.fillRect(0, 0, 1, 1) }\n}\n" + show("Surface()"),
                ),
            )
    }
}
