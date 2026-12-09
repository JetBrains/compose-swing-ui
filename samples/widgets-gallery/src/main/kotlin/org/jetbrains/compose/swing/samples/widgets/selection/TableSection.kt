// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.samples.widgets.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.ComboBox
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.Spinner
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.components.selection.ColumnEditor
import org.jetbrains.compose.swing.components.selection.RadioGroup
import org.jetbrains.compose.swing.components.selection.Table
import org.jetbrains.compose.swing.components.selection.column
import org.jetbrains.compose.swing.components.selection.rememberTableState
import org.jetbrains.compose.swing.components.text.DocumentState
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.foundation.layout.ColumnScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.samples.widgets.ExampleCard
import org.jetbrains.compose.swing.samples.widgets.SectionColumn
import org.jetbrains.compose.swing.samples.widgets.SectionHeading
import org.jetbrains.compose.swing.samples.widgets.WrappedCaption
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.tooling.Preview
import java.awt.Dimension
import java.util.regex.Pattern
import javax.swing.BoxLayout
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.RowFilter
import javax.swing.table.DefaultTableModel
import javax.swing.table.TableModel

private data class Person(
    val name: String,
    val role: String,
    val age: Int,
)

private data class Book(
    val title: String,
    val author: String,
    val year: Int,
    val rating: Int,
)

private const val MAX_RATING = 5
private val bookColumns = listOf("Title", "Author", "Year", "Rating")

// A comparator sees whatever the column's value lambda produced, typed as the cell values a table model
// holds. The cast is safe because the column it orders yields the author's name.
private val authorCaseInsensitive =
    Comparator<Any?> { first, second -> (first as String).compareTo(second as String, ignoreCase = true) }

private val initialPeople =
    listOf(
        Person("Ada Lovelace", "Engineer", 28),
        Person("Alan Turing", "Researcher", 41),
        Person("Grace Hopper", "Architect", 37),
        Person("Edsger Dijkstra", "Engineer", 33),
    )

private val tableSelectionModes =
    listOf(
        "Single" to ListSelectionModel.SINGLE_SELECTION,
        "Single interval" to ListSelectionModel.SINGLE_INTERVAL_SELECTION,
        "Multiple interval" to ListSelectionModel.MULTIPLE_INTERVAL_SELECTION,
    )

private val sampleBooks =
    listOf(
        Book("Structure and Interpretation", "Abelson", 1985, 5),
        Book("The Pragmatic Programmer", "Hunt", 1999, 4),
        Book("Clean Code", "Martin", 2008, 3),
        Book("Effective Java", "Bloch", 2001, 5),
        Book("Design Patterns", "Gamma", 1994, 4),
    )

private val tableResizeModes =
    listOf(
        "Off" to JTable.AUTO_RESIZE_OFF,
        "Next column" to JTable.AUTO_RESIZE_NEXT_COLUMN,
        "Subsequent columns" to JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS,
        "Last column" to JTable.AUTO_RESIZE_LAST_COLUMN,
        "All columns" to JTable.AUTO_RESIZE_ALL_COLUMNS,
    )

internal const val PRIMARY_TABLE_TAG = "table-primary"
internal const val SORT_FILTER_TABLE_TAG = "table-sort-filter"
internal const val SORT_FILTER_TEXT_TAG = "table-sort-filter-text"

// Table: a typed-rows demo with a live selection-mode control, a sorting/filtering/layout demo covering
// the table's own state (sort order, row filter, column layout, resize behavior), and a demo of the
// model-backed overload rendering a caller-owned TableModel as-is.
@Preview
@Composable
internal fun TableSection() {
    SectionColumn {
        SectionHeading("Table")
        SelectableTableCard()
        SortingFilteringTableCard()
        ModelBackedTableCard()
    }
}

