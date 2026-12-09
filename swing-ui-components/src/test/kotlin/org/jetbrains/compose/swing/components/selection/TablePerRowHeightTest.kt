// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.performClick
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JTable
import javax.swing.RowFilter
import javax.swing.table.JTableHeader
import javax.swing.table.TableModel
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * A function `rowHeight` gives each row of a [Table] its own height, asked of the row's index in the rows and
 * written for the row wherever it is drawn: through the sort order and the filter, and after the rows change.
 */
class TablePerRowHeightTest {
    private val people = listOf(Person("Ada", 36), Person("Alan", 41), Person("Grace", 85))

    private fun JTable.rowHeights(): List<Int> = (0 until rowCount).map { getRowHeight(it) }

    @Test
    fun eachRowGetsTheHeightItsIndexAsksFor() = runComposeSwingTest {
        setContent {
            Table(rows = people, columns = { column("Name", value = { it.name }) }, rowHeight = { 20 + 10 * it })
        }

        onNodeOfType<JTable>().assertProperty(listOf(20, 30, 40), "each row should be as tall as asked") {
            rowHeights()
        }
    }

    @Test
    fun heightsFollowTheirRowsThroughASortAndAFilter() = runComposeSwingTest {
        var filter by mutableStateOf<RowFilter<in TableModel, in Int>?>(null)
        setContent {
            HeaderPane {
                Table(
                    rows = people,
                    columns = { column("Name", value = { it.name }) },
                    sortable = true,
                    rowFilter = filter,
                    rowHeight = { 20 + 10 * it },
                )
            }
        }

        val table = onNodeOfType<JTable>()
        val header = onNodeOfType<JTableHeader>()
        header.performClick()
        header.performClick()
        table.assertProperty(listOf("Grace", "Alan", "Ada"), "the click should sort the rows descending") {
            shownNames()
        }
        table.assertProperty(listOf(40, 30, 20), "each height should stay with its row") { rowHeights() }

        filter = RowFilter.regexFilter("Al|Gr", 0)
        awaitIdle()
        table.assertProperty(listOf("Grace", "Alan"), "the filter should hide Ada") { shownNames() }
        table.assertProperty(listOf(40, 30), "the rows it leaves should keep their heights") { rowHeights() }

        filter = null
        awaitIdle()
        table.assertProperty(listOf(40, 30, 20), "a row the filter admits again should get its height") {
            rowHeights()
        }
    }

    @Test
    fun aNewFunctionRewritesTheHeights() = runComposeSwingTest {
        var expanded by mutableStateOf(false)
        setContent {
            val isExpanded = expanded
            Table(
                rows = people,
                columns = { column("Name", value = { it.name }) },
                rowHeight = { if (isExpanded && it == 1) 80 else 20 },
            )
        }

        val table = onNodeOfType<JTable>()
        table.assertProperty(listOf(20, 20, 20), "the rows should start collapsed") { rowHeights() }

        expanded = true
        awaitIdle()
        table.assertProperty(listOf(20, 80, 20), "the state the function reads should rewrite the heights") {
            rowHeights()
        }
    }

    @Test
    fun rowsAddedToTheRowsGetTheirHeights() = runComposeSwingTest {
        var rows by mutableStateOf(people)
        setContent {
            Table(rows = rows, columns = { column("Name", value = { it.name }) }, rowHeight = { 20 + 10 * it })
        }

        rows = listOf(Person("Edsger", 72)) + people
        awaitIdle()

        onNodeOfType<JTable>().assertProperty(listOf(20, 30, 40, 50), "every row should be asked for") {
            rowHeights()
        }
    }

    @Test
    fun composableCellColumnsGetTheHeights() = runComposeSwingTest {
        setContent {
            Table(
                rows = people,
                columns = { column("Name", value = { it.name }, cellContent = { row -> Label(row.name) }) },
                rowHeight = { 20 + 10 * it },
            )
        }

        onNodeOfType<JTable>().assertProperty(listOf(20, 30, 40), "a composable cell's row should be as tall") {
            rowHeights()
        }
    }

    @Test
    fun aHeightOfZeroOrLessIsRefused() = runComposeSwingTest {
        assertFailsWith<IllegalArgumentException>("a row cannot be given no height") {
            setContent {
                Table(rows = people, columns = { column("Name", value = { it.name }) }, rowHeight = { 1 - it })
            }
            awaitIdle()
        }
    }
}
