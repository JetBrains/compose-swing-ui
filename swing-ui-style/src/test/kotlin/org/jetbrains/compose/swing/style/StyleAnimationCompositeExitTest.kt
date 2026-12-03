// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** A size declared in a later resolve than a width still leaves in steps to the original size. */
class StyleAnimationCompositeExitTest {
    @Test
    fun aSizeAddedInALaterResolveLeavesBetweenItsValueAndTheOriginalSize() = runComposeSwingTest {
        var widthDeclared by mutableStateOf(true)
        var sizeDeclared by mutableStateOf(false)
        val style = compositeStyle({ widthDeclared }, { sizeDeclared })
        setContent { Panel(style) }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        label.assertProperty(Dimension(WRITTEN_WIDTH, ORIGINAL.height), "the width alone is written") { size }
        sizeDeclared = true
        awaitIdle()
        label.assertProperty(SIZED, "the size added later wins both axes") { size }

        mainClock.autoAdvance = false
        widthDeclared = false
        sizeDeclared = false
        val frames = ArrayList<Dimension>()
        repeat(EXIT_FRAMES) {
            mainClock.advanceTimeByFrame()
            frames += label.fetch().size
        }

        assertEquals(SIZED, frames.first(), "the later size still wins both axes on the first frame: $frames")
        assertTrue(
            frames.all { it.width in ORIGINAL.width..WRITTEN_WIDTH && it.height in ORIGINAL.height..SIZED.height },
            "each axis stays between the original and a declared value: $frames",
        )
        assertTrue(frames.any { it.height in (ORIGINAL.height + 1)..<SIZED.height }, "the size animates: $frames")
        label.assertProperty(ORIGINAL, "the size ends on the original") { size }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(ORIGINAL, "nothing writes after the exit ends") { size }
    }

    @Test
    fun aSizeDeclaredWithAWidthInOneResolveAnimatesItsExit() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        val style = compositeStyle({ declared }, { declared })
        setContent { Panel(style) }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        label.assertProperty(SIZED, "the size wins both axes") { size }

        mainClock.autoAdvance = false
        declared = false
        val heights = ArrayList<Int>()
        repeat(EXIT_FRAMES) {
            mainClock.advanceTimeByFrame()
            label.assertProperty(true, "the height stays between the original and the declared size") {
                heights += height
                height in ORIGINAL.height..SIZED.height
            }
        }

        assertTrue(heights.any { it in (ORIGINAL.height + 1)..<SIZED.height }, "the exit animates: $heights")
        label.assertProperty(ORIGINAL.height, "the height ends on the original") { height }
    }

    private fun compositeStyle(
        widthDeclared: () -> Boolean,
        sizeDeclared: () -> Boolean,
    ) = SwingStyle<LabelStyleScope> {
        animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
            if (widthDeclared()) width(WRITTEN_WIDTH)
            if (sizeDeclared()) size(SIZED.width, SIZED.height)
        }
    }

    // A pane without a layout manager, so only the styles size the label.
    @Composable
    private fun Panel(style: SwingStyle<LabelStyleScope>) {
        LayeredPane { Label("swatch", style = style) }
    }

    private companion object {
        val ORIGINAL = Dimension(0, 0)
        val SIZED = Dimension(200, 100)
        const val WRITTEN_WIDTH = 300
        const val EXIT_FRAMES = 40
    }
}
