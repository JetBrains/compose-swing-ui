// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.style.iconTextGap
import org.jetbrains.compose.swing.core.MotionDurationScale
import org.jetbrains.compose.swing.core.OnDemandComposition
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class StyleAnimationScaleTest {
    @Test
    fun aZeroScaleShowsTheEndValueWithoutAnyIntermediateOne() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }
        var target by mutableStateOf(Color.BLACK)
        val noMotion =
            object : MotionDurationScale {
                override val scaleFactor: Float = 0f
            }
        val composition =
            OnDemandComposition(parentContext, noMotion) {
                Label("x", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(target) } })
            }
        try {
            val label = composition.recompose {} as JLabel
            assertEquals(Color.BLACK, label.foreground)
            val changes = label.newValuesOf("foreground")

            mainClock.autoAdvance = false
            composition.recompose { target = Color.WHITE }
            mainClock.advanceTimeByFrame()
            assertEquals(Color.WHITE, label.foreground, "the end value shows on the first frame")
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeByFrame()

            assertEquals(listOf<Any?>(Color.WHITE), changes, "no intermediate color was ever shown")
        } finally {
            composition.dispose()
        }
    }

    @Test
    fun retargetingAtZeroScaleAppliesTheNewGapBeforeAnotherFrame() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }
        var targetGap by mutableIntStateOf(0)
        val motionScale =
            object : MotionDurationScale {
                override var scaleFactor: Float = 1f
            }
        val composition =
            OnDemandComposition(parentContext, motionScale) {
                val gap = targetGap
                Label("x", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { iconTextGap(gap) } })
            }
        try {
            val label = composition.recompose {} as JLabel
            assertEquals(0, label.iconTextGap)

            mainClock.autoAdvance = false
            composition.recompose { targetGap = 100 }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
            val intermediateGap = label.iconTextGap
            assertTrue(intermediateGap in 1 until 100, "expected an intermediate gap, got $intermediateGap")

            composition.recompose {
                motionScale.scaleFactor = 0f
                targetGap = 200
            }
            assertEquals(200, label.iconTextGap, "the retarget applies before another frame")
        } finally {
            composition.dispose()
        }
    }
}
