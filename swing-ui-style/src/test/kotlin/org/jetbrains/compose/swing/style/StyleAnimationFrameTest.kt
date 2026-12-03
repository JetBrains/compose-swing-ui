// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.clearMocks
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertTrue

/** A frame of an animation shows the next value without running the style again. */
class StyleAnimationFrameTest {
    @Test
    fun aFrameDoesNotRunTheStyleBlock() = runComposeSwingTest {
        var target by mutableStateOf(Color.BLACK)
        val styleBodyRuns = mockk<Runnable>(relaxUnitFun = true)
        val animateBlockRuns = mockk<Runnable>(relaxUnitFun = true)
        setContent {
            Label(
                "swatch",
                style = {
                    styleBodyRuns.run()
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                        animateBlockRuns.run()
                        foreground(target)
                    }
                },
            )
        }
        val label = onNodeOfType<JLabel>()

        mainClock.autoAdvance = false
        target = Color.WHITE
        awaitIdle()
        clearMocks(styleBodyRuns, animateBlockRuns, answers = false)
        val shown = label.fetch().newValuesOf("foreground")
        val colors = LinkedHashSet<Any?>()
        repeat(12) {
            mainClock.advanceTimeByFrame()
            val color = shown.lastOrNull() ?: Color.BLACK
            label.assertProperty(color) { foreground }
            colors += color
        }

        assertTrue(colors.size > 2, "the color changes across the frames: $colors")
        verify(exactly = 0) { styleBodyRuns.run() }
        verify(exactly = 0) { animateBlockRuns.run() }
    }
}
