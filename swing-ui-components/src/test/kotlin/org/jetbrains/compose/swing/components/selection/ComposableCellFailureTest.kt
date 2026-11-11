// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.DefaultListModel
import javax.swing.JList
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * What a composable cell body that throws costs. A cell is composed synchronously, inside the paint or
 * layout pass that asked for it, so the failure is reported to whoever rendered - and to nobody else. The
 * window goes on composing: the cell composition is a child of the window's recomposer, and a failure
 * carried into it would end recomposition for everything the window holds. The cell composition itself
 * stays usable.
 */
class ComposableCellFailureTest {
    @Test
    fun aCellBodyThatThrowsLeavesTheRestOfTheWindowComposing() = runComposeSwingTest {
        var caption by mutableStateOf("before")
        setContent {
            Label(caption)
            ListBox(items = listOf("alpha", "beta")) { item ->
                check(item != "boom") { "the cell body cannot render $item" }
                Label(item)
            }
        }

        val list = onNodeOfType<JList<*>>().fetch<JList<String>>()
        // A row the cell body cannot render. It is rendered directly because a row of the declared items
        // is rendered by every layout pass, this test's own setContent included.
        assertFailsWith<IllegalStateException> {
            list.cellRenderer.renderCell(value = "boom", index = 0, list = list)
        }

        caption = "after"
        awaitIdle()

        onNodeWithText("after").assertExists()
        // Rendered after the recomposer's own pass has run, so that pass still meets whatever the failed
        // render left published. Both rows: a cell frozen on its last render still holds one of them, and
        // the other tells it apart from a cell that recomposes.
        assertEquals(
            "beta",
            list.renderCell(index = 1).firstLabelText(),
            "a cell composition renders the next row it is rendered with",
        )
        assertEquals(
            "alpha",
            list.renderCell(index = 0).firstLabelText(),
            "the row the render that threw could not render renders again",
        )
    }

    @Test
    fun aCellComposedAfterUiUpdateNeverReadsTheRowRenderedBeforeIt() = runComposeSwingTest {
        val model = DefaultListModel<String>().apply { addAll(listOf("alpha", "beta", "gamma")) }
        val readRow = mockk<(Int) -> String>()
        every { readRow(any()) } answers { model.getElementAt(firstArg()) }
        setContent {
            ListBox(model = model) { _ ->
                Label(readRow(index))
            }
        }

        val list = onNodeOfType<JList<String>>().fetch<JList<String>>()
        list.renderCell(index = 2)
        model.removeRange(1, 2)
        clearMocks(readRow, answers = false)
        SwingUtilities.updateComponentTreeUI(root)

        assertEquals("alpha", list.renderCell(index = 0).firstLabelText(), "row 0 should render the one item left")
        verify(exactly = 0) { readRow(2) }
    }
}
