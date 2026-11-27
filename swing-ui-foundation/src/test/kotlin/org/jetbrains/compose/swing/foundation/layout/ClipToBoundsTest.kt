// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import org.jetbrains.compose.swing.assertPixelColor
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.core.SwingRecomposer
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.foundation.fixtures.layout.ClipToBoundsFixture
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.test.screenshot.captureToImage
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.TestFactory
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Container
import java.awt.Dimension
import java.awt.Graphics
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Behavioral tests for `clipToBounds()`: it narrows a child's own paint to the box the
 * modifiers after it on the chain report for it, even where a modifier further along - a size transition
 * mid-flight, standing in here for [ReportedSizeElement] - places something larger inside that box.
 */
class ClipToBoundsTest {
    @Test
    fun clipToBoundsReportsItselfUnderItsOwnName() {
        val declared = with(BoxScopeInstance) { SwingModifier.clipToBounds() }

        assertEquals("clipToBounds", lastElementOf(declared).name, "clipToBounds must report itself under its own name")
        assertEquals(emptyMap(), lastElementOf(declared).declaredValues, "and must report no declared value")
    }

    @Test
    fun theClippedChildsRealContentDoesNotBleedBeyondTheBoxItsChainReports() =
        runComposeSwingTest {
            setContent {
                Row(modifier = SwingModifier.testTag("row").styleable { preferredSize(Dimension(200, 200)) }) {
                    Box(
                        modifier =
                            SwingModifier
                                .testTag("clipped")
                                .clipToBounds()
                                .reportedSize(20, 20)
                                .background(brush = { _, _ -> Color.RED })
                                .styleable { preferredSize(Dimension(80, 80)) },
                    )
                    Box(
                        modifier =
                            SwingModifier
                                .testTag("sibling")
                                .background(brush = { _, _ -> Color.BLUE })
                                .styleable { preferredSize(Dimension(30, 30)) },
                    )
                }
            }

            val painted = onNodeWithTag("clipped").captureToImage()
            val clip = Rectangle(0, 0, 20, 20)
            check(clip.x + clip.width + 5 < painted.width) {
                "the sampled overflow pixel must still sit inside the clipped child's own real bounds"
            }

            painted.assertPixelColor(
                Color.RED,
                clip.x + clip.width / 2,
                clip.y + clip.height / 2,
                "inside the box the chain reports, the real content still paints as normal",
            )
            assertEquals(
                0,
                painted.getRGB(clip.x + clip.width + 5, clip.y + clip.height / 2) ushr 24,
                "beyond the box the chain reports, the clip must stop this child's own paint from reaching it - " +
                    "and so from ever reaching a sibling placed against that same reported box",
            )
        }

    @Test
    fun aClippedBoxBecomesThePaintingOriginSoADescendantsOwnRepaintStaysClipped() =
        runComposeSwingTest {
            val repaints = mutableListOf<Rectangle>()

            fun repaintingChild() =
                object : JComponent() {
                    override fun isShowing(): Boolean = true
                }.apply { isOpaque = true }
            setContent {
                SwingNode(
                    factory = {
                        object : JPanel(BorderLayout()) {
                            override fun isPaintingOrigin(): Boolean = true

                            override fun paintImmediately(
                                x: Int,
                                y: Int,
                                w: Int,
                                h: Int,
                            ) {
                                repaints += Rectangle(x, y, w, h)
                            }
                        }
                    },
                ) {
                    Row(modifier = SwingModifier.styleable { preferredSize(Dimension(200, 200)) }) {
                        Box(
                            modifier =
                                SwingModifier
                                    .clipToBounds()
                                    .reportedSize(20, 20)
                                    .styleable { preferredSize(Dimension(80, 80)) },
                        ) {
                            SwingNode(
                                factory = { repaintingChild() },
                                modifier =
                                    SwingModifier
                                        .testTag("clipped")
                                        .styleable { preferredSize(Dimension(80, 80)) },
                            )
                        }
                        Box(modifier = SwingModifier.styleable { preferredSize(Dimension(30, 30)) }) {
                            SwingNode(
                                factory = { repaintingChild() },
                                modifier =
                                    SwingModifier
                                        .testTag("plain")
                                        .styleable { preferredSize(Dimension(30, 30)) },
                            )
                        }
                    }
                }
            }
            val clipped = onNodeWithTag("clipped").fetch<JComponent>()
            val plain = onNodeWithTag("plain").fetch<JComponent>()
            clipped.paintImmediately(0, 0, clipped.width, clipped.height)
            assertEquals(emptyList(), repaints, "the clipped box intercepts its descendant's repaint")
            plain.paintImmediately(0, 0, plain.width, plain.height)
            assertEquals(
                listOf(Rectangle(20, 0, 30, 30)),
                repaints,
                "the plain box passes the repaint to the stock origin",
            )
        }

