// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.style.iconTextGap
import org.jetbrains.compose.swing.core.MotionDurationScale
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

class StyleAnimationScaleTest {
    @Test
    fun aZeroScaleShowsTheEndValueWithoutAnyIntermediateOne() = runComposeSwingTest(effectContext = ScaleOf(0f)) {
        var target by mutableStateOf(Color.BLACK)
        setContent {
            Label("x", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(target) } })
        }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        label.assertProperty(Color.BLACK) { foreground }
        val changes = label.fetch().newValuesOf("foreground")

        mainClock.autoAdvance = false
        target = Color.WHITE
        mainClock.advanceTimeByFrame()
        label.assertProperty(Color.WHITE, "the end value shows on the first frame") { foreground }
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()

        assertEquals(listOf<Any?>(Color.WHITE), changes, "no intermediate color was ever shown")
    }

    @Test
    fun retargetingAtZeroScaleAppliesTheNewGapBeforeAnotherFrame() {
        val motionScale = ScaleOf(1f)
        runComposeSwingTest(effectContext = motionScale) {
            var targetGap by mutableIntStateOf(0)
            setContent {
                Label("x", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { iconTextGap(targetGap) } })
            }
            val label = onNodeOfType<JLabel>()
            awaitIdle()
            label.assertProperty(0) { iconTextGap }

            mainClock.autoAdvance = false
            targetGap = 100
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
            label.assertProperty(true, "expected an intermediate gap") { iconTextGap in 1 until 100 }

            motionScale.scaleFactor = 0f
            targetGap = 200
            awaitIdle()
            label.assertProperty(200, "the retarget applies before another frame") { iconTextGap }
        }
    }

    private class ScaleOf(
        override var scaleFactor: Float,
    ) : MotionDurationScale
}
