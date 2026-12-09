// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.withLookAndFeelDefault
import java.awt.Color
import java.awt.Font
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JTable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A `ColumnEditor.Content` column runs composable content live in the cell Swing edits: the table adds and
 * removes the component the content composes, and a stop or cancel ends the edit and writes nothing.
 */
class ColumnEditorContentTest {
    private val people = listOf(Person("Ada", 36), Person("Alan", 41))

    @Test
    fun aContentEditorRunsTheContentLiveAndItsStopEndsTheEditWritingNothing() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Run", value = { it.name }, editor = ColumnEditor.Content()) { row ->
                        Button(row.name, onClick = {})
                    }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertTrue(table.editCellAt(1, 0), "a Content cell should start editing on any event")
        val button = assertIs<JButton>(table.editorComponent, "the content should run live in the cell")
        assertSame(table, button.parent, "the table should hold the live component")
        assertEquals("Alan", button.text, "the content should run over the edited row")

        assertTrue(table.cellEditor.stopCellEditing(), "a stop should end the edit")
        assertFalse(table.isEditing, "the edit should be over")
        assertNull(button.parent, "the table should take the live component off")
        assertEquals("Alan", table.getValueAt(1, 0), "a stop should write nothing")
    }

    @Test
    fun aContentEditorWithItsOwnContentNeedsNoCellContent() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = {
                    column(
                        "Name",
                        value = { it.name },
                        editor =
                            ColumnEditor.Content { row ->
                                Label("live ${row.name}")
                            },
                    )
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertTrue(table.editCellAt(0, 0), "the column should edit")
        assertEquals("live Ada", assertIs<JLabel>(table.editorComponent).text)
        assertEquals(
            "Ada",
            table.renderCell(0, 0).firstLabelText(),
            "the cell should paint through the table's own renderer",
        )
    }

    @Test
    fun aContentEditorWithItsOwnContentRunsItOverTheCellContent() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = {
                    column(
                        "Name",
                        value = { it.name },
                        editor =
                            ColumnEditor.Content { row ->
                                Label("picker ${row.name}")
                            },
                    ) { row ->
                        Label("chip ${row.name}")
                    }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertEquals("chip Ada", table.renderCell(0, 0).firstLabelText(), "the painted cell should be the cell content")
        assertTrue(table.editCellAt(0, 0))
        assertEquals("picker Ada", assertIs<JLabel>(table.editorComponent).text, "the live cell should be the editor's")
    }

    @Test
    fun aPerRowPredicateNarrowsALiveEditorToTheRowsItAdmits() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = {
                    column(
                        "Run",
                        value = { it.name },
                        editor = ColumnEditor.Content(isCellEditable = { row, _ -> row.age > 40 }),
                    ) { row -> Label(row.name) }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertFalse(table.editCellAt(0, 0), "the younger row should stay a picture")
        assertTrue(table.editCellAt(1, 0), "the older row should edit")
    }

    @Test
    fun theColumnsLiveEditorIsReusedAcrossEditsAndTakesTheComponentOffTheTable() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Run", value = { it.name }, editor = ColumnEditor.Content()) { row -> Label(row.name) }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        val editor =
            assertNotNull(table.columnModel.getColumn(0).cellEditor, "a Content column should carry its editor")
        assertTrue(table.editCellAt(0, 0))
        val first = table.editorComponent
        assertTrue(table.editCellAt(1, 0))
        assertSame(editor, table.cellEditor, "the same editor should serve every edit of the column")
        assertNull(first.parent, "the previous edit's component should be off the table")
        assertEquals("Alan", assertIs<JLabel>(table.editorComponent).text)
    }

    @Test
    fun aDefaultEditorLeavesTheEditingToSwing() = runComposeSwingTest {
        setContent {
            Table(rows = people, columns = {
                column(
                    "Name",
                    value = { it.name },
                    editor =
                        ColumnEditor.Default {
                            _,
                            _,
                            _,
                            ->
                        },
                )
            })
        }

        val table = onNodeOfType<JTable>().fetch()
        assertNull(table.columnModel.getColumn(0).cellEditor, "the table should edit through its own editor by class")
    }

    @Test
    fun eachEditStartsTheContentAfresh() = runComposeSwingTest {
        var starts = 0
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Run", value = { it.name }, editor = ColumnEditor.Content()) {
                        Label(remember { "start ${++starts}" })
                    }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        val seen =
            listOf(0, 1, 1).map { row ->
                table.editCellAt(row, 0)
                assertIs<JLabel>(table.editorComponent).text.also { table.cellEditor.stopCellEditing() }
            }

        assertEquals(
            listOf("start 1", "start 2", "start 3"),
            seen,
            "nothing remembered should carry over to the next edit",
        )
    }

    @Test
    fun isEditingIsTrueOnlyInTheLiveCell() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Run", value = { it.name }, editor = ColumnEditor.Content()) { row ->
                        Label(if (isEditing) "live ${row.name}" else "painted ${row.name}")
                    }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertEquals("painted Ada", table.renderCell(0, 0).firstLabelText(), "a painted cell is not editing")
        assertTrue(table.editCellAt(0, 0))
        assertEquals("live Ada", assertIs<JLabel>(table.editorComponent).text, "the live cell is editing")
        assertEquals("painted Ada", table.renderCell(0, 0).firstLabelText(), "the stamp stays a painted cell")
    }

    @Test
    fun aReplacedContentRunsInTheNextEdit() = runComposeSwingTest {
        var content by mutableStateOf<@Composable TableCellScope.(Person) -> Unit>({ Label("first ${it.name}") })
        setContent {
            Table(
                rows = people,
                columns = { column("Run", value = { it.name }, editor = ColumnEditor.Content(content = content)) },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertTrue(table.editCellAt(0, 0))
        assertEquals("first Ada", assertIs<JLabel>(table.editorComponent).text)
        table.removeEditor()

        content = { Label("second ${it.name}") }
        awaitIdle()
        assertTrue(table.editCellAt(0, 0))
        assertEquals("second Ada", assertIs<JLabel>(table.editorComponent).text, "the replaced content runs live")
    }

    @Test
    fun aReplacedPredicateDecidesWhichRowsEdit() = runComposeSwingTest {
        var admits by mutableStateOf<(Person, Int) -> Boolean>({ _, _ -> false })
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Run", value = { it.name }, editor = ColumnEditor.Content(admits)) { Label(it.name) }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertFalse(table.editCellAt(0, 0), "the declared predicate refuses the row")

        admits = { _, _ -> true }
        awaitIdle()
        assertTrue(table.editCellAt(0, 0), "the replaced predicate admits it")
    }

    @Test
    fun theLiveCellsScopeIsItsRowsState() = runComposeSwingTest {
        var seen: LiveCell? = null
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Run", value = { it.name }, editor = ColumnEditor.Content()) { row ->
                        if (isEditing) seen = LiveCell(isSelected, hasFocus)
                        Label(row.name)
                    }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        table.background = Color.YELLOW
        table.foreground = Color.ORANGE
        table.selectionBackground = Color.MAGENTA
        table.selectionForeground = Color.CYAN
        assertTrue(table.editCellAt(0, 0))
        assertEquals(
            LiveCell(isSelected = false, hasFocus = true),
            seen,
            "an unselected row stays unselected in the editor",
        )

        table.removeEditor()
        table.setRowSelectionInterval(1, 1)
        assertTrue(table.editCellAt(1, 0))
        assertEquals(
            LiveCell(isSelected = true, hasFocus = true),
            seen,
            "a selected row stays selected in the editor",
        )
    }

    @Test
    fun theEditingCellsComponentIsTheTablesAccessibleChild() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = {
                    column(
                        "Run",
                        value = { it.name },
                        editor = ColumnEditor.Content(),
                    ) { row -> Button(row.name, onClick = {}) }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertTrue(table.editCellAt(1, 0))
        assertIs<JButton>(table.editorComponent, "the content should run live in the cell")
        assertSame<Any?>(
            table.editorComponent,
            table.accessibleContext.getAccessibleChild(1),
            "the editor's component should stand for the cell it edits",
        )
    }

    @Test
    fun aLookAndFeelChangeComposesTheNextEditAfresh() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Run", value = { it.name }, editor = ColumnEditor.Content()) { row -> Label(row.name) }
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertTrue(table.editCellAt(0, 0))
        val before = table.editorComponent
        table.cellEditor.stopCellEditing()
        val freshFont = Font(Font.DIALOG, Font.ITALIC, 23)
        withLookAndFeelDefault("Label.font", freshFont) {
            table.updateUI()
            assertTrue(table.editCellAt(0, 0))
            assertNotSame(before, table.editorComponent, "the editor should compose under the new UI delegate")
            assertEquals(freshFont, table.editorComponent.font)
        }
    }
}

private data class LiveCell(
    val isSelected: Boolean,
    val hasFocus: Boolean,
)
