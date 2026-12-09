// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import javax.swing.JTable
import kotlin.test.Test
import kotlin.test.assertTrue

/** What becomes of an edit a composable cell's editor has open when the rows under it change. */
class TableContentEditorInFlightTest {
    @Test
    fun aRowRewrittenUnderAContentEditorEndsTheEdit() = runComposeSwingTest {
        var rows by mutableStateOf(listOf(Person("Ada", 36), Person("Alan", 41)))
        setContent {
            Table(
                rows = rows,
                columns = {
                    column("Name", value = { it.name }, editor = ColumnEditor.Content()) { Label(it.name) }
                },
            )
        }

        val table = onNodeOfType<JTable>()
        assertTrue(table.fetch().editCellAt(1, 0), "the second row's cell should open for editing")

        rows = listOf(Person("Ada", 36), Person("Grace", 45))
        awaitIdle()

        table.assertProperty(false, "the edit should end with the row it was opened on") { isEditing }
    }

    @Test
    fun aChangeElsewhereLeavesAContentEditorsEditStanding() = runComposeSwingTest {
        var rows by mutableStateOf(listOf(Person("Ada", 36), Person("Alan", 41)))
        setContent {
            Table(
                rows = rows,
                columns = {
                    column("Name", value = { it.name }, editor = ColumnEditor.Content()) {
                        Label(if (isEditing) "live ${it.name}" else it.name)
                    }
                },
            )
        }

        val table = onNodeOfType<JTable>()
        assertTrue(table.fetch().editCellAt(1, 0), "the second row's cell should open for editing")

        rows = listOf(Person("Grace", 45), Person("Alan", 41))
        awaitIdle()

        table.assertProperty(true, "an edit on a row that did not change should stand") { isEditing }
        onNodeOfType<JLabel>().assertTextEquals("live Alan")
    }

    @Test
    fun aRowArrivingAboveAContentEditorCarriesTheEditAlong() = runComposeSwingTest {
        var rows by mutableStateOf(listOf(Person("Ada", 36), Person("Alan", 41)))
        setContent {
            Table(
                rows = rows,
                columns = {
                    column("Name", value = { it.name }, editor = ColumnEditor.Content()) {
                        Label(if (isEditing) "live ${it.name}:$rowIndex" else it.name)
                    }
                },
            )
        }

        val table = onNodeOfType<JTable>()
        assertTrue(table.fetch().editCellAt(1, 0), "the second row's cell should open for editing")

        rows = listOf(Person("Grace", 45), Person("Ada", 36), Person("Alan", 41))
        awaitIdle()

        table.assertProperty(true, "an edit on a row that only moved should stand") { isEditing }
        table.assertProperty(2, "on the row it was opened on, where the insert left it") { editingRow }
        onNodeOfType<JLabel>().assertTextEquals("live Alan:2")
    }

    @Test
    fun switchingTheEditorsKindEndsTheEditTheOldKindHolds() = runComposeSwingTest {
        var live by mutableStateOf(true)
        setContent {
            Table(
                rows = listOf(Person("Ada", 36), Person("Alan", 41)),
                columns = {
                    column(
                        "Name",
                        value = { it.name },
                        editor =
                            if (live) {
                                ColumnEditor.Content { Label(it.name) }
                            } else {
                                ColumnEditor.Default { _, _, _ -> }
                            },
                    )
                },
            )
        }

        val table = onNodeOfType<JTable>()
        assertTrue(table.fetch().editCellAt(0, 0), "the content editor should open the cell")

        live = false
        awaitIdle()
        table.assertProperty(false, "the content editor's edit should end with the editor") { isEditing }

        assertTrue(table.fetch().editCellAt(0, 0), "the default editor should open the cell")
        live = true
        awaitIdle()
        table.assertProperty(false, "the default editor's edit should end with the editor") { isEditing }
    }
}
