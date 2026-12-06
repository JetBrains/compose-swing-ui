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
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import javax.swing.JLabel
import kotlin.test.Test

/** An animated frame applies like an ordinary change of the declared value: later writers are rewritten in order. */
class StyleAnimationFootprintTest {
    @Test
    fun frameRewritesLaterWritersAcrossTwoStylesInOrder() = runComposeSwingTest {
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
            label.assertProperty(3, "each animation frame writes three setters") { sizeCalls.size }
            label.assertProperty(
                listOf(Dimension(CUSTOM_WIDTH, CUSTOM_HEIGHT), Dimension(CUSTOM_WIDTH, styleHeight)),
                "the custom writer, then the second style's height, follow the animated width in order",
            ) { sizeCalls.drop(1) }
            label.assertProperty(styleHeight, "the animated width keeps the height it holds") {
                sizeCalls.first().height
            }
        }
        node.assertProperty(Dimension(CUSTOM_WIDTH, styleHeight), "the later writers hold the final size") {
            size
        }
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

    /** Holds the width and overwrites the height, so a frame of the width reaches whoever declares the height. */
    private object WidthAndHeightWriter : SwingModifier.NodeElement<JLabel, WidthAndHeightWriter.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java

        override val heldProperties: Set<String> get() = setOf("width")

        override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(ComponentProperties.height)

        override fun create(): Node = Node()

        override fun update(node: Node) {
            node.component.setSize(CUSTOM_WIDTH, CUSTOM_HEIGHT)
        }

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = javaClass.hashCode()

        /** Puts back the width it found on attach, as a custom writer must for the width it holds. */
        class Node : SwingModifier.ComponentNode<JLabel>() {
            private var foundWidth = 0

            override fun onAttach() {
                foundWidth = component.width
            }

            override fun onDetach() {
                component.setSize(foundWidth, component.height)
            }
        }
    }

    private companion object {
        const val CUSTOM_WIDTH = 55
        const val CUSTOM_HEIGHT = 44
    }
}
