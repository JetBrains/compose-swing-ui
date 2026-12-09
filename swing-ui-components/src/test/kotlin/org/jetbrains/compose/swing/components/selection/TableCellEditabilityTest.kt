// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.RowSorter.SortKey
import javax.swing.SortOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Which cells of a column can be edited in place: every cell of a column that declares an editor, narrowed
 * to the rows the editor's `isCellEditable` admits - which answers for every row of the column while it is
 * declared. A column without an editor edits nothing.
 *
 * The rows a predicate is asked about are the ones the table was declared with, whatever order they are
 * drawn in, and an edit committed on a cell it admits reaches `onValueChange` like any other.
 */
class TableCellEditabilityTest {
    private val people = listOf(Person("Ada", 36), Person("Alan", 41))

    @Test
    fun onlyAColumnWithAnEditorStartsAnEditorAndItsEditArrivesInTheColumnsClass() = runComposeSwingTest {
        val edits = mutableListOf<Any?>()
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Name", value = { it.name })
                    column("Age", value = { it.age }, editor = ColumnEditor.Default { _, _, age -> edits += age })
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch<JTable>()
        assertFalse(table.editCellAt(0, 0), "a column without an editor should not start one")
        assertTrue(table.editCellAt(0, 1), "a column with an editor should start one")
        assertIs<JTextField>(table.editorComponent).text = "37"
        table.cellEditor.stopCellEditing()

        val age = edits.single()
        assertIs<Int>(age, "the edit should arrive as the column's class")
        assertEquals(37, age)
    }

    @Test
    fun aColumnDeclaredWithAPrimitiveClassEditsAsItsBoxedClass() = runComposeSwingTest {
        val edits = mutableListOf<Int?>()
        setContent {
            Table(
                rows = people,
                columns = {
                    column(
                        "Age",
                        value = { it.age },
                        columnClass = Int::class.java,
                        editor = ColumnEditor.Default { _, _, age -> edits += age },
                    )
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch()
        assertTrue(table.editCellAt(0, 0), "Int::class.java should declare a column Swing's number editor edits")
        assertIs<JTextField>(table.editorComponent).text = "37"
        table.cellEditor.stopCellEditing()

        assertEquals(listOf<Int?>(37), edits)
    }

    @Test
    fun aPerRowPredicateNarrowsEditingToTheRowsItAdmits() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Name", value = { it.name })
                    column(
                        "Age",
                        value = { it.age },
                        editor = ColumnEditor.Default(isCellEditable = { row, _ -> row.age > 40 }) { _, _, _ -> },
                    )
                },
            )
        }

