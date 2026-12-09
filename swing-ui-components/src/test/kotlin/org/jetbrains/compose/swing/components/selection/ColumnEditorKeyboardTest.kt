// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import org.jetbrains.compose.swing.ExclusiveWindowSystem
import org.jetbrains.compose.swing.assumeKeyboardFocusIsPossible
import org.jetbrains.compose.swing.assumeWindowBecomesFocused
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.performKeyPress
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.window.Window
import java.awt.Component
import java.awt.event.KeyEvent
import javax.swing.JFrame
import javax.swing.JTable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The keys that start and end an edit of a `ColumnEditor.Content` cell, as a `JTable` binds them. */
@ExclusiveWindowSystem
class ColumnEditorKeyboardTest {
    private val people = listOf(Person("Ada", 36), Person("Alan", 41))

    private suspend fun ComposeSwingTest.showFocusedTable(): SwingNodeInteraction<Component> {
        setContent {
            Window(onCloseRequest = {}, title = "Content editor keys") {
                Table(
                    rows = people,
                    columns = {
                        column("Run", value = { it.name }, editor = ColumnEditor.Content()) { row -> Label(row.name) }
                    },
                )
            }
        }
        val window = onWindowWithTitle("Content editor keys")
        assumeWindowBecomesFocused(window.fetch<JFrame>())
        window.awaitWindowSystemIdle()
        val node = window.onNode(SwingMatcher.isOfType<JTable>())
        val table = node.fetch<JTable>()
        table.requestFocusInWindow()
        waitUntil { table.isFocusOwner }
        return node
    }

    @Test
    fun f2StartsEditingTheLeadCell() {
        assumeKeyboardFocusIsPossible()
        runComposeSwingTest {
            val node = showFocusedTable()
            val table = node.fetch<JTable>()
            table.changeSelection(1, 0, false, false)
            node.performKeyPress(KeyEvent.VK_F2)

            assertTrue(table.isEditing, "F2 should start editing")
            assertEquals(1, table.editingRow, "the lead cell should be the one edited")
        }
    }

    @Test
    fun escapeEndsTheEdit() {
        assumeKeyboardFocusIsPossible()
        runComposeSwingTest {
            val node = showFocusedTable()
            val table = node.fetch<JTable>()
            assertTrue(table.editCellAt(0, 0))
            node.performKeyPress(KeyEvent.VK_ESCAPE)

            assertFalse(table.isEditing, "Escape should end the edit")
        }
    }

    @Test
    fun enterEndsTheEdit() {
        assumeKeyboardFocusIsPossible()
        runComposeSwingTest {
            val node = showFocusedTable()
            val table = node.fetch<JTable>()
            assertTrue(table.editCellAt(0, 0))
            node.performKeyPress(KeyEvent.VK_ENTER)

            assertFalse(table.isEditing, "Enter should end the edit")
        }
    }

    @Test
    fun tabEndsTheEdit() {
        assumeKeyboardFocusIsPossible()
        runComposeSwingTest {
            val node = showFocusedTable()
            val table = node.fetch<JTable>()
            assertTrue(table.editCellAt(0, 0))
            node.performKeyPress(KeyEvent.VK_TAB)

            assertFalse(table.isEditing, "Tab should end the edit")
        }
    }
}
