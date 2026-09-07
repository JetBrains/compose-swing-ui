// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextRangeTest {
    @Test
    fun negativeStartIsRefused() {
        val failure = assertFailsWith<IllegalArgumentException> { TextRange(-3, 2) }
        assertEquals("start and end cannot be negative. [start: -3, end: 2]", failure.message)
    }

    @Test
    fun negativeEndIsRefused() {
        val failure = assertFailsWith<IllegalArgumentException> { TextRange(2, -1) }
        assertEquals("start and end cannot be negative. [start: 2, end: -1]", failure.message)
    }

    @Test
    fun negativeCollapsedRangeIsRefused() {
        val failure = assertFailsWith<IllegalArgumentException> { TextRange(-1, -1) }
        assertEquals("start and end cannot be negative. [start: -1, end: -1]", failure.message)
    }

    @Test
    fun zeroAndPositiveOffsetsAreKept() {
        val collapsed = TextRange(0, 0)
        assertEquals(0, collapsed.start)
        assertEquals(0, collapsed.end)
        val reversed = TextRange(5, 2)
        assertEquals(5, reversed.start)
        assertEquals(2, reversed.end)
        val reversedToDocumentStart = TextRange(5, 0)
        assertEquals(5, reversedToDocumentStart.start)
        assertEquals(0, reversedToDocumentStart.end)
    }

    @Test
    fun aRangeReportsWhetherItIsCollapsedOrReversed() {
        assertTrue(TextRange(3, 3).collapsed)
        assertFalse(TextRange(3, 3).reversed)
        assertFalse(TextRange(5, 2).collapsed)
        assertTrue(TextRange(5, 2).reversed)
        assertFalse(TextRange(2, 5).collapsed)
        assertFalse(TextRange(2, 5).reversed)
    }
}
