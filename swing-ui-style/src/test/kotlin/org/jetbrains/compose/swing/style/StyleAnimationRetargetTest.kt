// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.spring
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Font
import javax.swing.JLabel
import javax.swing.plaf.ColorUIResource
import javax.swing.plaf.UIResource
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class StyleAnimationRetargetTest {
    @Test
    fun aNewAnimationStartsFromTheComponentForeground() = runComposeSwingTest {
        var target by mutableStateOf(Color.BLACK)
        setContent {
            Label(
                "label",
                style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(target) } },
            )
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.BLACK) { foreground }

        mainClock.autoAdvance = false
        label.fetch().foreground = Color.RED
        target = Color.WHITE
        mainClock.advanceTimeByFrame()
        label.assertProperty(Color.RED) { foreground }

        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(true, "the color interpolates from red toward white") {
            foreground.red > foreground.green && foreground.green > 0
        }

        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(Color.WHITE) { foreground }
    }

    @Test
    fun aRetargetedTweenHoldsTheShownValueDuringItsDelay() = runComposeSwingTest {
        var target by mutableStateOf(Color.RED)
        val spec = tween<Float>(RAMP_MILLIS, delayMillis = RAMP_MILLIS, easing = LinearEasing)
        setContent {
            Label("swatch", style = { animate(spec) { foreground(target) } })
        }
        val label = onNodeOfType<JLabel>()
        mainClock.autoAdvance = false
        target = Color.BLUE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS + RAMP_MILLIS / 2).milliseconds)
        var shown: Color? = null
        label.assertProperty(true, "the first tween is in progress") {
            val current = foreground
            shown = current
            current != Color.RED && current != Color.BLUE
        }

        Snapshot.withMutableSnapshot { target = Color.GREEN }
        awaitIdle()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(shown, "the retargeted tween holds the displayed color during its delay") { foreground }

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(Color.GREEN) { foreground }
    }

    @ParameterizedTest(name = "resource first: {0}")
    @ValueSource(booleans = [false, true])
    fun anEqualColorOfTheOtherUIResourceOwnershipReplacesTheShownColor(resourceFirst: Boolean) = runComposeSwingTest {
        var swapped by mutableStateOf(false)
        setContent {
            Label(
                "label",
                style = {
                    animate(tween(300, easing = LinearEasing)) {
                        foreground(if (swapped == resourceFirst) Color(1, 2, 3) else ColorUIResource(1, 2, 3))
                    }
                },
            )
        }
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(resourceFirst, "the first color is written") {
            foreground is UIResource
        }
        swapped = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(!resourceFirst, "the declared color replaces the shown one") {
            foreground is UIResource
        }
    }

    @Test
    fun enteringAnimateAtTheShownValueLeavesWithTheFromSpec() = runComposeSwingTest {
        var mode by mutableStateOf(0)
        val toSpec = tween<Float>(100, easing = LinearEasing)
        val fromSpec = tween<Float>(400, easing = LinearEasing)
        setContent {
            Label(
                "label",
                style = {
                    when (mode) {
                        0 -> foreground(Color.RED)
                        1 -> animate(toSpec, fromSpec) { foreground(Color.RED) }
                        else -> Unit
                    }
                },
            )
        }
        awaitIdle()
        mode = 1
        awaitIdle()
        mainClock.autoAdvance = false
        mode = 2
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(200.milliseconds)
        onNodeOfType<JLabel>().assertProperty(true, "leaving runs the longer fromSpec, not the finished toSpec") {
            foreground != Color.RED && foreground !is UIResource
        }
    }

    @Test
    fun aChangedToSpecAloneRestartsTheAnimationFromTheShownValue() = runComposeSwingTest {
        val small = Font(Font.DIALOG, Font.PLAIN, 10)
        val large = Font(Font.DIALOG, Font.PLAIN, 30)
        val fromSpec = tween<Float>(300, easing = LinearEasing)
        var target by mutableStateOf(small)
        var duration by mutableStateOf(400)
        setContent {
            Label(
                "label",
                style = { animate(tween(duration, easing = LinearEasing), fromSpec) { font(target) } },
            )
        }
        awaitIdle()
        mainClock.autoAdvance = false
        target = large
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(200.milliseconds)
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true, "halfway through the first spec") { font.size in 19..21 }

        duration = 1000
        mainClock.advanceTimeByFrame()
        label.assertProperty(true, "the restart continues from the value on screen") { font.size in 19..22 }

        mainClock.advanceTimeBy(300.milliseconds)
        label.assertProperty(true, "the new spec runs where the first one has ended") { font.size in 22..24 }

        mainClock.advanceTimeBy(1000.milliseconds)
        label.assertProperty(30, "the new spec ends on the target") { font.size }
    }

    @Test
    fun aShiftInTheFromSpecLookupAloneDoesNotRestartARunningAnimation() = runComposeSwingTest {
        val small = Font(Font.DIALOG, Font.PLAIN, 10)
        val large = Font(Font.DIALOG, Font.PLAIN, 30)
        var mode by mutableStateOf(0)
        var again by mutableStateOf(0)
        setContent {
            Label(
                "label",
                style = {
                    again.hashCode()
                    if (mode == 0) {
                        animate(spring(), tween(1000, easing = LinearEasing)) { font(small) }
                    } else {
                        animate(spring()) { font(large) }
                    }
                },
            )
        }
        awaitIdle()
        mainClock.autoAdvance = false
        mode = 1
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(500.milliseconds)
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true, "halfway through the tween of the previous fromSpec") { font.size in 19..21 }

        again = 1
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(100.milliseconds)
        label.assertProperty(true, "the same block again keeps the running spec") { font.size in 21..23 }
    }
}
