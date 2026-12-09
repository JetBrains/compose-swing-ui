// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import javax.swing.JTable
import javax.swing.JTree
import javax.swing.RowFilter
import javax.swing.table.TableModel
import javax.swing.tree.TreeCellRenderer

/**
 * Folds in the row heights a `JTable` leaves to the UI delegate of its look and feel as a modifier
 * element, while the caller declares them and dropped the moment the declaration goes back to `null`.
 *
 * A `JTable` takes an explicit row height as the client's own and stops accepting the one its look and
 * feel installs, which is what makes a folded-in element outrank the look and feel while it stays in the
 * modifier; removing the element restores the height the table carried before it was folded in - the one
 * its look and feel chose, for every row - through the same capture-on-attach, restore-on-detach every
 * modifier property follows. Detaching on release, reuse and deactivate as well as on withdrawal is what
 * gives a parked table its look and feel's height back too.
 *
 * One element carries the heights for every [Table] overload, since a modifier element's slot is the name of the
 * property written here.
 */
private val RowHeightProperty =
    ComponentPropertyDescriptor<JTable, RowHeights>(
        name = "rowHeight",
        read = { RowHeights.EveryRow(it.rowHeight) },
        write = { table, heights ->
            when (heights) {
                is RowHeights.EveryRow -> {
                    table.rowHeight = heights.height
                }

                is RowHeights.PerRow -> {
                    repeat(table.rowCount) { viewRow ->
                        val modelRow = table.convertRowIndexToModel(viewRow)
                        val height = heights.heightAt(modelRow)
                        require(height > 0) {
                            "rowHeight($modelRow) returned $height, but a row height must be at least 1."
                        }
                        table.setRowHeight(viewRow, height)
                    }
                }
            }
        },
    )

/**
 * The [RowHeights] declared by [rowHeight] or by [rowHeightAt], or `null` when neither is. Remembered while the
 * declaration is unchanged, so a pass that declares the same heights hands on the same value.
 */
@Composable
internal fun rememberRowHeights(
    rowHeight: Int?,
    rowHeightAt: ((rowIndex: Int) -> Int)?,
    rowsKey: List<*>?,
    rowFilter: RowFilter<in TableModel, in Int>?,
): RowHeights? =
    remember(rowHeight, rowHeightAt, rowsKey, rowFilter) {
        when {
            rowHeightAt != null -> RowHeights.PerRow(rowHeightAt, rowsKey, rowFilter)
            rowHeight != null -> RowHeights.EveryRow(rowHeight)
            else -> null
        }
    }

/**
 * Folds in [heights] while they are declared, written again whenever they change.
 *
 * A table keeps per-row heights by view position, which is why they are written again after anything that moves
 * or adds rows. They are written after the pass has applied the rows, the sorter and the filter.
 *
 * @throws IllegalArgumentException if a [RowHeights.PerRow] returns zero or less, as `setRowHeight` refuses it
 */
internal fun SwingModifier.tableRowHeight(heights: RowHeights?): SwingModifier =
    if (heights == null) this else property(RowHeightProperty, heights)

private val ShowsRootHandlesProperty =
    ComponentPropertyDescriptor<JTree, Boolean>(
        name = "showsRootHandles",
        read = { it.showsRootHandles },
        write = { tree, value -> tree.showsRootHandles = value },
    )

private val TreeRowHeightProperty =
    ComponentPropertyDescriptor<JTree, Int>(
        name = "rowHeight",
        read = { it.rowHeight },
        write = { tree, value -> tree.rowHeight = value },
    )

/**
 * Folds in the tree properties a `JTree` leaves to the UI delegate of its look and feel - the
 * root-handle choice and the row height - as modifier elements, each while the caller declares one and
 * each dropped the moment its declaration goes back to `null`.
 *
 * A `JTree` takes an explicit root-handle choice or row height as the client's own and stops accepting
 * the one its look and feel installs, which is what makes a folded-in element outrank the look and feel
 * while it stays in the modifier; removing the element restores the value the tree carried before it was
 * folded in, whether its factory or its look and feel set it, through the same capture-on-attach,
 * restore-on-detach every modifier property follows. Detaching on release, reuse and deactivate as well
 * as on withdrawal is what gives a parked tree those values back too.
 *
 * A declared node renderer is folded in through `rendererProperty`, whose own documentation states what
 * a withdrawal gives back.
 */
internal fun SwingModifier.uiOwnedProperties(
    showsRootHandles: Boolean?,
    rowHeight: Int?,
    nodeRenderer: ComposingTreeCellRenderer<*>?,
    rendererProperty: ComponentPropertyDescriptor<JTree, TreeCellRenderer?>,
): SwingModifier {
    var properties = this
    if (showsRootHandles != null) {
        properties = properties.property(ShowsRootHandlesProperty, showsRootHandles)
    }
    if (rowHeight != null) {
        properties = properties.property(TreeRowHeightProperty, rowHeight)
    }
    if (nodeRenderer != null) {
        properties = properties.property(rendererProperty, nodeRenderer)
    }
    return properties
}
