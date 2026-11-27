// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.graphics

import org.jetbrains.compose.swing.assertPixelColor
import org.jetbrains.compose.swing.foundation.Canvas
import org.jetbrains.compose.swing.foundation.graphics.drawscope.ContentDrawScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.test.screenshot.captureToImage
import org.jetbrains.compose.swing.withRecordedRepaints
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Shape
import java.awt.geom.AffineTransform
import javax.swing.Icon
import javax.swing.JComponent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Behavioral tests for [org.jetbrains.compose.swing.foundation.graphics.drawscope.DrawScope.drawIcon]. */
class DrawIconTest {
    @Test
    fun aCanvasHandsItsIconTheCanvasComponentAndThePosition() =
        runComposeSwingTest {
            val icon = RecordingIcon()
            setContent {
                Canvas(modifier = SwingModifier.testTag("canvas").styleableFixedSize()) { drawIcon(icon, 3, 5) }
            }

            val image = onNodeWithTag("canvas").captureToImage()

            onNodeWithTag("canvas").assertProperty(true) { icon.component === this }
            assertEquals(3 to 5, icon.x to icon.y)
            image.assertPixelColor(Color.RED, 3, 5)
        }

    @Test
    fun anIconDrawnWithoutAPositionIsPlacedAtTheOrigin() =
        runComposeSwingTest {
            val icon = RecordingIcon()
            setContent {
                Canvas(modifier = SwingModifier.testTag("canvas").styleableFixedSize()) { drawIcon(icon) }
            }

            onNodeWithTag("canvas").captureToImage()

            assertEquals(0 to 0, icon.x to icon.y)
        }

    @Test
    fun anIconRedrawsWhenItsImageFinishesLoading() =
        runComposeSwingTest {
            val loading = LoadingImage(8, 8, Color.RED)
            val icon =
                object : Icon by RecordingIcon() {
                    override fun paintIcon(
                        c: Component?,
                        g: Graphics,
                        x: Int,
                        y: Int,
                    ) {
                        g.drawImage(loading.image, x, y, c)
                    }
                }
            setContent {
                Canvas(modifier = SwingModifier.testTag("canvas").styleableFixedSize()) { drawIcon(icon) }
            }

            val node = onNodeWithTag("canvas")
            val canvas = node.fetch<JComponent>()
            node.captureToImage().assertPixelColor(Color(0, true), 0, 0)

            withRecordedRepaints { repaints ->
                loading.finishLoading()
                awaitIdle()

                assertTrue(
                    repaints.dirtyRegionsOf(canvas).any { it.contains(0, 0) },
                    "Finishing the image load must repaint the icon's position.",
                )
            }
            node.captureToImage().assertPixelColor(Color.RED, 0, 0)
        }

    @Test
    fun aDrawBehindHandsItsIconTheComponentItDrawsOn() =
        runComposeSwingTest {
            val icon = RecordingIcon()
            setContent {
                DecoratedBox(modifier = SwingModifier.testTag("box").drawBehind { drawIcon(icon) }.styleableFixedSize())
            }

            onNodeWithTag("box").captureToImage()

            onNodeWithTag("box").assertProperty(true) { icon.component === this }
        }

    @Test
    fun aDrawModifierNodeHandsItsIconTheComponentItDrawsOn() =
        runComposeSwingTest {
            val icon = RecordingIcon()
            setContent {
                DecoratedBox(
                    modifier = SwingModifier.testTag("box").then(IconDraw { drawIcon(icon) }).styleableFixedSize(),
                )
            }

            onNodeWithTag("box").captureToImage()

            onNodeWithTag("box").assertProperty(true) { icon.component === this }
        }

    @Test
    fun anIconThatChangesTheGraphicsLeavesLaterDrawingUnaffected() =
        runComposeSwingTest {
            var before: GraphicsState? = null
            var after: GraphicsState? = null
            val icon = StateLeakingIcon()
            setContent {
                Canvas(modifier = SwingModifier.testTag("canvas").styleableFixedSize()) {
                    graphics.color = Color.RED
                    before = GraphicsState.of(graphics)
                    drawIcon(icon)
                    after = GraphicsState.of(graphics)
                }
            }

            onNodeWithTag("canvas").captureToImage()

            assertNotNull(before, "The canvas never drew.")
            assertNotNull(after, "The canvas never drew past the icon.")
            assertNotNull(icon.stateAfterPainting, "The icon was never painted.")
            assertNotEquals(before, icon.stateAfterPainting, "The icon never changed the graphics it was handed.")
            assertEquals(before, after)
        }

    @Test
    fun anIconStillPaintsWithTheStateItIsHanded() =
        runComposeSwingTest {
            val icon = RecordingIcon()
            var seenColor: Color? = null
            setContent {
                Canvas(modifier = SwingModifier.testTag("canvas").styleableFixedSize()) {
                    graphics.color = Color.RED
                    drawIcon(
                        object : Icon by icon {
                            override fun paintIcon(
                                c: Component?,
                                g: Graphics,
                                x: Int,
                                y: Int,
                            ) {
                                seenColor = g.color
                            }
                        },
                    )
                }
            }

            onNodeWithTag("canvas").captureToImage()

            assertEquals(Color.RED, seenColor)
        }

    private fun SwingModifier.styleableFixedSize(): SwingModifier = styleable { preferredSize(Dimension(48, 48)) }
}

private data class GraphicsState(
    val color: Color,
    val transform: AffineTransform,
    val clip: Shape?,
) {
    companion object {
        fun of(g: Graphics2D) = GraphicsState(g.color, g.transform, g.clip)
    }
}

private class StateLeakingIcon : Icon {
    var stateAfterPainting: GraphicsState? = null

    override fun paintIcon(
        c: Component?,
        g: Graphics,
        x: Int,
        y: Int,
    ) {
        g.color = Color.BLUE
        g.translate(7, 9)
        g.clipRect(0, 0, 3, 3)
        stateAfterPainting = GraphicsState.of(g as Graphics2D)
    }

    override fun getIconWidth(): Int = 8

    override fun getIconHeight(): Int = 8
}

private class RecordingIcon : Icon {
    var component: Component? = null
    var x: Int = -1
    var y: Int = -1

    override fun paintIcon(
        c: Component?,
        g: Graphics,
        x: Int,
        y: Int,
    ) {
        component = c
        this.x = x
        this.y = y
        g.color = Color.RED
        g.fillRect(x, y, 3, 3)
    }

    override fun getIconWidth(): Int = 8

    override fun getIconHeight(): Int = 8
}

private class IconDraw(
    private val drawing: ContentDrawScope.() -> Unit,
) : SwingModifier.NodeElement<JComponent, IconDrawNode>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java

    override val additive: Boolean get() = true

    override fun create(): IconDrawNode = IconDrawNode(drawing)

    override fun update(node: IconDrawNode) {
        node.drawing = drawing
    }

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class IconDrawNode(
    var drawing: ContentDrawScope.() -> Unit,
) : DrawModifierNode<JComponent>() {
    override fun ContentDrawScope.draw() = drawing()
}