@Composable
private fun ColumnScope.SelectableTableCard() {
    ExampleCard("Table with selection & editable column") {
        var people by remember { mutableStateOf(initialPeople) }
        val selectionState = rememberTableState(initialSelectedRowIndices = setOf(0))
        var selectionModeIndex by remember { mutableIntStateOf(0) }

        SelectionModeControl(
            selectedIndex = selectionModeIndex,
            onSelectedIndexChange = { selectionModeIndex = it },
        )

        ScrollPane(style = { preferredSize(Dimension(360, 140)) }) {
            Viewport {
                Table(
                    rows = people,
                    columns = {
                        column("Name", value = { it.name })
                        column("Role", value = { it.role })
                        column(
                            header = "Age",
                            value = { it.age },
                            editor =
                                ColumnEditor.Default { _, rowIndex, age ->
                                    if (age != null) {
                                        people =
                                            people.mapIndexed { index, person ->
                                                if (index == rowIndex) person.copy(age = age) else person
                                            }
                                    }
                                },
                        )
                    },
                    modifier = SwingModifier.testTag(PRIMARY_TABLE_TAG),
                    state = selectionState,
                    selectionMode = tableSelectionModes[selectionModeIndex].second,
                )
            }
        }

        val selected = selectionState.selectedRowIndices.firstOrNull()?.let { people.getOrNull(it) }
        Label("Selected: ${selected?.let { "${it.name} (age ${it.age})" } ?: "none"}")
        Label("Double-click an Age cell to edit it.")
    }
}

@Composable
private fun SelectionModeControl(
    selectedIndex: Int,
    onSelectedIndexChange: (Int) -> Unit,
) {
    Panel {
        Label("Selection mode:")
        RadioGroup(
            selectedIndex = selectedIndex,
            onSelectionChange = onSelectedIndexChange,
            axis = BoxLayout.X_AXIS,
        ) {
            tableSelectionModes.forEach { (label, _) -> option(label) }
        }
    }
}

// Sorting, filtering, per-column knobs (a composable cell, an unsortable column, a comparator, bounded
// widths) and the layout controls (auto-resize behavior, row height, viewport fill, and the column order
// and widths a header drag leaves behind) all live on one table, since together they are what decide how
// it lays itself out.
@Composable
private fun ColumnScope.SortingFilteringTableCard() {
    ExampleCard("Table sorting, filtering & layout") {
        var sortableEnabled by remember { mutableStateOf(true) }
        val tableState = rememberTableState()
        val filterState = rememberDocumentState("")
        val filterText = filterState.text.toString()
        val rowFilter =
            remember(filterText) {
                if (filterText.isBlank()) {
                    null
                } else {
                    RowFilter.regexFilter<TableModel, Int>("(?i)" + Pattern.quote(filterText), 0, 1)
                }
            }

        val layout = remember { TableLayoutState() }

        SortFilterControls(
            sortableEnabled = sortableEnabled,
            onSortableChange = { sortableEnabled = it },
            filterState = filterState,
        )
        TableLayoutControls(layout)

        ScrollPane(style = { preferredSize(Dimension(440, 160)) }) {
            Viewport {
                Table(
                    rows = sampleBooks,
                    columns = {
                        column("Title", value = { it.title })
                        column(header = "Author", value = { it.author }, comparator = authorCaseInsensitive)
                        column("Year", value = { it.year }, minWidth = 60, maxWidth = 100)
                        column(
                            header = "Rating",
                            value = { it.rating },
                            isSortable = false,
                            cellContent = { book -> RatingLabel(book) },
                        )
                    },
                    state = tableState,
                    modifier = SwingModifier.testTag(SORT_FILTER_TABLE_TAG),
                    sortable = sortableEnabled,
                    rowFilter = rowFilter,
                    rowHeight = layout.rowHeight,
                    autoResizeMode = tableResizeModes[layout.resizeModeIndex].second,
                    fillsViewportHeight = layout.fillsViewportHeight,
                ) {
                    Header(reorderingAllowed = layout.reorderingAllowed)
                }
            }
        }

        val sortDescription =
            tableState.sortKeys
                .firstOrNull()
                ?.let { key -> "${bookColumns.getOrElse(key.column) { "?" }} ${key.sortOrder}" }
                ?: "unsorted"
        Label("Sort: $sortDescription")
        Label(
            tableState.columnLayout?.let { "Columns: ${it.modelIndices} @ ${it.preferredWidths}" }
                ?: "Columns: default order and widths - drag a header to reorder or resize",
        )
    }
}

