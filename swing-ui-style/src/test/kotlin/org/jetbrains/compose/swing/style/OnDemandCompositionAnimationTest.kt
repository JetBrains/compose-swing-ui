// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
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
}
