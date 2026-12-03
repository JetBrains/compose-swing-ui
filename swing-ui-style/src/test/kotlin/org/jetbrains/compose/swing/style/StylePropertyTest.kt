/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Adapted from androidx.compose.foundation.style.StylePropertyTest in AndroidX's foundation; see this module's
 * META-INF/NOTICE for the synced version.
 */

package org.jetbrains.compose.swing.style

import androidx.compose.runtime.mutableStateOf
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.awt.Dimension
import javax.swing.JLabel
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.milliseconds

class StylePropertyTest {
    @Test
    fun canCreateAndUseIntProperty() = runComposeSwingTest {
        provided(IntProperty, 10, 0, 10) { intValue() }
    }

    @Test
    fun canAnimateAnIntProperty() = runComposeSwingTest {
        val samples = animationSamples(IntProperty, 0, 100) { it.intValue() }
        assertEquals(0, samples.start)
        assertContains(1..<50, samples.early, "a value before halfway lies between the start and the middle")
        assertContains(51..<100, samples.late, "a value after halfway lies between the middle and the end")
        assertEquals(100, samples.end)
    }

    @Test
    fun canCreateAndUseLongProperty() = runComposeSwingTest {
        provided(LongProperty, 10L, 0L, 10L) { longValue() }
    }

    @Test
    fun canAnimateALongProperty() = runComposeSwingTest {
        val samples = animationSamples(LongProperty, 0L, 100L) { it.longValue() }
        assertEquals(0L, samples.start)
        assertContains(1L..<50L, samples.early, "a value before halfway lies between the start and the middle")
        assertContains(51L..<100L, samples.late, "a value after halfway lies between the middle and the end")
        assertEquals(100L, samples.end)
    }

    @Test
    fun canCreateAndUseFloatProperty() = runComposeSwingTest {
        provided(FloatProperty, 10f, 0f, 10f) { floatValue() }
    }

    @Test
    fun canAnimateAFloatProperty() = runComposeSwingTest {
        val samples = animationSamples(FloatProperty, 0f, 100f) { it.floatValue() }
        assertEquals(0f, samples.start)
        assertContains(1f..<50f, samples.early, "a value before halfway lies between the start and the middle")
        assertContains(51f..<100f, samples.late, "a value after halfway lies between the middle and the end")
        assertEquals(100f, samples.end)
    }

    @Test
    fun canAnimateAFloatWithDefaultLerp() = runComposeSwingTest {
        val samples = animationSamples(SteppedFloatProperty, 0f, 100f) { it.floatValue() }
        assertEquals(0f, samples.start)
        assertEquals(0f, samples.early, "before halfway the property keeps its old value")
        assertEquals(100f, samples.late, "past halfway the property switches to the target")
        assertEquals(100f, samples.end)
    }

    @Test
    fun canAnimateADpWithDefaultLerp() = runComposeSwingTest {
        val samples =
            animationSamples(SteppedDimensionProperty, Dimension(0, 0), Dimension(100, 100)) { it.dimensionValue() }
        assertEquals(Dimension(0, 0), samples.start)
        assertEquals(Dimension(0, 0), samples.early, "before halfway the property keeps its old value")
        assertEquals(Dimension(100, 100), samples.late, "past halfway the property switches to the target")
        assertEquals(Dimension(100, 100), samples.end)
    }

    @Test
    fun canCreateAndUseObjectProperty() = runComposeSwingTest {
        provided(ColorProperty, Color.BLUE, Color.RED, Color.BLUE) { colorValue() }
    }

    @Test
    fun canAnimateAnShapeProperty() = runComposeSwingTest {
        val samples = animationSamples(ColorProperty, Color.BLACK, Color.WHITE) { it.colorValue() }
        assertEquals(Color.BLACK, samples.start)
        assertNotEquals(Color.BLACK, samples.early, "a frame before halfway differs from the start")
        assertNotEquals(Color.WHITE, samples.early, "a frame before halfway differs from the end")
        assertEquals(Color.WHITE, samples.end)
    }
}

/** What a property showed before an animation, a third and two thirds of the way through it, and after it. */
private class AnimationSamples<V>(
    val start: V,
    val early: V,
    val late: V,
    val end: V,
)

private suspend fun <V> ComposeSwingTest.provided(
    property: SwingStyleProperty<V>,
    value: V,
    before: V,
    after: V,
    read: JLabel.() -> V,
) {
    val provide = mutableStateOf(false)
    setContent {
        Label("label", style = { if (provide.value) property.provide(value) })
    }
    val label = onNodeOfType<JLabel>()
    awaitIdle()
    label.assertProperty(before) { read() }
    provide.value = true
    awaitIdle()
    label.assertProperty(after) { read() }
}

private suspend fun <V> ComposeSwingTest.animationSamples(
    property: SwingStyleProperty<V>,
    from: V,
    to: V,
    read: (JLabel) -> V,
): AnimationSamples<V> {
    val target = mutableStateOf(from)
    setContent {
        Label(
            "label",
            style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { property.provide(target.value) } },
        )
    }
    val label = onNodeOfType<JLabel>()
    awaitIdle()
    val start = read(label.fetch())
    mainClock.autoAdvance = false
    target.value = to
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
    val early = read(label.fetch())
    mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
    val late = read(label.fetch())
    mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
    return AnimationSamples(start, early, late, read(label.fetch()))
}

private inline fun <reified V : Any> JLabel.client(
    name: String,
    default: V,
): V = (getClientProperty(name) as? V) ?: default

private fun JLabel.intValue(): Int = client("int", 0)

private fun JLabel.longValue(): Long = client("long", 0L)

private fun JLabel.floatValue(): Float = client("float", 0f)

private fun JLabel.dimensionValue(): Dimension = client("dimension", Dimension(0, 0))

private fun JLabel.colorValue(): Color = client("color", Color.RED)

private fun <V> clientDescriptor(
    name: String,
    read: (JLabel) -> V,
): ComponentPropertyDescriptor<JLabel, V> =
    ComponentPropertyDescriptor(name, read, { label, value -> label.putClientProperty(name, value) })

private val IntProperty =
    stylePropertyOf(
        clientDescriptor("int") { it.intValue() },
        interpolate = { a, b, t -> (a + (b - a) * t).roundToInt() },
    )

private val LongProperty =
    stylePropertyOf(
        clientDescriptor("long") { it.longValue() },
        interpolate = { a, b, t -> (a + (b - a) * t).roundToLong() },
    )

private val FloatProperty =
    stylePropertyOf(
        clientDescriptor("float") { it.floatValue() },
        interpolate = { a, b, t -> a + (b - a) * t },
    )

private val SteppedFloatProperty = stylePropertyOf(clientDescriptor("float") { it.floatValue() })

private val SteppedDimensionProperty = stylePropertyOf(clientDescriptor("dimension") { it.dimensionValue() })

private val ColorProperty =
    stylePropertyOf(
        clientDescriptor("color") { it.colorValue() },
        interpolate = { a, b, t -> interpolateColorFrame(a, b, t) },
    )