@Composable
private fun SortFilterControls(
    sortableEnabled: Boolean,
    onSortableChange: (Boolean) -> Unit,
    filterState: DocumentState,
) {
    Panel {
        CheckBox(text = "Sortable", checked = sortableEnabled, onCheckedChange = onSortableChange)
        Label("Filter (title/author):")
        TextField(
            state = filterState,
            modifier = SwingModifier.testTag(SORT_FILTER_TEXT_TAG),
            columns = 14,
        )
    }
}

// Auto-resize mode, row height, fills-viewport-height and header reordering are grouped in one state holder because
// SortingFilteringTableCard only ever reads or offers them together, as the table's layout controls.
private class TableLayoutState {
    var resizeModeIndex by mutableIntStateOf(2)
    var rowHeight by mutableIntStateOf(22)
    var fillsViewportHeight by mutableStateOf(false)
    var reorderingAllowed by mutableStateOf(true)
}

@Composable
private fun TableLayoutControls(state: TableLayoutState) {
    Panel {
        Label("Auto-resize:")
        ComboBox(
            items = tableResizeModes.map { it.first },
            selectedItem = tableResizeModes[state.resizeModeIndex].first,
            onSelectionChange = { label ->
                label?.let { state.resizeModeIndex = tableResizeModes.indexOfFirst { mode -> mode.first == it } }
            },
        )
        Label("Row height:")
        Spinner(state.rowHeight, onValueChange = { state.rowHeight = it.toInt() }, min = 16, max = 48, step = 2)
        CheckBox(
            text = "Fills viewport height",
            checked = state.fillsViewportHeight,
            onCheckedChange = { state.fillsViewportHeight = it },
        )
        CheckBox(
            text = "Reorder columns",
            checked = state.reorderingAllowed,
            onCheckedChange = { state.reorderingAllowed = it },
        )
    }
}

// The Rating column's composable cell: a fixed-width row of filled and empty stars, rendered through
// TableScope.column's cellContent instead of the renderer the table would otherwise pick by the column's
// value class.
@Composable
private fun RatingLabel(book: Book) {
    Label("★".repeat(book.rating) + "☆".repeat(MAX_RATING - book.rating))
}

@Composable
private fun ColumnScope.ModelBackedTableCard() {
    ExampleCard("Table driven by a Swing TableModel") {
        val model =
            remember {
                DefaultTableModel(arrayOf("Name", "Score"), 0).apply {
                    addRow(arrayOf<Any?>("Ada Lovelace", 92))
                    addRow(arrayOf<Any?>("Alan Turing", 88))
                    addRow(arrayOf<Any?>("Grace Hopper", 95))
                }
            }
        val modelTableState = rememberTableState()
        var nextScore by remember { mutableIntStateOf(80) }
        var rowCount by remember { mutableIntStateOf(model.rowCount) }

        Panel {
            Button(
                "Add row",
                onClick = {
                    model.addRow(arrayOf<Any?>("Row ${model.rowCount + 1}", nextScore))
                    nextScore++
                    rowCount = model.rowCount
                },
            )
        }
        ScrollPane(style = { preferredSize(Dimension(280, 140)) }) {
            Viewport {
                Table(
                    model = model,
                    state = modelTableState,
                )
            }
        }
        Label("Rows in the model: $rowCount")
        WrappedCaption("The table renders this DefaultTableModel as-is; the library never mutates it.")
    }
}
