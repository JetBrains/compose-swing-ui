// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.TestTextNodeKind
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JTextField
import javax.swing.text.DefaultCaret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class CaretHistoryTest {
    @Test
    fun firstInstallationOnAnEqualFieldClearsItsSelection() = runComposeSwingTest {
        val declaredCaret = DefaultCaret()
        var declaredOnFirst by mutableStateOf(false)
        var declaredOnSecond by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { EqualTextField("abcdef") },
                modifier = SwingModifier.styleable(TestTextNodeKind) { if (declaredOnFirst) caret(declaredCaret) },
            )
            SwingNode(
                factory = { EqualTextField("abcdef") },
                modifier = SwingModifier.styleable(TestTextNodeKind) { if (declaredOnSecond) caret(declaredCaret) },
            )
        }
        val (first, second) = onAllNodesOfType<EqualTextField>().fetchAll()
        assertNotSame(first, second)
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        val originalCaret = first.caret

        declaredOnFirst = true
        awaitIdle()
        assertSame(declaredCaret, first.caret)

        declaredOnFirst = false
        awaitIdle()
        assertSame(originalCaret, first.caret)

        second.select(2, 5)
        assertEquals(2 to 5, second.selectionStart to second.selectionEnd)
        declaredOnSecond = true
        awaitIdle()

        assertSame(declaredCaret, second.caret)
        assertEquals(0 to 0, second.selectionStart to second.selectionEnd)
    }

    private data class EqualTextField(
        private val initialText: String,
    ) : JTextField(initialText)
}
