// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/**
 * A frame whose contribution fails, as a public interpolator throwing does, does not change which declarations a later
 * resolve treats as unchanged.
 */
class StyleAnimationFailedFrameTimelineTest {
    @Test
    fun anUnchangedResolveAfterAFailedFrameLeavesTheAnimationsOnTheirOriginalTimeline() = runComposeSwingTest {
        var failNext = false
        val level =
            stylePropertyOf(
                ComponentPropertyDescriptor<JLabel, Int>(
                    name = "level",
                    read = { it.text.toInt() },
                    write = { label, value -> label.text = value.toString() },
                ),
                interpolate = { a, b, t ->
                    if (failNext) {
                        failNext = false
                        error("interpolation failed")
                    }
                    (a + (b - a) * t).roundToInt()
                },
            )
        val tip =
            stylePropertyOf(
                ComponentPropertyDescriptor<JLabel, Int?>(
                    name = "tipLevel",
                    read = { it.toolTipText?.toInt() },
                    write = { label, value -> label.toolTipText = value?.toString() },
                ),
                interpolate = { a, b, t -> (a + (b - a) * t).roundToInt() },
            )
        var target by mutableIntStateOf(0)
        var unrelated by mutableIntStateOf(0)
        setContent {
            Label(
                "0",
                style = {
                    readPass(unrelated)
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                        level.provide(target)
                        tip.provide(target)
                    }
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        mainClock.autoAdvance = false

        target = 100
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(100.milliseconds)
        label.assertProperty(true, "both animations are under way") {
            text.toInt() in 1 until 100 && toolTipText?.toInt()?.let { it in 1 until 100 } == true
        }

        failNext = true
        runCatching { mainClock.advanceTimeByFrame() }
        mainClock.advanceTimeBy(100.milliseconds)

        unrelated++
        awaitIdle()
        mainClock.advanceTimeBy(100.milliseconds)
        label.assertProperty("100", "the animation reaches its target on its original timeline") { toolTipText }
        label.assertProperty("100", "the failed animation too") { text }
    }
}
