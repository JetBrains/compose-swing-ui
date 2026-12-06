// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import io.mockk.mockkConstructor
import io.mockk.verify
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.findNearestAncestor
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
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

internal class StylePublicationCostTest {
    @Test
    fun animatedForegroundReadsPerLabelDoNotGrowWithPublishingDepth() {
        val shallow = animatedLabelReads(4)
        val deep = animatedLabelReads(16)

        assertTrue(shallow > 0, "the animated labels record reads")
        assertEquals(shallow, deep, "label reads over the same frames, with panel-only reads subtracted")
    }

    @Test
    fun restyleReadsPerLabelDoNotGrowBelowEmptyPublishers() {
        val shallow = readsBelowWithdrawnFonts(4)
        val deep = readsBelowWithdrawnFonts(16)

        assertTrue(shallow >= LABEL_COUNT, "each restyle reads its own background state")
        assertEquals(shallow, deep, "the same number of styled labels restyle at both depths")
    }

    @Test
    fun aLocalOnlyStyleDoesNotPublishWhenItsWriteFails() {
        val failure = IllegalStateException("Foreground write failed")
        val modifier = SwingModifier.styleable { foreground(Color.MAGENTA) }
        val actual =
            assertFailsWith<IllegalStateException> {
                runComposeSwingTest {
                    mockkConstructor(StylePublication::class, localToThread = true) {
                        try {
                            setContent { SwingNode(factory = { CountingLabel { throw failure } }, modifier = modifier) }
                        } finally {
                            verify(exactly = 0) { anyConstructed<StylePublication>().publish(any(), any(), any()) }
                        }
                    }
                }
            }
        assertEquals(failure.message, actual.message)
    }

    @Test
    fun aPropertyOnlyStyleWritesBetweenTheListenerAndAnEqualLaterWriter() = runComposeSwingTest {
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

        assertEquals(listOf(Color.RED, Color.BLUE), writes)
        writes.clear()
        color = Color.ORANGE
        awaitIdle()

        assertEquals(listOf(Color.ORANGE, Color.BLUE), writes)
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aLaterAttachSeesTheMountedStylePublication() = runComposeSwingTest {
        val publications = mutableListOf<Boolean>()
        val modifier =
            SwingModifier.styleable {
                provideNestedStyle(AllComponents) { foreground(Color.RED) }
            } then ReadMountPublication { publications += it }
        setContent { SwingNode(factory = ::JLabel, modifier = modifier) }
        awaitIdle()

        assertEquals(listOf(true), publications)
    }

    private data class ReadMountPublication(
        val read: (Boolean) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, ReadMountPublication.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java

        override fun create(): Node = Node(read)

        override fun update(node: Node) = Unit

        class Node(
            private val read: (Boolean) -> Unit,
        ) : SwingModifier.ComponentNode<JLabel>() {
            override fun onAttach() {
                val style = findNearestAncestor(StyleNode::class.java) as? StyleNode
                read(style?.publication?.owns(AllComponents) == true)
            }
        }
    }

    private class CountingLabel(
        private val written: (() -> Unit)?,
    ) : JLabel() {
        override fun setForeground(foreground: Color?) {
            written?.invoke()
            super.setForeground(foreground)
        }
    }

    private fun animatedLabelReads(depth: Int): Int =
        animatedForegroundReads(depth, LABEL_COUNT) - animatedForegroundReads(depth, 0)

    private fun animatedForegroundReads(
        depth: Int,
        labelCount: Int,
    ): Int {
        var reads = 0
        runComposeSwingTest {
            var target by mutableStateOf(Color.RED)
            val typeface = Font(Font.DIALOG, Font.PLAIN, 17)
            setContent {
                Panel(style = { animate(tween(1000, easing = LinearEasing)) { foreground(target) } }) {
                    PublishingPanels(depth, { font(typeface) }) {
                        repeat(labelCount) { Label("label $it", style = { background(Color.WHITE) }) }
                    }
                }
            }
            val labels = onAllNodesOfType<JLabel>().assertCountEquals(labelCount)
            if (labelCount > 0) labels[0].assertProperty(Color.RED) { foreground }

            mainClock.autoAdvance = false
            target = Color.BLUE
            mainClock.advanceTimeBy(200.milliseconds)
            reads =
                countReads {
                    repeat(6) { mainClock.advanceTimeByFrame() }
                }

            if (labelCount > 0) labels[0].assertProperty(true) { foreground.blue in 1..254 }
        }
        return reads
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
