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
 * Adapted from androidx.compose.foundation.style.StyleCollectorTest in AndroidX's foundation; see this module's
 * META-INF/NOTICE for the synced version.
 */

package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JComponent
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class StyleCollectorTest {
    @Test
    fun canReadDefaultCustomProperty() = runComposeSwingTest {
        setContent { ProbeLeaf("probe", kind = PlainProbe) }
        onProbe("probe").assertProperty(PROBE_OWN_VALUE) { first }
    }

    @Test
    fun canReadSetCustomProperty() = runComposeSwingTest {
        setContent { Label("swatch", style = { background(Color.BLUE) }) }
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
    }

    @Test
    fun canSetCustomFloatProperty() = runComposeSwingTest {
        setContent { Box("box", style = { level(10f) }) }
        onBox("box").assertProperty(10f) { level }
    }

    @Test
    fun canSetCustomFloatPropertyWithState() = runComposeSwingTest {
        var pressed by mutableStateOf(true)
        setContent {
            Box(
                "box",
                style = {
                    level(10f)
                    if (pressed) level(100f)
                },
            )
        }
        onBox("box").assertProperty(100f) { level }

        pressed = false
        awaitIdle()
        onBox("box").assertProperty(10f) { level }
    }

    @Test
    fun canReadStyleState() = runComposeSwingTest {
        var pressed by mutableStateOf(true)
        setContent {
            Label(
                "swatch",
                style = {
                    background(Color.RED)
                    if (pressed) background(Color.BLUE)
                },
            )
        }
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }

        pressed = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }
    }

    @Test
    fun canAnimateAFloatProperty() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent { Box("box", style = { animatedLevel(pressed) }) }
        onBox("box").assertProperty(0f) { level }
        val shown = onBox("box").fetch().newValuesOf("level")

        mainClock.autoAdvance = false
        pressed = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        pressed = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)

        assertTrue(100f in shown, "the level reaches its target: $shown")
        assertEquals(0f, shown.last(), "the level returns to its start: $shown")
        assertTrue(
            shown.any { it != 0f && it != 100f },
            "the level goes through values between the endpoints: $shown",
        )
    }

    @Test
    fun canAnimateInterruptedProperty() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent { Box("box", style = { animatedLevel(pressed) }) }
        val shown = onBox("box").fetch().newValuesOf("level")

        mainClock.autoAdvance = false
        pressed = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        pressed = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)

        val levels = shown.map { it as Float }
        val peak = levels.indexOf(levels.max())
        assertTrue(levels[peak] < 100f, "the interrupted animation never reaches its target: $levels")
        assertTrue(
            levels.take(peak + 1).zipWithNext().all { (before, after) -> after >= before },
            "the levels rise up to the interruption: $levels",
        )
        assertTrue(
            levels.drop(peak).zipWithNext().all { (before, after) -> after <= before },
            "the levels fall after the interruption: $levels",
        )
        assertEquals(0f, levels.last(), "the levels end at their start: $levels")
    }

    @Test
    fun canAnimateAnExitProperty() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent { Box("box", style = { animatedLevel(pressed) }) }
        val shown = onBox("box").fetch().newValuesOf("level")

        mainClock.autoAdvance = false
        pressed = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        pressed = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)

        assertTrue(100f in shown, "the level reaches its target: $shown")
        val exitValues = shown.dropWhile { it != 100f }.dropWhile { it == 100f }
        assertEquals(0f, exitValues.last(), "the exit ends at the start value: $shown")
        assertTrue(
            exitValues.any { it != 0f && it != 100f },
            "the exit goes through values between the endpoints: $shown",
        )
    }

    @Test
    fun canAnimateBetweenColorAndBrush() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Label(
                "swatch",
                style = {
                    background(Color.BLUE)
                    if (pressed) animate(tween(RAMP_MILLIS)) { background(Color.RED) }
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.BLUE) { background }
        val shown = label.fetch().newValuesOf("background")

        mainClock.autoAdvance = false
        pressed = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        pressed = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)

        assertContains(shown, Color.RED, "the background reaches its target")
        assertEquals(Color.BLUE, shown.last(), "the background returns to its start: $shown")
        assertTrue(
            shown.any { it != Color.BLUE && it != Color.RED },
            "the background goes through colors between the endpoints: $shown",
        )
    }

    @Test
    fun canObserveColorChange() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Label(
                "swatch",
                style = {
                    background(Color.BLUE)
                    if (pressed) background(Color.RED)
                },
            )
        }
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }

        pressed = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }
    }

    @Test
    fun canObserveColorSet() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent { Label("swatch", style = { if (pressed) background(Color.RED) }) }

        pressed = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }
    }

    @Test
    fun changingAPropertyToSameValuesDoesNotReportChange() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Label(
                "swatch",
                style = {
                    background(Color.RED)
                    if (pressed) background(Color.RED)
                },
            )
        }
        val shown = onNodeOfType<JLabel>().fetch().newValuesOf("background")

        pressed = true
        awaitIdle()
        assertEquals(emptyList<Any?>(), shown, "the same color is not written again")
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }
    }

    @Test
    fun canObserveFloatChange() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Box(
                "box",
                style = {
                    level(10f)
                    if (pressed) level(100f)
                },
            )
        }
        onBox("box").assertProperty(10f) { level }

        pressed = true
        awaitIdle()
        onBox("box").assertProperty(100f) { level }
    }

    @Test
    fun canObserveFloatLocalChange() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Box(
                "box",
                style = {
                    inheritedLevel(10f)
                    if (pressed) inheritedLevel(100f)
                },
            )
        }
        onBox("box").assertProperty(10f) { inherited }

        pressed = true
        awaitIdle()
        onBox("box").assertProperty(100f) { inherited }
    }

    @Test
    fun canObserverFloatLocalUnprovided() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent { Box("box", style = { if (pressed) inheritedLevel(100f) }) }
        onBox("box").assertProperty(0f) { inherited }

        pressed = true
        awaitIdle()
        onBox("box").assertProperty(100f) { inherited }
    }

    @Test
    fun canObserveParentFloatLocal() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Box(
                "parent",
                style = {
                    inheritedLevel(10f)
                    if (pressed) inheritedLevel(100f)
                },
            ) {
                Box("child")
            }
        }
        onBox("child").assertProperty(10f) { inherited }

        pressed = true
        awaitIdle()
        onBox("child").assertProperty(100f) { inherited }
    }

    @Test
    fun canObserveParentFloatLocalUnprovided() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Box("parent", style = { if (pressed) inheritedLevel(100f) }) {
                Box("child")
            }
        }
        onBox("child").assertProperty(0f) { inherited }

        pressed = true
        awaitIdle()
        onBox("child").assertProperty(100f) { inherited }
    }

    @Test
    fun canUpdateLocal() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Box(
                "parent",
                style = {
                    inheritedLevel(10f)
                    if (pressed) inheritedLevel(100f)
                },
            ) {
                Box("child")
            }
        }
        onBox("child").assertProperty(10f) { inherited }

        pressed = true
        awaitIdle()
        onBox("child").assertProperty(100f) { inherited }

        pressed = false
        awaitIdle()
        onBox("child").assertProperty(10f) { inherited }
    }

    @Test
    fun canUnprovideLocal() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Box("parent", style = { if (pressed) inheritedLevel(100f) }) {
                Box("child")
            }
        }
        onBox("child").assertProperty(0f) { inherited }

        pressed = true
        awaitIdle()
        onBox("child").assertProperty(100f) { inherited }

        pressed = false
        awaitIdle()
        onBox("child").assertProperty(0f) { inherited }
    }

    @Test
    fun canProvideNestedStyle() = runComposeSwingTest {
        setContent {
            Box(
                "parent",
                style = {
                    level(100f)
                    provideNestedStyle(CustomNestedKey) { level(10f) }
                },
            ) {
                Box("child", style = { applyNestedStyle(CustomNestedKey) })
            }
        }
        onBox("parent").assertProperty(100f) { level }
        onBox("child").assertProperty(10f) { level }
    }

    @Test
    fun canObserveChangesInParentNestedStyle() = runComposeSwingTest {
        var pressed by mutableStateOf(false)
        setContent {
            Box(
                "stateInNested",
                style = {
                    level(10f)
                    provideNestedStyle(CustomNestedKey) { if (pressed) level(100f) }
                },
            ) {
                Box("nestedChild", style = { applyNestedStyle(CustomNestedKey) })
            }
            Box(
                "conditionalNested",
                style = {
                    level(100f)
                    if (pressed) provideNestedStyle(CustomNestedKey) { level(10f) }
                },
            ) {
                Box("conditionalChild", style = { applyNestedStyle(CustomNestedKey) })
            }
        }
        onBox("nestedChild").assertProperty(0f) { level }
        onBox("conditionalChild").assertProperty(0f) { level }

        pressed = true
        awaitIdle()
        onBox("nestedChild").assertProperty(100f) { level }
        onBox("conditionalChild").assertProperty(10f) { level }
    }
}

