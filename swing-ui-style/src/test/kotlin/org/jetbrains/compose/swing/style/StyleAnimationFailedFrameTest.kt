// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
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
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * A failed frame write ends every running animation of the style. Later changes can still animate.
 */
class StyleAnimationFailedFrameTest {
    @Test
    fun afterASetterFailsOnAFrameBothAnimationsSettleWithoutFurtherFramesAndALaterChangeReachesItsTarget() =
        runComposeSwingTest {
            val ramp = RampFixture()
            var target by mutableIntStateOf(0)
            setContent {
                Label(
                    "0",
                    style = {
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                            ramp.level.provide(target)
                            ramp.tip.provide(target)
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
            label.assertProperty(true, "the move is under way") { text.toInt() in 1 until 100 }

            label.assertProperty(true, "the tooltip animation is under way") {
                toolTipText?.toInt()?.let { it in 1 until 100 } == true
            }

            val levelWritesBeforeFailure = ramp.levelLog.size
            ramp.failNext = true
            assertSame(ramp.failure, runCatching { mainClock.advanceTimeByFrame() }.exceptionOrNull())

            label.assertProperty("100", "the failed animation settles") { text }
            label.assertProperty("100", "the other animation settles on the same frame") { toolTipText }

            val tipWritesAfterFailure = ramp.tipLog.size
            mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
            assertEquals(
                listOf(100),
                ramp.levelLog.drop(levelWritesBeforeFailure + 1),
                "the failed setter is followed only by the resolved value",
            )
            assertEquals(tipWritesAfterFailure, ramp.tipLog.size, "the settled tooltip writes no more frames")

            target = 200
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
            label.assertProperty("200", "the later change reaches its target") { text }
            label.assertProperty("200", "the other property reaches its target too") { toolTipText }
        }

    @Test
    fun afterASetterFailsOnTheFrameOfTheOnlyAnimationTheResolvedValueIsShown() = runComposeSwingTest {
        val ramp = RampFixture()
        var target by mutableIntStateOf(0)
        setContent {
            Label("0", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { ramp.level.provide(target) } })
        }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        mainClock.autoAdvance = false

        target = 100
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(100.milliseconds)
        label.assertProperty(true, "the move is under way") { text.toInt() in 1 until 100 }

        ramp.failNext = true
        runCatching { mainClock.advanceTimeByFrame() }

        // No other animation runs, so nothing later redeclares the failed property; the failure ends with its tail.
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty("100", "the failed animation leaves the resolved value, not a frame value") { text }
    }

    @Test
    fun cancelingAFrameKeepsTheDisplayedValuesAndAllowsTheNextTargetToAnimate() = runComposeSwingTest {
        val ramp = RampFixture()
        var target by mutableIntStateOf(0)
        setContent {
            Label(
                "0",
                style = {
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                        ramp.level.provide(target)
                        ramp.tip.provide(target)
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
        val displayedLevel = ramp.levelLog.last()
        val displayedTip = ramp.tipLog.last()

        ramp.cancelNextFrame = true
        mainClock.advanceTimeByFrame()
        assertTrue(ramp.frameCanceled)
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(displayedLevel.toString()) { text }
        label.assertProperty(displayedTip.toString()) { toolTipText }

        target = 200
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(100.milliseconds)
        label.assertProperty(true, "the next target is animating") { text.toInt() in displayedLevel + 1 until 200 }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty("200") { text }
        label.assertProperty("200") { toolTipText }
    }

    /** Holds the animated properties and injects one frame failure or cancellation. */
    private class RampFixture {
        var failNext = false
        var cancelNextFrame = false
        var frameCanceled = false
            private set
        val failure = IllegalArgumentException("setter failed")
        val levelLog = mutableListOf<Int>()
        val tipLog = mutableListOf<Int?>()

        val level =
            stylePropertyOf(
                ComponentPropertyDescriptor<JLabel, Int>(
                    name = "level",
                    read = { it.text.toInt() },
                    write = { label, value ->
                        levelLog += value
                        if (failNext) {
                            failNext = false
                            throw failure
                        }
                        label.text = value.toString()
                    },
                ),
                interpolate = { a, b, t ->
                    if (cancelNextFrame) {
                        cancelNextFrame = false
                        frameCanceled = true
                        throw CancellationException("frame canceled")
                    }
                    (a + (b - a) * t).roundToInt()
                },
            )

        // A null tooltip is read as null and written back as null, so restoring the original leaves it null.
        val tip =
            stylePropertyOf(
                ComponentPropertyDescriptor<JLabel, Int?>(
                    name = "tipLevel",
                    read = { it.toolTipText?.toInt() },
                    write = { label, value ->
                        tipLog += value
                        label.toolTipText = value?.toString()
                    },
                ),
                interpolate = { a, b, t -> (a + (b - a) * t).roundToInt() },
            )
    }
}
