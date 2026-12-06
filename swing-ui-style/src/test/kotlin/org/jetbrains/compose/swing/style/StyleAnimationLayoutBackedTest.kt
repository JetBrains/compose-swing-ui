// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/** A property backed by a layout declaration to the parent changes at the end of the animation, like any element. */
class StyleAnimationLayoutBackedTest {
    @Test
    fun aLayoutBackedPropertySwitchesAtTheEndOfTheAnimation() = runComposeSwingTest {
        var amount by mutableIntStateOf(0)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("inset") },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            animate(tween(RAMP_MILLIS, easing = LinearEasing)) { InsetProperty.provide(amount) }
                        },
                )
            }
        }
        val label = onNodeWithText("inset")
        awaitIdle()
        label.assertProperty(0, "the first resolve declares at once") { insetAmount(layout) }

        mainClock.autoAdvance = false
        amount = 8
        awaitIdle()
        mainClock.advanceTimeByFrame()
        label.assertProperty(0, "the layout declaration holds on the first frame") { insetAmount(layout) }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(0, "a third into the ramp the declaration holds") { insetAmount(layout) }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(0, "past halfway the declaration holds") { insetAmount(layout) }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(8, "the end switches the declaration") { insetAmount(layout) }
    }

    private fun Component.insetAmount(layout: InsetLayout): Int {
        val nodes = layout.elementsOf(this).filterIsInstance<InsetNode>()
        return nodes.single().amount
    }
}