private val CustomNestedKey = NestedStyleKey<ContainerStyleScope>("custom")

private class FloatBox : JComponent() {
    var level = 0f
        set(value) {
            val old = field
            field = value
            firePropertyChange("level", old, value)
        }

    var inherited = 0f
        set(value) {
            val old = field
            field = value
            firePropertyChange("inherited", old, value)
        }
}

private val LevelProperty =
    stylePropertyOf(
        ComponentPropertyDescriptor<FloatBox, Float>("level", { it.level }, { box, value -> box.level = value }),
        ::lerpFloat,
    )

private val InheritedLevelLocal =
    styleLocalOf(
        ComponentPropertyDescriptor<FloatBox, Float>(
            "inherited",
            { it.inherited },
            { box, value -> box.inherited = value },
        ),
        ::lerpFloat,
    )

private fun lerpFloat(
    start: Float,
    stop: Float,
    fraction: Float,
): Float = start + (stop - start) * fraction

private fun ComponentStyleScope.level(value: Float) = LevelProperty.provide(value)

private fun ComponentStyleScope.inheritedLevel(value: Float) = InheritedLevelLocal.provide(value)

private fun ComponentStyleScope.animatedLevel(pressed: Boolean) {
    level(0f)
    if (pressed) animate(tween(RAMP_MILLIS)) { level(100f) }
}

@Composable
private fun Box(
    name: String,
    style: SwingStyle<ContainerStyleScope> = SwingStyle,
    content: @Composable () -> Unit = {},
) {
    SwingNode(
        factory = { FloatBox() },
        modifier = SwingModifier.styleable(style),
        update = { set(name) { this.name = it } },
    ) { content() }
}

private fun ComposeSwingTest.onBox(name: String) = onNodeWithName(name).assertIsOfType<FloatBox>()
