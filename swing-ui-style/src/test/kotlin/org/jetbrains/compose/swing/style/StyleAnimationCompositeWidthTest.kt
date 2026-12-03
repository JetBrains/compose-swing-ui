// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A width that leaves a declared `size` animates toward the value below it, then the size is back in effect. */
class StyleAnimationCompositeWidthTest {
    @Test
    fun anAnimatedWidthLeavingAStandingSizeExitsTowardTheValueBelowAndSettlesAtTheSize() = runComposeSwingTest {
        var widthDeclared by mutableStateOf(true)
        // A layered pane has no layout manager, so only the style sizes the label.
        setContent {
            LayeredPane {
                Label(
                    "swatch",
                    // The size stands in an earlier declaration, so it is what lies below the animated width.
                    modifier = SwingModifier.styleable { size(SIZED.width, SIZED.height) },
                    style = {
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                            if (widthDeclared) width(WRITTEN_WIDTH)
                        }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        label.assertProperty(Dimension(WRITTEN_WIDTH, SIZED.height), "the later width wins over the size") { size }

        mainClock.autoAdvance = false
        widthDeclared = false
        awaitIdle()
        val widths = ArrayList<Int>()
        val heights = ArrayList<Int>()
        repeat(40) {
            mainClock.advanceTimeByFrame()
            label.assertProperty(true, "sampling") {
                widths += width
                heights += height
                true
            }
        }

        assertEquals(listOf(SIZED.height), heights.distinct(), "the size's height is never touched: $heights")
        assertEquals(WRITTEN_WIDTH, widths.first(), "the exit starts from the declared width: $widths")
        assertTrue(widths.any { it < SIZED.width }, "the width exits toward the value below it: $widths")
        assertEquals(SIZED.width, widths.last(), "the width settles at the declared size: $widths")
        assertTrue(widths.takeLastWhile { it == SIZED.width }.size > 10, "writes stop once it settles: $widths")
        label.assertProperty(SIZED, "the size composite is back in effect") { size }
    }

    private companion object {
        val SIZED = Dimension(200, 100)
        const val WRITTEN_WIDTH = 300
    }
}
