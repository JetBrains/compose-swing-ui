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
 * Adapted from androidx.compose.foundation.style.StyleResolverNodeTest in AndroidX's foundation; see this module's
 * META-INF/NOTICE for the synced version.
 */

package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

internal class StyleResolverNodeTest {
    private val redStyle = SwingStyle<ContainerStyleScope> { background(Color.RED) }
    private val blueStyle = SwingStyle<ContainerStyleScope> { background(Color.BLUE) }

    @Test
    fun styleResolverElementCreateAndEquals() {
        val elementA1 = SwingModifier.styleable(redStyle)
        val elementA2 = SwingModifier.styleable(redStyle)
        val elementB = SwingModifier.styleable(blueStyle)

        assertEquals(elementA1, elementA2)
        assertEquals(elementA1.hashCode(), elementA2.hashCode())
        assertNotEquals(elementA1, elementB)
    }

    @Test
    fun styleResolverElementUpdateSetsStyleResolver() = runComposeSwingTest {
        var style by mutableStateOf(redStyle)
        setContent { Label("text", modifier = SwingModifier.styleable(style)) }
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }

        style = blueStyle
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
    }

    @Test
    fun unattachedNodeUpdateResolverBindsOnAttach() = runComposeSwingTest {
        val unstyled = JLabel().background
        var style by mutableStateOf(redStyle)
        var styled by mutableStateOf(true)
        // Updated before the component is attached, so only the updated style may reach it.
        style = blueStyle
        setContent {
            Label("text", modifier = if (styled) SwingModifier.styleable(style) else SwingModifier)
        }
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }

        styled = false
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(unstyled) { background }
    }
}