    @Test
    fun aClippedChildKeepsItsContentsBaseline() =
        runComposeSwingTest {
            setContent {
                Row(
                    modifier =
                        SwingModifier.containerTag().styleable(containerStyle(CHILD_WIDTH * 2, CHILD_HEIGHT * 2)),
                ) {
                    DecoratedBaselineChild(10, SwingModifier.alignByBaseline().clipToBounds())
                    DecoratedBaselineChild(30, SwingModifier.alignByBaseline())
                }
            }

            assertEquals(
                listOf(20, 0),
                childBounds().map { it.y },
                "a clipped child reports its content's baseline",
            )
        }

    @Test
    fun nestedClipsIntersect() =
        runComposeSwingTest {
            setContent {
                Row(modifier = SwingModifier.testTag("row").styleable { preferredSize(Dimension(200, 200)) }) {
                    Box(
                        modifier =
                            SwingModifier
                                .testTag("clipped")
                                .clipToBounds()
                                .reportedSize(20, 80)
                                .styleable { preferredSize(Dimension(80, 80)) },
                    ) {
                        Box(
                            modifier =
                                SwingModifier
                                    .clipToBounds()
                                    .reportedSize(80, 20)
                                    .background(brush = { _, _ -> Color.RED })
                                    .styleable { preferredSize(Dimension(80, 80)) },
                        )
                    }
                }
            }

            val painted = onNodeWithTag("clipped").captureToImage()

            painted.assertPixelColor(Color.RED, 10, 10, "inside both clips")
            painted.assertPixelColor(Color(0, true), 25, 10, "inside the inner clip only")
            painted.assertPixelColor(Color(0, true), 10, 25, "inside the outer clip only")
        }

    /** A child repainting on its own is painted from its clipped container, inside the clip. */
    @Test
    fun aChildRepaintingOnItsOwnStaysInsideItsContainersClip() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            setWindowContent {
                Row {
                    Box(
                        modifier =
                            SwingModifier
                                .testTag(CONTAINER_TAG)
                                .clipToBounds()
                                .reportedSize(20, 20)
                                .styleable { preferredSize(Dimension(80, 80)) },
                    ) {
                        SwingNode(
                            factory = { ClipRecordingChild() },
                            modifier = SwingModifier.styleable { preferredSize(Dimension(80, 80)) },
                        )
                    }
                }
            }
            val child =
                onWindowWithTitle(WINDOW_TITLE)
                    .onNode(SwingMatcher.isOfType<ClipRecordingChild>())
                    .fetch<ClipRecordingChild>()
            child.clips.clear()

            child.paintImmediately(0, 0, child.width, child.height)

