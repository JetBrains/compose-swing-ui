// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.RepeatMode
import org.jetbrains.compose.swing.animation.core.repeatable
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.components.style.checked
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.movableComponentOf
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.plaf.UIResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class StyleAnimationTransitionTest {
    @Test
    fun aKeptAnimationUsesTheLatestFromSpec() = runComposeSwingTest {
        var checked by mutableStateOf(false)
        var slow by mutableStateOf(false)
        val fast = tween<Float>(RAMP_MILLIS, easing = LinearEasing)
        val slowSpec = tween<Float>(RAMP_MILLIS * 4, easing = LinearEasing)
        setContent {
            CheckBox(
                "box",
                checked = checked,
                onCheckedChange = {},
                style = {
                    foreground(Color.BLACK)
                    checked { animate(fast, if (slow) slowSpec else fast) { foreground(Color.WHITE) } }
                },
            )
        }
        val box = onNodeOfType<JCheckBox>()
        checked = true
        awaitIdle()
        box.assertProperty(Color.WHITE) { foreground }
        slow = true
        awaitIdle()
        box.assertProperty(Color.WHITE) { foreground }
        mainClock.autoAdvance = false
        checked = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        box.assertProperty(false, "the latest fromSpec is still running") { foreground == Color.BLACK }
        box.assertProperty(false) { foreground == Color.WHITE }
        mainClock.advanceTimeBy((RAMP_MILLIS * 4).milliseconds)
        box.assertProperty(true) { foreground === Color.BLACK }
    }

    @ParameterizedTest
    @ValueSource(strings = ["initial", "entered"])
    fun aWithdrawnBlockAnimatesBackAndRestoresItsOriginalInstance(activation: String) = runComposeSwingTest {
        val label = JLabel("swatch")
        val placement = movableComponentOf(label)
        val original = label.foreground
        assertTrue(original is UIResource, "the look and feel sets the label's foreground")
        var accented by mutableStateOf(activation == "initial")
        val style =
            SwingStyle<LabelStyleScope> {
                if (accented) animate(tween(RAMP_MILLIS)) { foreground(Color.RED) }
            }
        setContent {
            placement(SwingModifier.styleable(SwatchKind, style))
        }
        if (activation == "entered") {
            assertSame(original, label.foreground)
            accented = true
            awaitIdle()
        }
        assertEquals(Color.RED, label.foreground)

        val shown = label.newValuesOf("foreground")
        mainClock.autoAdvance = false
        accented = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        assertTrue(shown.size > 2, "the foreground animates back over frames: $shown")
        assertSame(original, label.foreground, "the property gets back its original instance")
    }

    @Test
    fun aNewTargetContinuesFromTheValueOnScreen() = runComposeSwingTest {
        var target by mutableStateOf(0)
        // A layered pane lays no child out, so only the style sizes the label.
        setContent {
            LayeredPane {
                Label("swatch", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { width(target) } })
            }
        }
        val label = onNodeOfType<JLabel>()

        mainClock.autoAdvance = false
        target = MANY_STARS
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        var onScreen = 0
        label.assertProperty(true, "the width is on its way") {
            onScreen = width
            width in 1 until MANY_STARS
        }

        target = 0
        mainClock.advanceTimeByFrame()
        label.assertProperty(true, "the reversal starts from the screen") {
            width in (onScreen - MANY_STARS / 10)..onScreen
        }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the width continues toward the new target") { width in 1 until onScreen }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(0) { width }
    }

    @Test
    fun aNewTargetStopsTheFramesOfTheAnimationItReplaces() = runComposeSwingTest {
        var target by mutableStateOf(0)
        // Outlasts the replacing animation, so a frame it still ran would show after that one ended.
        val slow = tween<Float>(RAMP_MILLIS * 4, easing = LinearEasing)
        val replacing = tween<Float>(RAMP_MILLIS, easing = LinearEasing)
        setContent {
            LayeredPane {
                Label("swatch", style = {
                    animate(if (target == MANY_STARS) slow else replacing) { width(target) }
                })
            }
        }
        val label = onNodeOfType<JLabel>()
        mainClock.autoAdvance = false
        target = MANY_STARS
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        var onScreen = 0
        label.assertProperty(true, "the first animation runs") {
            onScreen = width
            width in 1 until MANY_STARS
        }

        target = 0
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the replacing animation runs from the screen") { width in 0 until onScreen }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(0, "the interrupted animation writes no frame after the replacing one ended") { width }
    }

    @Test
    fun anUncheckedBoxAnimatesBackWithTheFromSpecOfItsCheckedBlock() = runComposeSwingTest {
        var checked by mutableStateOf(false)
        val toSpec = tween<Float>(RAMP_MILLIS / 2, easing = LinearEasing)
        val fromSpec = tween<Float>(RAMP_MILLIS * 2, easing = LinearEasing)
        setContent {
            CheckBox(
                "box",
                checked = checked,
                onCheckedChange = {},
                style = {
                    foreground(Color.BLACK)
                    checked { animate(toSpec, fromSpec) { foreground(Color.WHITE) } }
                },
            )
        }
        val label = onNodeOfType<JCheckBox>()

        mainClock.autoAdvance = false
        checked = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(Color.WHITE, "checking animates with the toSpec") { foreground }

        checked = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(true, "unchecking animates with the fromSpec") {
            foreground != Color.BLACK && foreground != Color.WHITE
        }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(true, "the plain value stands once the fromSpec ends") { foreground === Color.BLACK }
    }

    @Test
    fun aReversingFromSpecKeepsRunningAfterFirstShowingItsTarget() = runComposeSwingTest {
        var accented by mutableStateOf(true)
        val ramp = tween<Float>(RAMP_MILLIS, easing = LinearEasing)
        val reversing = repeatable(3, ramp, RepeatMode.Reverse)
        setContent {
            Label(
                "tinted",
                style = {
                    foreground(Color.BLACK)
                    if (accented) {
                        animate(ramp, reversing) { foreground(Color.WHITE) }
                    }
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.WHITE) { foreground }
        val shown = label.fetch().newValuesOf("foreground")

        mainClock.autoAdvance = false
        accented = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 4).milliseconds)

        val reds = shown.map { (it as Color).red }
        val directions =
            reds.zipWithNext { a, b -> b.compareTo(a) }.filter { it != 0 }.map { if (it < 0) -1 else 1 }
        assertEquals(
            listOf(-1, 1, -1),
            directions.fold(emptyList<Int>()) { runs, d ->
                if (runs.lastOrNull() == d) runs else runs + d
            },
            "the shown values fall, rise and fall again: $reds",
        )
        label.assertProperty(Color.BLACK) { foreground }
    }

    @Test
    fun aDetachMidAnimationRestoresAtOnceAndStopsTheAnimation() = runComposeSwingTest {
        val component = JLabel("swatch")
        val placement = movableComponentOf(component)
        val original = component.foreground
        assertTrue(original is UIResource, "the look and feel sets the label's foreground")
        var target by mutableStateOf(Color.BLACK)
        var present by mutableStateOf(true)
        val style =
            SwingStyle<LabelStyleScope> {
                animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(target) }
            }
        setContent { if (present) placement(SwingModifier.styleable(SwatchKind, style)) }

        mainClock.autoAdvance = false
        target = Color.WHITE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        assertTrue(
            component.foreground != Color.BLACK && component.foreground != Color.WHITE &&
                component.foreground !== original,
            "the animation runs",
        )

        present = false
        mainClock.advanceTimeByFrame()
        assertSame(original, component.foreground, "detaching gives the label back its original foreground")
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        assertSame(original, component.foreground, "no animation writes a frame after the detach")
    }

    @Test
    fun aStyleEndingItsDemandMidAnimationLetsTheExitRunToTheOriginal() = runComposeSwingTest {
        val component = JLabel("swatch")
        val placement = movableComponentOf(component)
        val original = component.foreground
        assertTrue(original is UIResource, "the look and feel sets the label's foreground")
        var target by mutableStateOf(Color.BLACK)
        var styled by mutableStateOf(true)
        val style =
            SwingStyle<LabelStyleScope> {
                if (styled) animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(target) }
            }
        setContent { placement(SwingModifier.styleable(SwatchKind, style)) }

        mainClock.autoAdvance = false
        target = Color.WHITE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        assertTrue(
            component.foreground != Color.BLACK && component.foreground != Color.WHITE &&
                component.foreground !== original,
            "the animation runs",
        )

        styled = false
        mainClock.advanceTimeByFrame()
        assertTrue(component.foreground !== original, "the exit has not jumped to the original")
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        assertSame(original, component.foreground, "the exit ends on the original instance")
    }
}
