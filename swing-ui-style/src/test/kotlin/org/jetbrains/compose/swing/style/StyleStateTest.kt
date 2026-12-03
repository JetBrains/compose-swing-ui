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
 * Adapted from androidx.compose.foundation.style.StyleStateTest in AndroidX's foundation; see this module's
 * META-INF/NOTICE for the synced version.
 */

package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

class StyleStateTest {
    @Test
    fun predefinedDefaults() = runComposeSwingTest {
        setContent { Label("label") }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true) { isEnabled }
        label.assertProperty(true) { isFocusable }
    }

    @Test
    fun predefinedStatesSet() = runComposeSwingTest {
        setContent {
            Label(
                "label",
                style = {
                    enabled(false)
                    focusable(false)
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(false) { isEnabled }
        label.assertProperty(false) { isFocusable }
    }

    @Test
    fun predefinedStatesPartialSet() = runComposeSwingTest {
        setContent { Label("label", style = { focusable(false) }) }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true) { isEnabled }
        label.assertProperty(false) { isFocusable }
    }

    @Test
    fun observePredefinedRead() = runComposeSwingTest {
        val disabled = mutableStateOf(false)
        setContent { Label("label", style = { enabled(!disabled.value) }) }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true) { isEnabled }

        disabled.value = true
        awaitIdle()
        label.assertProperty(false) { isEnabled }
    }

    @Test
    fun observePredefinedWritten() = runComposeSwingTest {
        val disabled = mutableStateOf(false)
        var compositions = 0
        setContent {
            SideEffect { compositions++ }
            Label("label", style = { enabled(!disabled.value) })
        }
        val composed = compositions
        val label = onNodeOfType<JLabel>()

        disabled.value = true
        awaitIdle()
        label.assertProperty(false) { isEnabled }
        assertEquals(composed, compositions)
    }

    @Test
    fun observePredefinedChanged() = runComposeSwingTest {
        val disabled = mutableStateOf(false)
        var resolves = 0
        var compositions = 0
        setContent {
            SideEffect { compositions++ }
            Label(
                "label",
                style = {
                    resolves++
                    enabled(!disabled.value)
                },
            )
        }
        val composed = compositions
        val resolved = resolves

        disabled.value = true
        awaitIdle()
        assertEquals(resolved + 1, resolves)
        assertEquals(composed, compositions)
    }

    @Test
    fun observePredefinedUnchanged() = runComposeSwingTest {
        val disabled = mutableStateOf(false)
        var resolves = 0
        setContent {
            Label(
                "label",
                style = {
                    resolves++
                    enabled(!disabled.value)
                },
            )
        }
        val resolved = resolves

        disabled.value = false
        awaitIdle()
        assertEquals(resolved, resolves)
        onNodeOfType<JLabel>().assertProperty(true) { isEnabled }
    }

    @Test
    fun observePredefinedReadAndWriteMatchesChanged() = runComposeSwingTest {
        val disabled = mutableStateOf(false)
        var resolves = 0
        setContent {
            Label(
                "label",
                style = {
                    resolves++
                    enabled(!disabled.value)
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        val resolved = resolves
        label.assertProperty(true) { isEnabled }

        disabled.value = true
        awaitIdle()
        label.assertProperty(false) { isEnabled }
        assertEquals(resolved + 1, resolves)
    }

    @Test
    fun customStateSet() = runComposeSwingTest {
        val count = mutableIntStateOf(10)
        setContent { CountLabel(count, SwingStyle<CountScope> { focusable(this.count == 10) }) }
        onNodeOfType<JLabel>().assertProperty(true) { isFocusable }
    }

    @Test
    fun observeCustomStateRead() = runComposeSwingTest {
        val count = mutableIntStateOf(0)
        setContent { CountLabel(count, SwingStyle<CountScope> { focusable(this.count == 0) }) }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true) { isFocusable }

        count.intValue++
        awaitIdle()
        label.assertProperty(false) { isFocusable }
    }

    @Test
    fun observeCustomStateWritten() = runComposeSwingTest {
        val count = mutableIntStateOf(0)
        var compositions = 0
        setContent {
            SideEffect { compositions++ }
            CountLabel(count, SwingStyle<CountScope> { enabled(this.count == 0) })
        }
        val composed = compositions

        count.intValue++
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(false) { isEnabled }
        assertEquals(composed, compositions)
    }

    @Test
    fun observeCustomStateChanged() = runComposeSwingTest {
        val count = mutableIntStateOf(0)
        var resolves = 0
        var compositions = 0
        setContent {
            SideEffect { compositions++ }
            CountLabel(
                count,
                SwingStyle<CountScope> {
                    resolves++
                    enabled(this.count == 0)
                },
            )
        }
        val composed = compositions
        val resolved = resolves

        count.intValue = 100
        awaitIdle()
        assertEquals(resolved + 1, resolves)
        assertEquals(composed, compositions)
    }

    @Test
    fun observeCustomReadAndWriteMatchesChanged() = runComposeSwingTest {
        val count = mutableIntStateOf(0)
        var resolves = 0
        setContent {
            CountLabel(
                count,
                SwingStyle<CountScope> {
                    resolves++
                    enabled(this.count == 0)
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        val resolved = resolves
        label.assertProperty(true) { isEnabled }

        count.intValue = 10
        awaitIdle()
        label.assertProperty(false) { isEnabled }
        assertEquals(resolved + 1, resolves)
    }
}

private interface CountScope : ComponentStyleScope {
    val count: Int
}

private val CountKind =
    SwingStyleKind<CountScope, State<Int>>({ base, state ->
        object : CountScope, ComponentStyleScope by base {
            override val count: Int get() = state.value
        }
    })

@Composable
private fun CountLabel(
    count: State<Int>,
    style: SwingStyle<CountScope>,
) {
    SwingNode(
        factory = { JLabel() },
        modifier = SwingModifier.styleable(CountKind, count, style),
    )
}
