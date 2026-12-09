// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.DisposableHandle
import org.jetbrains.compose.swing.util.fastFilterNotNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import java.awt.Component
import javax.swing.AbstractCellEditor
import javax.swing.JTable
import javax.swing.table.TableCellEditor
import javax.swing.table.TableColumn

/**
 * A [TableCellEditor] that runs one column's cells live through a real `@Composable` body, over a reused
 * [CellRendererComposition] mounted on the first edit.
 *
 * The component the body composes is what the table adds, sizes and removes while the cell edits. Each
 * edit composes the body under a key of its own, so nothing it remembered carries over to the next edit.
 * The body is composed against a scope whose `isEditing` and `hasFocus` are `true`.
 *
 * The edit starts on any event, as [AbstractCellEditor] answers, and a stop or cancel ends it without
 * writing: the model's `setValueAt` ignores what [getCellEditorValue] answers for a column with this editor.
 * A body that swaps its top-level component during an edit leaves the table on the component it started with.
 *
 * @param parentContext the enclosing composition this editor's composition joins.
 * @param rowAt the row a cell's row index names, resolved at every edit against the rows the table holds then.
 */
internal class ComposingTableCellEditor<R>(
    private val parentContext: CompositionContext,
    private val rowAt: (rowIndex: Int) -> R?,
) : AbstractCellEditor(),
    TableCellEditor,
    DisposableHandle {
    private val rowState = mutableStateOf<R?>(null)
    private val editSerial = mutableIntStateOf(0)
    private val scope =
        MutableTableCellScope().apply {
            isEditing = true
            hasFocus = true
        }
    private val contentState = mutableStateOf<(@Composable TableCellScope.(row: R) -> Unit)?>(null)
    private var cells: CellRendererComposition? = null

    /** Takes [content] as the body every later edit composes. */
    fun adopt(content: @Composable TableCellScope.(row: R) -> Unit) {
        contentState.value = content
    }

    override fun getTableCellEditorComponent(
        table: JTable,
        value: Any?,
        isSelected: Boolean,
        row: Int,
        column: Int,
    ): Component {
        val rowIndex = table.convertRowIndexToModel(row)
        val columnIndex = table.convertColumnIndexToModel(column)
        val composition =
            cells ?: CellRendererComposition(parentContext) {
                key(editSerial.intValue) { TableCell(rowState, scope, contentState) }
            }.also { cells = it }
        return composition.render(table.ui, hasCell = true) {
            editSerial.intValue++
            rowState.value = rowAt(rowIndex)
            scope.rowIndex = rowIndex
            scope.columnIndex = columnIndex
            scope.isSelected = isSelected
        }
    }

    /** Updates the live scope after the table moves the edited cell. */
    fun follow(table: JTable) {
        val row = table.editingRow
        val column = table.editingColumn
        if (row < 0 || column < 0) return
        scope.rowIndex = table.convertRowIndexToModel(row)
        scope.columnIndex = table.convertColumnIndexToModel(column)
    }

    override fun getCellEditorValue(): Any? = null

    /** Disposes this editor's composition, if an edit ever mounted it. */
    override fun dispose() {
        cells?.dispose()
    }
}

/**
 * The live cell editors of one [Table]'s columns: an editor per column whose [ColumnEditor.Content] runs
 * content, created as the column takes one up and retired as it gives it up or goes away. A column with
 * [ColumnEditor.Default] or none holds no editor of its own and edits through the table's own.
 *
 * @param parentContext the enclosing composition every editor's composition joins.
 * @param rowAt the row a cell's row index names, read when an edit starts.
 */
internal class TableCellEditors<R>(
    private val parentContext: CompositionContext,
    private val rowAt: (rowIndex: Int) -> R?,
) {
    // One slot per declared column, in the space the declarations are made in - the model index of the
    // column each one edits.
    private val perColumn = mutableListOf<ComposingTableCellEditor<R>?>()

    /**
     * Takes each of [columns]' live content as what that column's later edits compose, adding the
     * editors of this pass's retired columns and of columns that gave theirs up to [retired], for the
     * caller to dispose.
     */
    fun adopt(
        columns: List<ColumnDeclaration<R, *>>,
        retired: MutableList<DisposableHandle>,
    ) {
        if (perColumn.size > columns.size) {
            val dropped = perColumn.subList(columns.size, perColumn.size)
            dropped.fastForEach { editor -> if (editor != null) retired.add(editor) }
            dropped.clear()
        }
        repeat(columns.size - perColumn.size) { perColumn.add(null) }
        columns.fastForEachIndexed { index, column ->
            val content = (column.editor as? ColumnEditor.Content<R, *>)?.let { it.content ?: column.cellContent }
            val held = perColumn[index]
            if (content == null) {
                perColumn[index] = null
                if (held != null) retired.add(held)
            } else {
                val editor = held ?: ComposingTableCellEditor(parentContext, rowAt)
                perColumn[index] = editor
                editor.adopt(content)
            }
        }
    }

    /**
     * Puts the editor held for [column] onto it, or none where it holds none, so a column with none edits
     * through the editor the table picks by the column's class.
     */
    fun install(column: TableColumn) {
        val editor = perColumn[column.modelIndex]
        if (column.cellEditor !== editor) column.cellEditor = editor
    }

    /** Empties every slot and returns the editors they held, for the caller to dispose. */
    fun release(): List<DisposableHandle> {
        val held = perColumn.fastFilterNotNull()
        perColumn.clear()
        return held
    }
}
