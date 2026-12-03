// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import javax.swing.JLabel
import kotlin.test.Test

/** An animated frame writes the overlapping size setters only: later width and height win on each sampled frame. */
class StyleAnimationFootprintTest {
    @Test
    fun aFrameWritesOnlyTheOverlappingSizeSettersAcrossTwoStyles() = runComposeSwingTest {
        val styleHeight = 17
        var big by mutableStateOf(false)
        val first =
            SwingStyle<LabelStyleScope> {
                animate(tween(RAMP_MILLIS, easing = LinearEasing)) { width(if (big) 90 else 10) }
            }
        val second =
            SwingStyle<LabelStyleScope> {
                height(styleHeight)
            }
        // A parent without a layout manager, so only the styles and the custom writer size the label.
        setContent {
            LayeredPane {
                SwingNode(
                    factory = { RecordingLabel() },
                    modifier =
                        SwingModifier
                            .styleable(SwatchKind, first)
                            .then(WidthAndHeightWriter)
                            .styleable(SwatchKind, second),
                )
            }
        }
        val node = onNodeOfType<JLabel>()
        val label = onNodeOfType<RecordingLabel>()
        awaitIdle()
        mainClock.autoAdvance = false
        big = true
        mainClock.advanceTimeByFrame()

        repeat(2) {
            label.fetch().clearSizeCalls()
            mainClock.advanceTimeByFrame()
            label.assertProperty(Dimension(CUSTOM_WIDTH, styleHeight), "each frame shows the later writers' size") {
                size
            }
            label.assertProperty(true, "a frame writes no size other than the later writers'") {
                sizeCalls.all { it == Dimension(CUSTOM_WIDTH, styleHeight) }
            }
        }
        node.assertProperty(Dimension(CUSTOM_WIDTH, styleHeight), "the later writers' size holds") { size }
    }

    /** A label that logs the calls of the size setter the test watches. */
    private class RecordingLabel : JLabel("swatch") {
        val sizeCalls = mutableListOf<Dimension>()

        fun clearSizeCalls() = sizeCalls.clear()

        override fun setSize(
            width: Int,
            height: Int,
        ) {
            sizeCalls += Dimension(width, height)
            super.setSize(width, height)
        }
    }

    /** Sets a width and a height through descriptors, so the style before it loses its width and the one after wins. */
    private object WidthAndHeightWriter : SwingModifier.NodeElement<JLabel, WidthAndHeightWriter.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java

        override fun create(): Node = Node()

        override fun update(node: Node) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = javaClass.hashCode()

        class Node :
            SwingModifier.ComponentNode<JLabel>(),
            PropertyModifierNode {
            override fun ComponentPropertyScope.applyProperties() {
                set(ComponentProperties.width, CUSTOM_WIDTH)
                set(ComponentProperties.height, CUSTOM_HEIGHT)
            }
        }
    }

    private companion object {
        const val CUSTOM_WIDTH = 55
        const val CUSTOM_HEIGHT = 44
    }
}
