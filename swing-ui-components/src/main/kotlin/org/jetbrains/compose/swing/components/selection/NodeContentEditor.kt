// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import java.awt.Component
import javax.swing.AbstractCellEditor
import javax.swing.JTree
import javax.swing.tree.TreeCellEditor

/**
 * The [TreeCellEditor] of a [NodeEditor.Content]: it runs composable node content live in the node being
 * edited, over one reused [CellRendererComposition] that Swing places, sizes and removes the component of.
 *
 * Every edit starts the content afresh under a new key, so nothing remembered in one edit reaches the next.
 * Swing's stop and cancel only end the edit: the content owns its changes, so there is nothing to commit, and
 * the model of a tree with this editor reports no edit. Content that swaps its top-level component during an
 * edit leaves the tree holding the component it was handed when the edit started.
 *
 * @param parentContext the enclosing composition the live node joins.
 * @param currentContent the always-current content run in the live node.
 */
internal class NodeContentEditor<T>(
    parentContext: CompositionContext,
    currentContent: State<@Composable TreeNodeScope.(value: T) -> Unit>,
) : AbstractCellEditor(),
    TreeCellEditor {
    private val valueState = mutableStateOf<T?>(null)
    private val scope =
        MutableTreeNodeScope().apply {
            isEditing = true
            hasFocus = true
        }
    private var editSerial by mutableIntStateOf(0)

    private val cellComposition =
        CellRendererComposition(parentContext) {
            key(editSerial) { TreeNodeCell(valueState, scope, currentContent) }
        }

    override fun getTreeCellEditorComponent(
        tree: JTree,
        value: Any?,
        isSelected: Boolean,
        expanded: Boolean,
        leaf: Boolean,
        row: Int,
    ): Component {
        val carried = TreeNodeValue.carriedBy<T>(value)
        val component =
            cellComposition.render(tree.ui, hasCell = carried != null) {
                editSerial++
                valueState.value = carried?.value
                scope.row = row
                scope.isSelected = isSelected
                scope.isExpanded = expanded
                scope.isLeaf = leaf
            }
        if (carried != null) component.takeOrientationOf(tree)
        return component
    }

    override fun getCellEditorValue(): Any? = null

    /** Disposes this editor's composition; see [CellRendererComposition.dispose]. */
    fun dispose() {
        cellComposition.dispose()
    }
}

/**
 * Remembers a single [NodeContentEditor] for [content], captured against the enclosing composition so the live
 * node joins it. The editor is stable across recompositions - the current [content] flows in through
 * [rememberUpdatedState] - and is disposed when it leaves the composition.
 */
@Composable
internal fun <T> rememberNodeContentEditor(
    content:
        @Composable TreeNodeScope.(value: T) -> Unit,
): NodeContentEditor<T> {
    val parentContext = rememberCompositionContext()
    val current = rememberUpdatedState(content)
    val editor = remember(parentContext) { NodeContentEditor(parentContext, current) }
    DisposableEffect(editor) {
        onDispose { editor.dispose() }
    }
    return editor
}
