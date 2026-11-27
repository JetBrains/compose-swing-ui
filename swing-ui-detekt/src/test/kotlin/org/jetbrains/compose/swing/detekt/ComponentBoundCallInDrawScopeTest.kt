// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.foundation.ComponentBoundCallInDrawScope
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals

class ComponentBoundCallInDrawScopeTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a component-bound call in draw scope code`(
        label: String,
        code: String,
        texts: List<String>,
    ) {
        assertEquals(texts, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a call outside draw scope code or one that has the component`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `names the problem, the reason and the fix`() {
        val finding = lint(scene("Canvas { icon.paintIcon(null, graphics, 0, 0) }")).single()

        assertEquals(
            "Use the draw scope's `drawImage`, `drawIcon` or `drawText` where applicable. Image updates must repaint " +
                "the surface displaying the image. Swing icons, borders and UI delegates can also use that surface's " +
                "appearance. When calling Swing directly from a draw modifier node, pass its `component` or use it " +
                "as the receiver.",
            finding.message,
        )
    }

    private fun lint(code: String) =
        AnalysisComposeSwingRuleAdapter(Config.empty, ComponentBoundCallInDrawScope)
            .lintWithContext(
                environment,
                code,
                """
package org.jetbrains.compose.swing.foundation.graphics.drawscope

import java.awt.Graphics2D
import javax.swing.Icon

interface DrawScope {
    val graphics: Graphics2D
    fun drawIcon(icon: Icon, x: Int = 0, y: Int = 0)
}

interface ContentDrawScope : DrawScope {
    fun drawContent()
}
""",
                """
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.Composable
import java.awt.Component
import org.jetbrains.compose.swing.foundation.graphics.drawscope.ContentDrawScope
import org.jetbrains.compose.swing.foundation.graphics.drawscope.DrawScope

interface SwingModifier {
    open class ComponentNode<T : Component> {
        val component: T get() = throw IllegalStateException()
    }

    companion object : SwingModifier
}

abstract class DrawModifierNode<T : Component> : SwingModifier.ComponentNode<T>() {
    abstract fun ContentDrawScope.draw()
}

@Composable
fun Canvas(onDraw: DrawScope.() -> Unit) {}

fun SwingModifier.drawBehind(onDraw: DrawScope.() -> Unit): SwingModifier = this

fun SwingModifier.drawWithContent(onDraw: ContentDrawScope.() -> Unit): SwingModifier = this

fun deferred(block: () -> Unit) {}
""",
            )

    companion object {
        private val environment = createEnvironment()

        private fun source(declarations: String): String =
            """
package sample

import java.awt.Component
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Image
import java.awt.image.BufferedImage
import java.awt.image.VolatileImage
import javax.swing.Icon
import javax.swing.ImageIcon
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.border.Border
import javax.swing.border.EtchedBorder
import javax.swing.plaf.ComponentUI
import org.jetbrains.compose.swing.foundation.graphics.drawscope.ContentDrawScope
import org.jetbrains.compose.swing.foundation.graphics.drawscope.DrawScope
import org.jetbrains.compose.swing.modifier.Canvas
import org.jetbrains.compose.swing.modifier.DrawModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.deferred
import org.jetbrains.compose.swing.modifier.drawBehind
import org.jetbrains.compose.swing.modifier.drawWithContent

$declarations
"""

        private fun scene(body: String): String =
            source(
                "fun scene(\n" +
                    "    icon: Icon, imageIcon: ImageIcon, image: Image, buffered: BufferedImage, " +
                    "volatile: VolatileImage,\n" +
                    "    label: JLabel, border: Border, etched: EtchedBorder, ui: ComponentUI, font: Font,\n" +
                    "    icons: List<Icon>, g: Graphics2D,\n" +
                    ") {\n$body\n}",
            )

        private fun case(
            label: String,
            code: String,
            vararg texts: String,
        ): Arguments = Arguments.of(label, code, texts.toList())

        private fun clean(
            label: String,
            code: String,
        ): Arguments = Arguments.of(label, code)

        private fun node(body: String): String =
            source(
                "class Node(\n" +
                    "    val icon: Icon, val font: Font, val label: JLabel, val ui: ComponentUI,\n" +
                    "    val other: SwingModifier.ComponentNode<JPanel>,\n" +
                    ") : DrawModifierNode<JPanel>() {\n" +
                    "    override fun ContentDrawScope.draw() {\n$body\n    }\n}",
            )

        private const val PAINT = "paintIcon(null, graphics, 0, 0)"

        @JvmStatic
        fun reported(): List<Arguments> =
            buildList {
                addAll(reportedIconsAndImages())
                addAll(reportedUiAndComponents())
                addAll(reportedOtherComponents())
                addAll(reportedImagesAndDelegates())
                addAll(reportedTextDrawing())
                addAll(reportedComponentsOfOtherNodes())
                addAll(reportedInlineAndAliasedComponents())
            }

        private fun reportedIconsAndImages(): List<Arguments> =
            listOf(
                case("an icon painted in Canvas", scene("Canvas { icon.$PAINT }"), PAINT),
                case("an icon painted in drawBehind", scene("SwingModifier.drawBehind { icon.$PAINT }"), PAINT),
                case(
                    "an icon painted in drawWithContent",
                    scene("SwingModifier.drawWithContent { icon.$PAINT; drawContent() }"),
                    PAINT,
                ),
                case(
                    "an icon painted in the draw of a node",
                    source(
                        "class Node(val icon: Icon) : DrawModifierNode<JPanel>() {\n" +
                            "    override fun ContentDrawScope.draw() { icon.$PAINT }\n}",
                    ),
                    PAINT,
                ),
                case(
                    "an icon painted in a function on a draw scope",
                    source("fun DrawScope.badge(icon: Icon) { icon.$PAINT }"),
                    PAINT,
                ),
                case("an icon painted in an inline lambda", scene("Canvas { icons.forEach { it.$PAINT } }"), PAINT),
                case("an icon painted in with", scene("Canvas { with(g) { icon.$PAINT } }"), PAINT),
                case("an ImageIcon", scene("Canvas { imageIcon.$PAINT }"), PAINT),
                case(
                    "an icon of a class that implements Icon",
                    source(
                        "class Glyph : Icon {\n" +
                            "    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {}\n" +
                            "    override fun getIconWidth(): Int = 1\n" +
                            "    override fun getIconHeight(): Int = 1\n}\n" +
                            "fun scene(glyph: Glyph) { Canvas { glyph.$PAINT } }",
                    ),
                    PAINT,
                ),
                case(
                    "an icon painted with another component",
                    scene("Canvas { icon.paintIcon(label, graphics, 0, 0) }"),
                    "paintIcon(label, graphics, 0, 0)",
                ),
            )

        private fun reportedUiAndComponents(): List<Arguments> =
            listOf(
                case(
                    "repeated calls in a lambda",
                    scene("Canvas { icon.$PAINT; imageIcon.$PAINT }"),
                    PAINT,
                    PAINT,
                ),
                case(
                    "an image drawn without an observer",
                    scene("Canvas { graphics.drawImage(image, 0, 0, null) }"),
                    "drawImage(image, 0, 0, null)",
                ),
                case(
                    "the size of an image read without an observer",
                    scene("SwingModifier.drawBehind { image.getWidth(null) }"),
                    "getWidth(null)",
                ),
                case(
                    "a border painted without a component",
                    scene("Canvas { border.paintBorder(null, graphics, 0, 0, 1, 1) }"),
                    "paintBorder(null, graphics, 0, 0, 1, 1)",
                ),
                case(
                    "the insets of an etched border read without a component",
                    scene("Canvas { etched.getBorderInsets(null) }"),
                    "getBorderInsets(null)",
                ),
                case("a UI delegate painting", scene("Canvas { ui.paint(graphics, label) }"), "paint(graphics, label)"),
                case(
                    "font metrics of a component",
                    scene("Canvas { label.getFontMetrics(font) }"),
                    "getFontMetrics(font)",
                ),
            )

        private fun reportedOtherComponents(): List<Arguments> =
            listOf(
                case(
                    "an icon painted with the component of another node",
                    node("icon.paintIcon(other.component, graphics, 0, 0)"),
                    "paintIcon(other.component, graphics, 0, 0)",
                ),
                case(
                    "font metrics of the component of another node",
                    node("other.component.getFontMetrics(font)"),
                    "getFontMetrics(font)",
                ),
                case(
                    "font metrics read in a nested with on another component",
                    node("with(component) { with(label) { getFontMetrics(font) } }"),
                    "getFontMetrics(font)",
                ),
            )

        private fun reportedImagesAndDelegates(): List<Arguments> =
            listOf(
                case(
                    "the height of an image read without an observer",
                    scene("Canvas { image.getHeight(null) }"),
                    "getHeight(null)",
                ),
                case(
                    "a property of an image read without an observer",
                    scene("Canvas { image.getProperty(\"x\", null) }"),
                    "getProperty(\"x\", null)",
                ),
                case("a UI delegate update", scene("Canvas { ui.update(graphics, label) }"), "update(graphics, label)"),
                case("a UI delegate size", scene("Canvas { ui.getPreferredSize(label) }"), "getPreferredSize(label)"),
                case(
                    "a UI delegate minimum size",
                    scene("Canvas { ui.getMinimumSize(label) }"),
                    "getMinimumSize(label)",
                ),
                case(
                    "a UI delegate maximum size",
                    scene("Canvas { ui.getMaximumSize(label) }"),
                    "getMaximumSize(label)",
                ),
                case(
                    "a UI delegate hit test",
                    scene("Canvas { ui.contains(label, 1, 1) }"),
                    "contains(label, 1, 1)",
                ),
                case(
                    "a UI delegate baseline",
                    scene("Canvas { ui.getBaseline(label, 1, 1) }"),
                    "getBaseline(label, 1, 1)",
                ),
            )

        private fun reportedComponentsOfOtherNodes(): List<Arguments> =
            listOf(
                case(
                    "an icon painted with the component read in with on another node",
                    node("with(other) { icon.paintIcon(component, graphics, 0, 0) }"),
                    "paintIcon(component, graphics, 0, 0)",
                ),
                case(
                    "font metrics of the component of an enclosing node",
                    source(
                        "class Outer : DrawModifierNode<JPanel>() {\n" +
                            "    override fun ContentDrawScope.draw() {}\n" +
                            "    inner class Inner(val font: Font) : DrawModifierNode<JPanel>() {\n" +
                            "        override fun ContentDrawScope.draw() {\n" +
                            "            this@Outer.component.getFontMetrics(font)\n" +
                            "        }\n" +
                            "    }\n}",
                    ),
                    "getFontMetrics(font)",
                ),
            )

        private fun reportedTextDrawing(): List<Arguments> =
            listOf(
                case(
                    "a string drawn for a component",
                    scene("Canvas { javax.swing.plaf.basic.BasicGraphicsUtils.drawString(label, g, \"x\", 0f, 0f) }"),
                    "drawString(label, g, \"x\", 0f, 0f)",
                ),
                case(
                    "a label laid out for a component",
                    scene(
                        "Canvas {\n" +
                            "    SwingUtilities.layoutCompoundLabel(label, g.fontMetrics, \"x\", icon, 0, 0, 0, 0, " +
                            "java.awt.Rectangle(), java.awt.Rectangle(), java.awt.Rectangle(), 0)\n}",
                    ),
                    "layoutCompoundLabel(label, g.fontMetrics, \"x\", icon, 0, 0, 0, 0, " +
                        "java.awt.Rectangle(), java.awt.Rectangle(), java.awt.Rectangle(), 0)",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            buildList {
                addAll(passedDrawingAndNodeComponents())
                addAll(passedOffscreenAndOutsideDrawScope())
                addAll(passedOutsideThePass())
            }

        private fun passedDrawingAndNodeComponents(): List<Arguments> =
            listOf(
                clean("painting the component itself", node("component.paint(graphics)")),
                clean("an icon drawn by the scope", scene("Canvas { drawIcon(icon, 0, 0) }")),
                clean(
                    "a buffered image drawn without an observer",
                    scene("Canvas { graphics.drawImage(buffered, 0, 0, null) }"),
                ),
                clean(
                    "a volatile image drawn without an observer",
                    scene("Canvas { graphics.drawImage(volatile, 0, 0, null) }"),
                ),
                clean(
                    "the component of the node",
                    source(
                        "class Node(val icon: Icon, val font: Font) : DrawModifierNode<JPanel>() {\n" +
                            "    override fun ContentDrawScope.draw() {\n" +
                            "        icon.paintIcon(component, graphics, 0, 0)\n" +
                            "        component.getFontMetrics(font)\n" +
                            "        component.border?.getBorderInsets(component)\n" +
                            "    }\n}",
                    ),
                ),
                clean(
                    "the component of the node through this",
                    node("icon.paintIcon(this@Node.component, graphics, 0, 0)"),
                ),
                clean(
                    "the component of the node held by a local val",
                    node("val host = component\n        icon.paintIcon(host, graphics, 0, 0)"),
                ),
                clean("a call in with on the node component", node("with(component) { getFontMetrics(font) }")),
                clean("a call in run on the node component", node("component.run { getFontMetrics(font) }")),
                clean("a call in apply on the node component", node("component.apply { getFontMetrics(font) }")),
                clean(
                    "the node component measured by a UI delegate",
                    node("ui.getPreferredSize(component)"),
                ),
            )

        private fun passedOffscreenAndOutsideDrawScope(): List<Arguments> =
            listOf(
                clean(
                    "the size of offscreen images read without an observer",
                    scene("Canvas { buffered.getWidth(null); volatile.getHeight(null) }"),
                ),
                clean("font metrics of the graphics", scene("Canvas { graphics.getFontMetrics(font) }")),
                clean("a string drawn by the graphics", scene("Canvas { graphics.drawString(\"x\", 0, 0) }")),
                clean(
                    "an icon painted in a function with a graphics",
                    source("fun paint(icon: Icon, g: Graphics2D) { icon.paintIcon(null, g, 0, 0) }"),
                ),
                clean(
                    "an icon painted by a component",
                    source(
                        "class Panel(val icon: Icon) : JPanel() {\n" +
                            "    override fun paintComponent(g: Graphics) { icon.paintIcon(this, g, 0, 0) }\n}",
                    ),
                ),
                clean("a scope-less with", scene("with(g) { icon.paintIcon(label, this, 0, 0) }")),
                clean("a lambda that runs later", scene("Canvas { deferred { icon.$PAINT } }")),
                clean(
                    "a class declared in the lambda",
                    scene(
                        "Canvas {\n" +
                            "    object : Runnable { override fun run() { icon.$PAINT } }\n" +
                            "}",
                    ),
                ),
                clean(
                    "a member of the same name",
                    source(
                        "class Own { fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {} }\n" +
                            "fun scene(own: Own) { Canvas { own.$PAINT } }",
                    ),
                ),
            )

        private fun passedOutsideThePass(): List<Arguments> =
            listOf(
                clean(
                    "a call in a function declared in the lambda",
                    scene("Canvas { fun later() { icon.$PAINT }; later() }"),
                ),
                clean(
                    "a call in a lambda of a noinline parameter",
                    source(
                        "inline fun keep(noinline block: () -> Unit) {}\n" +
                            "fun scene(icon: Icon) { Canvas { keep { icon.$PAINT } } }",
                    ),
                ),
                clean(
                    "a call in a lambda of a crossinline parameter",
                    source(
                        "inline fun keep(crossinline block: () -> Unit) {}\n" +
                            "fun scene(icon: Icon) { Canvas { keep { icon.$PAINT } } }",
                    ),
                ),
                clean(
                    "a call in a lambda of a function that is not inline",
                    source(
                        "fun keep(block: () -> Unit) {}\n" +
                            "fun scene(icon: Icon) { Canvas { keep { icon.$PAINT } } }",
                    ),
                ),
            )

        private fun reportedInlineAndAliasedComponents(): List<Arguments> =
            listOf(
                case(
                    "a call in a lambda of an inline function",
                    source(
                        "inline fun now(block: () -> Unit) { block() }\n" +
                            "fun scene(icon: Icon) { Canvas { now { icon.$PAINT } } }",
                    ),
                    PAINT,
                ),
                case(
                    "an icon painted with a local var that holds the node component",
                    node("var host = component\n        icon.paintIcon(host, graphics, 0, 0)"),
                    "paintIcon(host, graphics, 0, 0)",
                ),
                case(
                    "an icon painted with a local val that holds another component",
                    node("val host = label\n        icon.paintIcon(host, graphics, 0, 0)"),
                    "paintIcon(host, graphics, 0, 0)",
                ),
                case(
                    "an icon painted with a local val that holds a value that is not a component",
                    node("val host = 1\n        icon.paintIcon(null, graphics, host, 0)"),
                    "paintIcon(null, graphics, host, 0)",
                ),
                case(
                    "font metrics read in apply on another component",
                    node("label.apply { getFontMetrics(font) }"),
                    "getFontMetrics(font)",
                ),
                case(
                    "font metrics of a component read through a call that is not a scope function",
                    node("label.let { it.getFontMetrics(font) }"),
                    "getFontMetrics(font)",
                ),
            )
    }
}
