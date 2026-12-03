// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.Easing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import javax.swing.JLabel
import javax.swing.plaf.ColorUIResource
import javax.swing.plaf.UIResource
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.milliseconds

class StyleColorFrameTest {
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun translucentFramesPreserveStartingOwnership(resourceFirst: Boolean) {
        val startColor = Color(10, 20, 30, 40)
        val stopColor = Color(200, 150, 100, 160)
        val start = if (resourceFirst) ColorUIResource(startColor) else startColor
        val stop = if (resourceFirst) stopColor else ColorUIResource(stopColor)

        assertSame(start, interpolateColorFrame(start, stop, 0f))
        val expectedFrames =
            listOf(
                0.5f to Color(98, 81, 66, 100),
                1f to Color(200, 150, 100, 160),
                1.25f to Color(200, 150, 100, 160),
            )
        for ((fraction, expected) in expectedFrames) {
            val frame = interpolateColorFrame(start, stop, fraction)
            assertEquals(expected, frame)
            assertEquals(resourceFirst, frame is UIResource)
        }

        val sameOwnershipStop = if (resourceFirst) ColorUIResource(stopColor) else stopColor
        assertSame(sameOwnershipStop, interpolateColorFrame(start, sameOwnershipStop, 1.25f))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun overshootingForegroundFramesPreserveOwnershipUntilSettlement(resourceFirst: Boolean) = runComposeSwingTest {
        val startColor = Color(10, 20, 30, 40)
        val stopColor = Color(200, 150, 100, 160)
        val start = if (resourceFirst) ColorUIResource(startColor) else startColor
        val stop = if (resourceFirst) stopColor else ColorUIResource(stopColor)
        val overshoot = Easing { fraction -> if (fraction < 0.25f) fraction * 5f else 1.25f }
        var target by mutableStateOf(start)
        setContent {
            Label("swatch", style = { animate(tween(RAMP_MILLIS, easing = overshoot)) { foreground(target) } })
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true) { foreground === start }

        mainClock.autoAdvance = false
        target = stop
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)

        label.assertProperty(stop.rgb) { foreground.rgb }
        label.assertProperty(resourceFirst) { foreground is UIResource }

        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(true) { foreground === stop }
    }
}
