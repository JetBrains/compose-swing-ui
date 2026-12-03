// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JComponent
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** An exit animates toward the value the component keeps once the style stops writing the property. */
class StyleAnimationExitFallbackTest {
    @Test
    fun aPropertyThatRestoresNothingKeepsItsValueWithoutExitFrames() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        setContent { Dial(styled, KeptDial, SwingModifier) }
        val dial = onNodeOfType<DialComponent>()
        dial.assertProperty(FULL, "the first resolve writes at once") { kept }
        val changes = dial.fetch().newValuesOf("kept")

        mainClock.autoAdvance = false
        styled = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        dial.assertProperty(FULL, "no exit runs for a property the component keeps") { kept }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        dial.assertProperty(FULL) { kept }
        assertTrue(changes.isEmpty(), "nothing is written after the style left: $changes")
    }

    @Test
    fun aRestoringPropertyStillAnimatesBackToItsOriginal() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        setContent { Dial(styled, RestoredDial, SwingModifier) }
        val dial = onNodeOfType<DialComponent>()
        dial.assertProperty(FULL, "the first resolve writes at once") { restored }
        val changes = dial.fetch().newValuesOf("restored")

        mainClock.autoAdvance = false
        styled = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        dial.assertProperty(true, "the exit is under way") { restored in 1 until FULL }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        dial.assertProperty(0, "the exit ends on the original") { restored }
        assertTrue(changes.size > 1, "the exit goes through frames: $changes")
    }

    @Test
    fun anEarlierContributorsValueIsTheExitTarget() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        setContent { Dial(styled, RestoredDial, SwingModifier.property(RestoredDialDescriptor, EARLIER)) }
        val dial = onNodeOfType<DialComponent>()
        dial.assertProperty(FULL, "the style overrides the earlier contribution") { restored }

        mainClock.autoAdvance = false
        styled = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        dial.assertProperty(true, "the exit heads for the earlier value") { restored in (EARLIER + 1) until FULL }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        dial.assertProperty(EARLIER, "the exit ends on the earlier contribution") { restored }
    }
}

private const val FULL = 50
private const val EARLIER = 7

private interface DialScope : ComponentStyleScope

private val DialKind =
    SwingStyleKind<DialScope, Unit>({ base, _ -> object : DialScope, ComponentStyleScope by base {} })

private class DialComponent : JComponent() {
    var kept: Int = 0
        set(value) {
            val old = field
            field = value
            firePropertyChange("kept", old, value)
        }

    var restored: Int = 0
        set(value) {
            val old = field
            field = value
            firePropertyChange("restored", old, value)
        }
}

private val KeptDialDescriptor =
    ComponentPropertyDescriptor<DialComponent, Int>(
        "kept",
        read = { it.kept },
        write = { dial, value -> dial.kept = value },
        restores = RestorePolicy.None,
    )

private val RestoredDialDescriptor =
    ComponentPropertyDescriptor<DialComponent, Int>(
        "restored",
        read = { it.restored },
        write = { dial, value -> dial.restored = value },
    )

private val Linear: (Int, Int, Float) -> Int = { a, b, t -> (a + (b - a) * t).roundToInt() }

private val KeptDial = stylePropertyOf(KeptDialDescriptor, interpolate = Linear)

private val RestoredDial = stylePropertyOf(RestoredDialDescriptor, interpolate = Linear)

@Composable
private fun Dial(
    styled: Boolean,
    property: SwingStyleProperty<Int>,
    modifier: SwingModifier,
) {
    val style =
        SwingStyle<DialScope> {
            if (styled) animate(tween(RAMP_MILLIS, easing = LinearEasing)) { property.provide(FULL) }
        }
    SwingNode(factory = { DialComponent() }, modifier = modifier.styleable(DialKind, style))
}
