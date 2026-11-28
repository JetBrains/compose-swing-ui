// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import org.jetbrains.compose.swing.node.MirrorState
import javax.swing.JList
import javax.swing.event.ListSelectionListener

/**
 * Adapts a [ListState] into the raw [ListSelectionListener] the model-agnostic overloads delegate to,
 * writing one settled selection per change into it. A JList re-fires its selection event with the list
 * itself as the source, so the settled selection is read back from that list. With no [state] the
 * listener does nothing for selection.
 */
internal fun settledSelectionListener(state: ListState?): ListSelectionListener =
    ListSelectionListener { event ->
        if (state != null && !event.valueIsAdjusting) {
            state.selectedIndices = (event.source as JList<*>).selectedIndices.toSet()
        }
    }

/**
 * Gives the list new content through [install], keeping the rows [declared] names selected - or, where the
 * caller declared nothing, the rows the user had - and reporting to [target] the rows the new content is
 * too short to hold. See [installNarrowing].
 */
internal fun JList<*>.installContent(
    mirror: MirrorState<Set<Int>?>,
    declared: Set<Int>?,
    target: ListSelectionListener,
    install: () -> Unit,
): Unit =
    mirror.installNarrowing(
        declared = declared,
        selection = { selectedIndices.toSet() },
        apply = { rows -> applySelection(this, rows) },
        report = { lost -> reportLostRows(target, lost) },
        install = install,
    )

/**
 * Re-applies [indices] as the list's selection, dropping any index the current item count no longer
 * covers. A selection that already matches is left alone, so a recomposition that changed nothing
 * touches the list's selection model not at all, and a `null` declaration leaves it alone entirely. See
 * [selectExactly].
 */
internal fun applySelection(
    list: JList<*>,
    indices: Set<Int>?,
) {
    if (indices == null) return
    val itemCount = list.model.size
    val valid = indices.filterTo(sortedSetOf()) { it in 0 until itemCount }
    val standing = list.selectedIndices
    if (standing.holdsSelection(valid)) return
    list.selectionModel.selectExactly(standing, valid)
}
