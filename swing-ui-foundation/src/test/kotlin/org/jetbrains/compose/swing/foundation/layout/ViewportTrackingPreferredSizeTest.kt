// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.foundation.graphics.shadow
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.awt.Container
import java.awt.Dimension
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JScrollPane
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The preferred size a view that declares `tracksViewportWidth()` answers a layout manager. */
class ViewportTrackingPreferredSizeTest {
    @Test
    fun `an unsized pane's first preferred size is the natural one`() =
        runComposeSwingTest {
            var tracks by mutableStateOf(true)
            setContent {
                TrackingPane(
                    Caller.PlainTooltip,
                    JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED,
                    if (tracks) SwingModifier.tracksViewportWidth() else SwingModifier,
                )
            }
            val pane = onNodeWithTag("pane").fetch<JScrollPane>()
            val view = pane.viewport.view as Container
            // Unsized: the pane has no extent, and the view holds none of the width an earlier layout gave it.
            pane.setSize(0, 0)
            view.setSize(0, 0)

            val first = view.layout.preferredLayoutSize(view)
            tracks = false
            awaitIdle()
            pane.setSize(0, 0)
            view.setSize(0, 0)

            assertEquals(view.layout.preferredLayoutSize(view), first)
        }

    @Test
    fun `a preferred size query sizes the stock leaf only at the tracked width`() =
        runComposeSwingTest {
            val widths = mutableListOf<Int>()
            setContent {
                QueryPane {
                    Column(SwingModifier.tracksViewportWidth()) {
                        SwingNode(
                            factory = {
                                object : JComponent() {
                                    override fun getPreferredSize(): Dimension = Dimension(600, 40)

                                    override fun setBounds(
                                        x: Int,
                                        y: Int,
                                        width: Int,
                                        height: Int,
                                    ) {
                                        widths += width
                                        super.setBounds(x, y, width, height)
                                    }
                                }
                            },
                            modifier = SwingModifier.fillMaxWidth(),
                        )
                    }
                }
            }
            val host = onNodeWithTag("queryHost").fetch<ConstrainedPanel>()
            val pane = onNodeWithTag("queryPane").fetch<JScrollPane>()
            host.invalidate()
            widths.clear()

            host.maxIntrinsicHeight(120)

            val trackedWidth = pane.viewportBorderBounds.width
            assertTrue(trackedWidth in 1 until 600)
            assertTrue(widths.isNotEmpty())
            assertEquals(setOf(trackedWidth), widths.toSet())
        }

    @Test
    fun `a width leaving no viewport extent is not answered with the height cached at an earlier width`() =
        runComposeSwingTest {
            setContent {
                QueryPane {
                    Layout(widthSensitivePolicy(), SwingModifier.tracksViewportWidth())
                }
            }
            val host = onNodeWithTag("queryHost").fetch<ConstrainedPanel>()
            val pane = onNodeWithTag("queryPane").fetch<JScrollPane>()
            pane.border = BorderFactory.createEmptyBorder()
            pane.viewportBorder = BorderFactory.createEmptyBorder(0, 10, 0, 10)
            val outer = host.parent as Container
            outer.setSize(200, 3000)
            outer.validate()
            val view = pane.viewport.view
            val heldWidth = view.width
            assertTrue(view.isValid && heldWidth > 0)
            host.invalidate()
            assertEquals(80, host.maxIntrinsicHeight(100), "at a positive viewport extent the policy is asked it")
            // The view is laid out valid at its held width, keeping the preferred height cached for the width asked.
            view.validate()
            assertTrue(view.isValid)
            assertEquals(heldWidth, view.width)
            host.invalidate()

            val asked = host.maxIntrinsicHeight(20)

            assertEquals(0, pane.viewportBorderBounds.width - 20)
            assertEquals(heldWidth, asked)
        }

    @Test
    fun `an unsized tracking pane passes no assigned width to its policy`() =
        runComposeSwingTest {
            val widths = mutableListOf<Int?>()
            setContent {
                PaneOf {
                    Layout(widthSensitivePolicy(widths), SwingModifier.tracksViewportWidth())
                }
            }
            val pane = onNodeWithTag("pane").fetch<JScrollPane>()
            val view = pane.viewport.view as Container
            pane.border = BorderFactory.createEmptyBorder()
            pane.viewportBorder = null
            pane.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            pane.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_NEVER
            pane.setSize(0, 0)
            view.setSize(0, 0)
            view.invalidate()
            widths.clear()

            view.layout.preferredLayoutSize(view)

            assertTrue(widths.isNotEmpty())
            assertNull(widths.first())
        }

