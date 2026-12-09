// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable

/**
 * How a [Table] column's cells are edited in place; a column that declares none stays read-only.
 *
 * An edit still open on a cell a later composition no longer describes - its row gone, rewritten in
 * place, or its column rebuilt - ends there and commits nothing. An edit follows its row across rows
 * inserted or removed elsewhere; a composition that both adds and removes rows ends an edit on any row at
 * or past the first row where the two lists differ, and one on any row at all where the table is sorted or
 * filtered, since a `JTable` cancels an editor over a change it cannot map an index across.
 *
 * Two editors are equal when their fields are the same instances, so hold the functions an editor is built
 * from across passes: an editor built anew each pass from a capturing lambda is a different editor each pass.
 *
 * @see javax.swing.table.TableCellEditor
 */
public sealed interface ColumnEditor<in R, in V> {
    /**
     * Swing's own editor for the column's class: a text field for a `String` and the other classes with a
     * `String` constructor, the same right-aligned for numbers, and a check box for a `Boolean`. A
     * committed edit calls [onValueChange].
     *
     * A column that sets this editor draws its cells through Swing's renderer: declaring a `cellContent`
     * beside it is refused, because the editor would cover the cell the content draws. Use [Content] to edit
     * a column that declares one.
     *
     * @property isCellEditable narrows editing to the rows it answers `true` for, given the row and its index;
     *   `null` - the default - lets every row of the column edit
     * @property onValueChange invoked when an edit is committed, receiving the row, its index and the entered
     *   value in the column's class; update the backing state from here so the next composition reflects the
     *   edit
     */
    public class Default<R, V>(
        public val isCellEditable: ((row: R, rowIndex: Int) -> Boolean)? = null,
        public val onValueChange: (row: R, rowIndex: Int, value: V?) -> Unit,
    ) : ColumnEditor<R, V> {
        override fun equals(other: Any?): Boolean =
            other is Default<*, *> && isCellEditable === other.isCellEditable && onValueChange === other.onValueChange

        override fun hashCode(): Int =
            31 * System.identityHashCode(isCellEditable) + System.identityHashCode(onValueChange)
    }

    /**
     * Composable content that runs live in the edited cell. The content changes data through the caller's
     * state, as the same controls do anywhere else; Swing's stop and cancel end the edit and write nothing.
     *
     * The edit starts on any event, so the first click on a control in the cell reaches the control. Each
     * edit starts the content afresh: nothing it remembered carries over from the previous edit. The
     * content reads [TableCellScope.isEditing] where the live cell differs from the painted one.
     *
     * A column that declares no `cellContent` of its own, and no [content] here, is refused: nothing
     * would run live. The editor takes the column's value type from the column it is declared on, and
     * commits no value of it.
     *
     * @property isCellEditable narrows editing to the rows it answers `true` for, given the row and its index;
     *   `null` - the default - lets every row of the column edit
     * @property content the live content of the edited cell, over the row it belongs to; `null` - the
     *   default - runs the column's `cellContent`
     */
    public class Content<R, V>(
        public val isCellEditable: ((row: R, rowIndex: Int) -> Boolean)? = null,
        public val content: (@Composable TableCellScope.(row: R) -> Unit)? = null,
    ) : ColumnEditor<R, V> {
        override fun equals(other: Any?): Boolean =
            other is Content<*, *> && isCellEditable === other.isCellEditable && content === other.content

        override fun hashCode(): Int = 31 * System.identityHashCode(isCellEditable) + System.identityHashCode(content)
    }
}

/** Whether this editor admits editing the cell of [row], at the model index [rowIndex]. */
internal fun <R, V> ColumnEditor<R, V>.admits(
    row: R,
    rowIndex: Int,
): Boolean =
    when (this) {
        is ColumnEditor.Default<R, V> -> isCellEditable
        is ColumnEditor.Content<R, V> -> isCellEditable
    }?.invoke(row, rowIndex) ?: true
