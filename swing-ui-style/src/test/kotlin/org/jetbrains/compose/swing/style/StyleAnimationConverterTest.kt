// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** A declaration without an interpolation holds its value until the end, whatever the declaration it replaces did. */
class StyleAnimationConverterTest {
    @Test
    fun aDeclarationWithoutAnInterpolationDoesNotBorrowTheOutgoingDeclarationsOne() = runComposeSwingTest {
        var stepped by mutableStateOf(false)
        setContent {
            Label(
                "0",
                style = {
                    if (stepped) {
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) { SteppedLevel.provide(100) }
                    } else {
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) { SmoothLevel.provide(0) }
                    }
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        label.assertProperty("0", "the first declaration is written") { text }
        val shown = label.fetch().newValuesOf("text")

        mainClock.autoAdvance = false
        stepped = true
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty("0", "before halfway the property keeps its old value") { text }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty("100", "past halfway the property switches to the target") { text }
        assertEquals(listOf<Any?>("100"), shown, "the switch is written once, never the outgoing interpolation")
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty("100", "the end keeps the target") { text }
        assertEquals(listOf<Any?>("100"), shown, "nothing is written after the switch")
    }
}

private val LevelDescriptor =
    ComponentPropertyDescriptor<JLabel, Int>(
        name = "level",
        read = { it.text.toInt() },
        write = { label, value -> label.text = value.toString() },
    )

private val SmoothLevel =
    stylePropertyOf(LevelDescriptor, interpolate = { a, b, t -> (a + (b - a) * t).roundToInt() })

private val SteppedLevel = stylePropertyOf(LevelDescriptor)