    @Test
    fun `a custom preferred size reads the policy's minimum offer at the tracked width`() =
        runComposeSwingTest {
            val policy =
                object : MeasurePolicy by widthSensitivePolicy() {
                    override fun offeredMinWidthAtAssignedWidth(width: Int): Int = width / 2

                    override fun IntrinsicMeasureScope.preferredSize(
                        measurables: List<IntrinsicMeasurable>,
                        assignedWidth: Int?,
                    ): Dimension = Dimension(POLICY_WIDTH, offeredMinWidth)
                }
            setContent {
                QueryPane { Layout(policy, SwingModifier.tracksViewportWidth()) }
            }
            val host = onNodeWithTag("queryHost").fetch<ConstrainedPanel>()
            val pane = onNodeWithTag("queryPane").fetch<JScrollPane>()
            pane.border = BorderFactory.createEmptyBorder()
            pane.viewportBorder = BorderFactory.createEmptyBorder(0, 10, 0, 10)
            host.invalidate()

            assertEquals(50, host.maxIntrinsicHeight(120), "half the 100-unit inner viewport width")
        }

    @Test
    fun `a tracking Box reports its bottom paint outset in its preferred height`() =
        runComposeSwingTest {
            var tracks by mutableStateOf(true)
            setContent {
                PaneOf {
                    val declared = if (tracks) SwingModifier.tracksViewportWidth() else SwingModifier
                    Box(
                        declared
                            .shadow(SHADOW, Color.BLACK)
                            .styleable {
                                preferredSize(BOX_WIDTH, BOX_HEIGHT)
                                paintOutsets(PaintOutsets.None)
                            },
                    )
                }
            }
            val view = onNodeWithTag("pane").fetch<JScrollPane>().viewport.view as Container
            val tracked = view.layout.preferredLayoutSize(view)
            tracks = false
            awaitIdle()

            assertEquals(view.layout.preferredLayoutSize(view), tracked)
            assertTrue(
                tracked.height > BOX_HEIGHT,
                "the paint outset is part of the height, but it was ${tracked.height}",
            )
        }

    @Test
    fun `a policy's own preferred size is kept when tracking`() =
        runComposeSwingTest {
            setContent {
                PaneOf { Layout(SixtyTall, SwingModifier.tracksViewportWidth()) }
            }
            val view = onNodeWithTag("pane").fetch<JScrollPane>().viewport.view as Container

            assertEquals(Dimension(POLICY_WIDTH, POLICY_HEIGHT), view.layout.preferredLayoutSize(view))
        }
}

/** A pane whose viewport view is what [view] composes. */
@Composable
private fun PaneOf(view: @Composable () -> Unit) {
    ScrollPane(
        modifier = SwingModifier.testTag("pane"),
        style = { preferredSize(PANE_WIDTH, PANE_HEIGHT) },
    ) {
        Viewport { view() }
    }
}

/** A childless policy that sizes itself at 100 by 10 but prefers [POLICY_HEIGHT] tall at whatever width it is given. */
private val SixtyTall =
    object : MeasurePolicy {
        override fun MeasureScope.measure(
            measurables: List<Measurable>,
            constraints: Constraints,
        ): MeasureResult = layout(POLICY_WIDTH, 10) {}

        override fun IntrinsicMeasureScope.preferredSize(
            measurables: List<IntrinsicMeasurable>,
            assignedWidth: Int?,
        ): Dimension = Dimension(POLICY_WIDTH, POLICY_HEIGHT)
    }

private const val SHADOW = 6
private const val BOX_WIDTH = 50
private const val BOX_HEIGHT = 30
private const val POLICY_WIDTH = 100
private const val POLICY_HEIGHT = 60

@Composable
private fun QueryPane(view: @Composable () -> Unit) {
    Panel(PanelLayout.Border()) {
        ConstrainedContentHost(modifier = SwingModifier.center().testTag("queryHost")) {
            Column {
                ScrollPane(
                    modifier = SwingModifier.fillMaxWidth().testTag("queryPane"),
                    horizontalScrollbar = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
                    verticalScrollbar = JScrollPane.VERTICAL_SCROLLBAR_NEVER,
                ) {
                    Viewport { view() }
                }
            }
        }
    }
}

private fun widthSensitivePolicy(widths: MutableList<Int?> = mutableListOf()): MeasurePolicy =
    object : MeasurePolicy {
        override fun MeasureScope.measure(
            measurables: List<Measurable>,
            constraints: Constraints,
        ): MeasureResult = layout(constraints.minWidth, constraints.minHeight) {}

        override fun IntrinsicMeasureScope.preferredSize(
            measurables: List<IntrinsicMeasurable>,
            assignedWidth: Int?,
        ): Dimension {
            widths += assignedWidth
            return Dimension(600, assignedWidth ?: 10)
        }
    }
