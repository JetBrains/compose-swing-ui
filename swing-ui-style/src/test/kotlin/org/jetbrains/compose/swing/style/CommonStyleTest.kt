/*
 * Copyright 2025 The Android Open Source Project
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
 * Adapted from androidx.compose.foundation.style.CommonStyleTest in AndroidX's foundation; see this module's
 * META-INF/NOTICE for the synced version.
 */

package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.animation.core.AnimationSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

class CommonStyleTest {
    @Test
    fun oneStyle() {
        val style = recordingStyle("A")

        assertEquals(listOf("A"), run(style))
        assertSame(style, SwingStyle(style))
    }

    @Test
    fun twoStyles() {
        val styleA = recordingStyle("A")
        val styleB = recordingStyle("B")
        val style = SwingStyle(styleA, styleB)

        assertEquals(listOf("A", "B"), run(style))
        assertEquals(style, styleA then styleB)
        assertNotEquals(SwingStyle, style)
        assertNotEquals(style, styleA)
        assertNotEquals(style, styleB then styleA)
    }

    @Test
    fun threeStyles() {
        val styleA = recordingStyle("A")
        val styleB = recordingStyle("B")
        val styleC = recordingStyle("C")
        val style = SwingStyle(styleA, styleB, styleC)

        assertEquals(listOf("A", "B", "C"), run(style))
        assertNotEquals(style, styleA then styleB)
        assertNotEquals(style, styleC then styleB then styleA)
    }

    @Test
    fun fourStyles() {
        val styleA = recordingStyle("A")
        val styleB = recordingStyle("B")
        val styleC = recordingStyle("C")
        val styleD = recordingStyle("D")
        val style = SwingStyle(styleA, styleB, styleC, styleD)

        assertEquals(listOf("A", "B", "C", "D"), run(style))
        assertNotEquals(style, styleA then styleB then styleC)
        assertNotEquals(style, styleD then styleC then styleB then styleA)
    }

    @Test
    fun empty() {
        val style = SwingStyle<RecordingScope>(SwingStyle, SwingStyle)

        assertEquals(emptyList(), run(style))
        assertSame(SwingStyle, style)
    }

    @Test
    fun emptyFirst() {
        val styleA = recordingStyle("A")
        val style = SwingStyle(styleA, SwingStyle)

        assertEquals(listOf("A"), run(style))
        assertSame(styleA, style)
    }

    @Test
    fun emptySecond() {
        val styleB = recordingStyle("B")
        val style = SwingStyle(SwingStyle, styleB)

        assertEquals(listOf("B"), run(style))
        assertSame(styleB, style)
    }

    private class RecordingScope : SwingStyleScope {
        val writes = mutableListOf<String>()

        override fun animate(
            toSpec: AnimationSpec<Float>,
            fromSpec: AnimationSpec<Float>,
            block: () -> Unit,
        ) = block()
    }

    private fun recordingStyle(name: String) = SwingStyle<RecordingScope> { writes += name }

    private fun run(style: SwingStyle<RecordingScope>): List<String> {
        val scope = RecordingScope()
        with(style) { scope.applyStyle() }
        return scope.writes
    }
}
