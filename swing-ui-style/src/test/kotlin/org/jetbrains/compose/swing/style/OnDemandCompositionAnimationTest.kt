// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.BroadcastFrameClock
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
import org.jetbrains.compose.swing.core.OnDemandComposition
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** A composition that is no cell renderer animates a style change made through [OnDemandComposition.recompose]. */
class OnDemandCompositionAnimationTest {
    @Test
    fun aRecomposeWriteAnimatesAStyleOutsideACell() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }
        var target by mutableStateOf(Color.BLACK)
        val composition =
            OnDemandComposition(parentContext) {
                Label("x", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(target) } })
            }
        try {
            val label = composition.recompose {} as JLabel
            assertEquals(Color.BLACK, label.foreground)

            mainClock.autoAdvance = false
            composition.recompose { target = Color.WHITE }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeByFrame()

            assertNotEquals(Color.BLACK, label.foreground, "the change has started to animate: ${label.foreground}")
            assertNotEquals(Color.WHITE, label.foreground, "the change snapped to its target: ${label.foreground}")
        } finally {
            composition.dispose()
        }
    }

    @Test
    fun aSuppliedFrameClockDrivesAStyleAnimationFrameByFrame() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }
        var gap by mutableIntStateOf(0)
        val clock = BroadcastFrameClock()
        val composition =
            OnDemandComposition(parentContext, clock) {
                Label("x", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { iconTextGap(gap) } })
            }
        try {
            val label = composition.recompose {} as JLabel
            mainClock.autoAdvance = false
            composition.recompose { gap = 100 }
            awaitIdle()

            clock.sendFrame(0L)
            awaitIdle()
            clock.sendFrame(RAMP_MILLIS / 2 * NANOS_PER_MILLI)
            awaitIdle()
            assertEquals(50, label.iconTextGap, "half the ramp on the supplied clock shows half the gap")

            clock.sendFrame(RAMP_MILLIS * NANOS_PER_MILLI)
            awaitIdle()
            assertEquals(100, label.iconTextGap, "the ramp's end on the supplied clock shows the target")
        } finally {
            composition.dispose()
        }
    }
}

private const val NANOS_PER_MILLI = 1_000_000L
