// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import javax.swing.DefaultListModel
import javax.swing.JLabel
import javax.swing.JList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Composable cell behavior of a list: the rows it renders, what its cell scope reflects, and the
 * renderer it falls back to when `itemContent` is taken away.
 */
class ListComposableCellTest {
    @Test
    fun recomposedRowContentUpdatesTheCell() = runComposeSwingTest {
        var items by mutableStateOf(listOf("draft"))
        setContent {
            ListBox(items = items) { item ->
                Label(item)
            }
        }

        val list = onNodeOfType<JList<String>>()
        list.assertProperty("draft", "the initial item should render") { renderCell(index = 0).firstLabelText() }

        // Changing the backing items recomposes the list and the cell rerenders the new value for that row.
        items = listOf("final")
        awaitIdle()
        list.assertProperty(
            "final",
            "changing the item should rerender the cell with the new content",
        ) { renderCell(index = 0).firstLabelText() }
    }

    @Test
    fun cellScopeReflectsSelectionForTheRenderedRow() = runComposeSwingTest {
        setContent {
            ListBox(items = listOf("x", "y")) { item ->
                Label(if (isSelected) "$item*" else item)
            }
        }

        onNodeOfType<JList<String>>()
            .assertProperty("y", "an unselected render should render the plain item") {
                renderCell(index = 1, isSelected = false).firstLabelText()
            }.assertProperty("y*", "a selected render should observe isSelected through the ListItemScope") {
                renderCell(index = 1, isSelected = true).firstLabelText()
            }
    }

    @Test
    fun composableCellsWorkInsideAScrollPane() = runComposeSwingTest {
        // A cell composition joins the enclosing composition, and the cell's own nodes belong to the
        // renderer rather than to the pane the list is installed in: they render the row, they do not
        // install themselves as the viewport's view. Selecting a row synchronously renders a cell during
        // the enclosing composition's apply pass, which is exactly when such leakage surfaces.
        setContent {
            ScrollPane {
                Viewport {
                    ListBox(
                        items = listOf("first", "second"),
                        state = rememberListState(initialSelectedIndices = setOf(0)),
                    ) { item ->
                        Panel { Label(item) }
                    }
                }
            }
        }

        onNodeOfType<JList<String>>().assertProperty(
            "second",
            "a composable cell inside a ScrollPane should realize its row content, not leak the viewport slot",
        ) { renderCell(index = 1).firstLabelText() }
    }

    @TestFactory
    fun itemContentTakenAwayRestoresTheListsOwnRenderer(): List<DynamicTest> = listOf(false, true).map { underModel ->
        dynamicTest(if (underModel) "under a model" else "under items") {
            runComposeSwingTest {
                val model = DefaultListModel<String>().apply { addAll(listOf("alpha", "beta")) }
                var composableCells by mutableStateOf(true)
                setContent {
                    val itemContent: (@Composable ListItemScope.(String) -> Unit)? =
                        if (composableCells) {
                            { item -> Panel { Label("<$item>") } }
                        } else {
                            null
                        }
                    if (underModel) {
                        ListBox(model = model, itemContent = itemContent)
                    } else {
                        ListBox(items = listOf("alpha", "beta"), itemContent = itemContent)
                    }
                }

                val list = onNodeOfType<JList<*>>().fetch<JList<String>>()
                val composedCell = list.renderCell(index = 0)
                assertFalse(composedCell is JLabel, "a composable cell renders what it composed, not a JLabel")
                assertEquals("<alpha>", composedCell.firstLabelText(), "the composable cell should render row 0")

                composableCells = false
                awaitIdle()
                assertNull(
                    list.cellRenderer as? ComposingListCellRenderer<*>,
                    "taking itemContent away must leave the list's own renderer, not a composing one",
                )
                val defaultCell = list.renderCell(index = 0)
                assertTrue(defaultCell is JLabel, "the restored renderer renders a JLabel")
                assertEquals("alpha", (defaultCell as JLabel).text, "the restored renderer renders toString")

                composableCells = true
                awaitIdle()
                assertEquals(
                    "<beta>",
                    list.renderCell(index = 1).firstLabelText(),
                    "declaring itemContent again should render the composable cell",
                )
            }
        }
    }
}
