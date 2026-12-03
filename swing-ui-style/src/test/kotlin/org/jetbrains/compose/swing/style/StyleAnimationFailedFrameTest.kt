// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.style.iconTextGap
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * A failed frame goes to the EDT exception handler and forces no final value. The animations keep running, and later
 * changes animate as any change does.
 */
class StyleAnimationFailedFrameTest {
    @Test
    fun afterASetterFailsOnAFrameTheAnimationsContinueAndALaterChangeReachesItsTarget() = runComposeSwingTest {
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

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        assertTrue(
            ramp.levelLog[levelWritesBeforeFailure + 1] > ramp.levelLog[levelWritesBeforeFailure],
            "the failed frame is not retried with a final value: ${ramp.levelLog}",
        )
        label.assertProperty("100", "the failed animation still reaches its target") { text }
        label.assertProperty("100", "the other animation reaches its target") { toolTipText }

        target = 200
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty("200", "the later change reaches its target") { text }
        label.assertProperty("200", "the other property reaches its target too") { toolTipText }
    }

    @Test
    fun afterASetterFailsOnTheFrameOfTheOnlyAnimationItContinuesToItsTarget() = runComposeSwingTest {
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

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty("100", "the animation reaches its target through later frames") { text }
    }

    @Test
    fun aCancellationFromAFrameReachesTheHandlerAndTheAnimationsContinue() = runComposeSwingTest {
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

        ramp.cancelNextFrame = true
        val delivered = runCatching { mainClock.advanceTimeByFrame() }.exceptionOrNull()
        assertTrue(ramp.frameCanceled)
        assertTrue(delivered is CancellationException, "the handler receives the cancellation: $delivered")
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty("100") { text }
        label.assertProperty("100") { toolTipText }

        target = 200
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(100.milliseconds)
        label.assertProperty(true, "the next target is animating") { text.toInt() in displayedLevel + 1 until 200 }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty("200") { text }
        label.assertProperty("200") { toolTipText }
    }

    @Test
    fun aDelegateFailingOnAFrameWritesNothingOfThatFrameAndTheAnimationsContinue() = runComposeSwingTest {
        val mark = stylePropertyOf<SwingModifier.NodeElement<*, *>> { it }
        var target by mutableIntStateOf(0)
        var failure: IllegalStateException? = null
        setContent {
            Label(
                "gap",
                style = {
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                        iconTextGap(target)
                        mark.provide(FailingMark(if (target == 0) "a" else "b") { failure })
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
        label.assertProperty(true, "the gap is under way before the delegate fails") { iconTextGap in 1..<50 }

        failure = IllegalStateException("delegate refused")
        val delivered = runCatching { mainClock.advanceTimeBy(100.milliseconds) }.exceptionOrNull()
        assertSame(failure, delivered)
        failure = null
        label.assertProperty(true, "the halfway frame whose delegate failed writes nothing") { iconTextGap in 1..<50 }

        mainClock.advanceTimeBy(50.milliseconds)
        label.assertProperty(true, "the gap goes on animating after the failure") { iconTextGap in 51..<100 }

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(100, "the animation goes on and the gap reaches its target") { iconTextGap }
    }

    private data class FailingMark(
        private val tag: String,
        private val failure: () -> IllegalStateException?,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "mark"

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) {
            if (tag == "b") failure()?.let { throw it }
        }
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
