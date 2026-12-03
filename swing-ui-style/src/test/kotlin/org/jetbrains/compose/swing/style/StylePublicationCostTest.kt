// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.awt.Font
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

internal class StylePublicationCostTest {
    @Test
    fun animatedForegroundReadsPerLabelDoNotGrowWithPublishingDepth() {
        val shallow = animatedLabelStyleRuns(4)
        val deep = animatedLabelStyleRuns(16)

        assertTrue(shallow > 0, "the labels read the animated foreground, so their styles run over the frames")
        assertEquals(shallow, deep, "label style runs over the same frames")
    }

    @Test
    fun restyleReadsPerLabelDoNotGrowBelowEmptyPublishers() {
        val shallow = readsBelowWithdrawnFonts(4)
        val deep = readsBelowWithdrawnFonts(16)

        assertTrue(shallow >= LABEL_COUNT, "each restyle reads its own background state")
        assertEquals(shallow, deep, "the same number of styled labels restyle at both depths")
    }

    @Test
    fun aShadowedPropertyStyleWritesOnlyTheFinalValueOnMountAndNothingAfterwards() = runComposeSwingTest {
        val writes = mutableListOf<Color>()
        var color by mutableStateOf(Color.RED)
        val listener = SwingModifier.propertyChangeListener("foreground") { writes += it.newValue as Color }
        val later = SwingModifier.property(ComponentProperties.foreground, Color.BLUE)
        setContent {
            SwingNode(
                factory = { JLabel().apply { foreground = Color.GREEN } },
                modifier = listener.styleable { foreground(color) } then later,
            )
        }

        assertEquals(listOf(Color.BLUE), writes)
        writes.clear()
        color = Color.ORANGE
        awaitIdle()

        assertEquals(emptyList(), writes)
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aDescendantsFirstResolveSeesTheAcceptedPublication() = runComposeSwingTest {
        val writes = mutableListOf<Color>()
        val listener = SwingModifier.propertyChangeListener("foreground") { writes += it.newValue as Color }
        setContent {
            Panel(style = { provideNestedStyle(AllComponents) { foreground(Color.RED) } }) {
                Label("child", modifier = listener)
            }
        }
        awaitIdle()

        assertEquals(Color.RED, writes.firstOrNull(), "the first foreground the child is given")
        onNodeWithText("child").assertProperty(Color.RED) { foreground }
    }

    private fun animatedLabelStyleRuns(depth: Int): Int {
        var runs = 0
        var windowStart = 0
        runComposeSwingTest {
            var target by mutableStateOf(Color.RED)
            val typeface = Font(Font.DIALOG, Font.PLAIN, 17)
            setContent {
                Panel(style = { animate(tween(1000, easing = LinearEasing)) { foreground(target) } }) {
                    PublishingPanels(depth, { font(typeface) }) {
                        repeat(LABEL_COUNT) {
                            Label(
                                "label $it",
                                style = {
                                    background(Color.WHITE)
                                    runs++
                                },
                            )
                        }
                    }
                }
            }
            val labels = onAllNodesOfType<JLabel>().assertCountEquals(LABEL_COUNT)
            labels[0].assertProperty(Color.RED) { foreground }

            mainClock.autoAdvance = false
            target = Color.BLUE
            mainClock.advanceTimeBy(200.milliseconds)
            windowStart = runs
            repeat(6) { mainClock.advanceTimeByFrame() }
            runs -= windowStart

            labels[0].assertProperty(true) { foreground.blue in 1..254 }
        }
        return runs
    }

    private fun readsBelowWithdrawnFonts(depth: Int): Int {
        var reads = 0
        runComposeSwingTest {
            var provideFont by mutableStateOf(true)
            var showLabels by mutableStateOf(false)
            val fill = mutableStateOf(Color.WHITE)
            val typeface = Font(Font.DIALOG, Font.PLAIN, 17)
            setContent {
                PublishingPanels(depth, { if (provideFont) font(typeface) }) {
                    if (showLabels) {
                        repeat(LABEL_COUNT) { Label("label $it", style = { background(fill.value) }) }
                    }
                }
            }
            val innermost = onAllNodesOfType<JPanel>().onLast()
            innermost.assertProperty(typeface) { font }

            provideFont = false
            awaitIdle()
            innermost.assertProperty(false) { font == typeface }
            showLabels = true
            awaitIdle()
            val labels = onAllNodesOfType<JLabel>().assertCountEquals(LABEL_COUNT)
            labels[0].assertProperty(Color.WHITE) { background }

            mainClock.autoAdvance = false
            reads =
                countReads {
                    Snapshot.withMutableSnapshot { fill.value = Color.BLUE }
                    repeat(3) { mainClock.advanceTimeByFrame() }
                }
            mainClock.autoAdvance = true
            labels[0].assertProperty(Color.BLUE) { background }
        }
        return reads
    }

    private fun countReads(block: () -> Unit): Int {
        var reads = 0
        Snapshot.observe(readObserver = { reads++ }, block = block)
        return reads
    }
}

@Composable
private fun PublishingPanels(
    depth: Int,
    style: SwingStyle<ContainerStyleScope>,
    content: @Composable () -> Unit,
) {
    if (depth == 0) content() else Panel(style = style) { PublishingPanels(depth - 1, style, content) }
}

private const val LABEL_COUNT = 16