            val clip = checkNotNull(child.clips.lastOrNull()) { "the child must have painted" }
            assertTrue(
                Rectangle(0, 0, 20, 20).contains(clip),
                "the child's own repaint must stay inside its container's clip, but painted within $clip",
            )
        }

    /** Composing a stock widget with the clip succeeds; laying it out refuses the target. */
    @Test
    fun aStockWidgetTargetIsRefusedAtTheFirstPlacement() =
        runComposeSwingTest {
            val host = JPanel()
            val recomposer = SwingRecomposer.create(host)
            val composition =
                host.setContent(parent = recomposer.compositionContext) {
                    Row { Panel(modifier = SwingModifier.clipToBounds()) {} }
                }
            try {
                val row = host.components.single() as Container

                val failure = assertFailsWith<IllegalArgumentException> { row.doLayout() }

                assertTrue(
                    failure.message.orEmpty().contains("JPanel") && failure.message.orEmpty().contains("Decoratable"),
                    "the error names the component it was handed and the type it needs: ${failure.message}",
                )
            } finally {
                composition.dispose()
                recomposer.dispose()
            }
        }

    @Test
    fun aContainerStandingAGlassPaneOverAScaledChildIsAPaintingOriginForItsOtherChildren() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            setWindowContent {
                SwingNode(factory = { PaintCountingPanel() }) {
                    Box {
                        Box(
                            modifier =
                                SwingModifier
                                    .placementLayer { scaleX = 2f }
                                    .styleable { preferredSize(20, 20) },
                        )
                        SwingNode(
                            factory = { ClipRecordingChild().apply { isOpaque = true } },
                            modifier = SwingModifier.styleable { preferredSize(30, 30) },
                        )
                    }
                }
            }
            val host =
                onWindowWithTitle(WINDOW_TITLE)
                    .onNode(SwingMatcher.isOfType<PaintCountingPanel>())
                    .fetch<PaintCountingPanel>()
            val child =
                onWindowWithTitle(WINDOW_TITLE)
                    .onNode(SwingMatcher.isOfType<ClipRecordingChild>())
                    .fetch<ClipRecordingChild>()

            assertTrue(
                host.isPaintedForTheRepaintOf(child),
                "a repaint of the other child starts at the container, so the glass pane stays painted over it",
            )
        }

    @TestFactory
    fun counts() = ClipToBoundsFixture.countTests()
}

/**
 * Reports a fixed ([width], [height]) apparent extent to whatever measures this modifier, while still
 * measuring and placing its wrapped content at that content's own real size - standing in for a size
 * transition mid-flight without needing the animation layer this module lands ahead of.
 */
private data class ReportedSizeElement(
    val width: Int,
    val height: Int,
) : LayoutModifierNodeElement<ReportedSizeNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("width" to width, "height" to height)

    override fun create(): ReportedSizeNode = ReportedSizeNode(width, height)

    override fun update(node: ReportedSizeNode) {
        node.width = width
        node.height = height
    }
}

private class ReportedSizeNode(
    var width: Int,
    var height: Int,
) : LayoutModifierNode() {
    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(width, height) { placeable.place(0, 0) }
    }
}

private fun SwingModifier.reportedSize(
    width: Int,
    height: Int,
): SwingModifier = this then ReportedSizeElement(width, height)

/** Records the clip each of its paints ran under. */
internal class ClipRecordingChild : JComponent() {
    val clips = ArrayList<Rectangle>()

    override fun paintComponent(g: Graphics) {
        clips += g.clipBounds
    }
}

/**
 * An opaque Swing panel counting its paints. Swing paints a repaint an opaque descendant asks for from that descendant
 * alone, unless a container between them is a painting origin: then from the nearest opaque ancestor of that origin.
 */
internal class PaintCountingPanel : JPanel(BorderLayout()) {
    private var paints = 0

    override fun paint(g: Graphics) {
        paints++
        super.paint(g)
    }

    /** Whether a repaint the opaque [descendant] asks for alone paints this panel. */
    fun isPaintedForTheRepaintOf(descendant: JComponent): Boolean {
        check(descendant.isOpaque) { "a repaint of a descendant that is not opaque paints its opaque ancestor anyway" }
        paints = 0
        descendant.paintImmediately(0, 0, descendant.width, descendant.height)
        return paints > 0
    }
}