        val table = onNodeOfType<JTable>()
        table.assertProperty(
            false,
            "the predicate should keep the younger row's cell read-only",
        ) { isCellEditable(0, 1) }
        table.assertProperty(true, "and make the older row's cell editable") { isCellEditable(1, 1) }
        table.assertProperty(false, "a column without an editor stays read-only") { isCellEditable(1, 0) }
    }

    @Test
    fun togglingTheEditorTurnsEditingOffAndOn() = runComposeSwingTest {
        var editable by mutableStateOf(false)
        val editor = ColumnEditor.Default<Person, Int> { _, _, _ -> }
        setContent {
            Table(
                rows = people,
                columns = { column("Age", value = { it.age }, editor = if (editable) editor else null) },
            )
        }

        val table = onNodeOfType<JTable>().fetch<JTable>()
        assertFalse(table.editCellAt(0, 0), "the column starts read-only")

        editable = true
        awaitIdle()
        assertTrue(table.editCellAt(0, 0), "declaring an editor should make the column editable")
        table.cellEditor.cancelCellEditing()

        editable = false
        awaitIdle()
        assertFalse(table.editCellAt(0, 0), "taking the editor away should make it read-only again")
    }

    @Test
    fun aPredicateIsAskedAboutTheRowTheTableWasDeclaredWith() = runComposeSwingTest {
        val asked = mutableListOf<Pair<String, Int>>()
        setContent {
            Table(
                rows = people,
                columns = {
                    column(
                        header = "Name",
                        value = { it.name },
                        editor =
                            ColumnEditor.Default(
                                isCellEditable = { row, rowIndex ->
                                    asked += row.name to rowIndex
                                    true
                                },
                            ) { _, _, _ -> },
                    )
                },
                state = rememberTableState(initialSortKeys = listOf(SortKey(0, SortOrder.DESCENDING))),
                sortable = true,
            )
        }

        // Sorted by name descending, "Alan" is drawn first; the predicate is asked about the row that cell
        // holds, named by its index into the declared rows.
        asked.clear()
        onNodeOfType<JTable>().assertProperty(true, "the predicate admits the cell") { isCellEditable(0, 0) }
        assertEquals(listOf("Alan" to 1), asked.toList(), "the predicate should be asked about the declared row")
    }

    @Test
    fun aChangedPredicateDecidesTheNextAnswer() = runComposeSwingTest {
        var threshold by mutableStateOf(40)
        setContent {
            Table(
                rows = people,
                columns = {
                    column(
                        "Age",
                        value = { it.age },
                        editor =
                            ColumnEditor.Default(isCellEditable = {
                                row,
                                _,
                                ->
                                row.age > threshold
                            }) { _, _, _ -> },
                    )
                },
            )
        }

        val table = onNodeOfType<JTable>()
        val tableBefore = table.fetch()
        table.assertProperty(false, "the younger row starts read-only") { isCellEditable(0, 0) }

        threshold = 30
        awaitIdle()
        assertSame(tableBefore, table.fetch(), "the component is updated in place, not rebuilt")
        table.assertProperty(true, "a changed predicate should decide the next answer") { isCellEditable(0, 0) }
    }

    @Test
    fun aReplacedPredicateDecidesWhetherTheCellIsEditable() = runComposeSwingTest {
        var admits by mutableStateOf<(Person, Int) -> Boolean>({ _, _ -> false })
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Age", value = { it.age }, editor = ColumnEditor.Default(admits) { _, _, _ -> })
                },
            )
        }

        val table = onNodeOfType<JTable>()
        table.assertProperty(false, "the declared predicate refuses the cell") { isCellEditable(0, 0) }

        admits = { _, _ -> true }
        awaitIdle()
        table.assertProperty(true, "a replaced predicate decides the next answer") { isCellEditable(0, 0) }
    }

    @Test
    fun aReplacedOnValueChangeReceivesTheNextCommit() = runComposeSwingTest {
        val first = mutableListOf<Any?>()
        val second = mutableListOf<Any?>()
        var onValueChange by mutableStateOf<(Person, Int, Int?) -> Unit>({ _, _, age -> first += age })
        setContent {
            Table(
                rows = people,
                columns = {
                    column("Age", value = { it.age }, editor = ColumnEditor.Default(onValueChange = onValueChange))
                },
            )
        }

        val table = onNodeOfType<JTable>().fetch<JTable>()
        assertTrue(table.editCellAt(0, 0))
        assertIs<JTextField>(table.editorComponent).text = "37"
        table.cellEditor.stopCellEditing()

        onValueChange = { _, _, age -> second += age }
        awaitIdle()
        assertTrue(table.editCellAt(0, 0))
        assertIs<JTextField>(table.editorComponent).text = "38"
        table.cellEditor.stopCellEditing()

        assertEquals(listOf<Any?>(37), first, "the callback declared first receives the first commit")
        assertEquals(listOf<Any?>(38), second, "the callback that replaced it receives the next")
    }

    @Test
    fun anEditOnAPerRowEditableCellCommits() = runComposeSwingTest {
        val edits = mutableListOf<Triple<String, Int, Any?>>()
        setContent {
            Table(
                rows = people,
                columns = {
                    column(
                        header = "Age",
                        value = { it.age },
                        editor =
                            ColumnEditor.Default(isCellEditable = {
                                row,
                                _,
                                ->
                                row.age > 40
                            }) { row, rowIndex, newValue ->
                                edits += Triple(row.name, rowIndex, newValue)
                            },
                    )
                },
            )
        }

        // Committing an edit routes through JTable.setValueAt -> model.setValueAt, the same path the cell
        // editor takes on commit.
        val table = onNodeOfType<JTable>().fetch()
        table.setValueAt(42, 1, 0)

        assertEquals(Triple("Alan", 1, 42), edits.single(), "the edited row, its index, and the new value")
    }
}
