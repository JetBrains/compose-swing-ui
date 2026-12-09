// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import javax.swing.JTree

/**
 * Makes [editor] this tree's cell editor, or - where there is none - takes the cell editor back from a
 * [NodeContentEditor] the tree still holds. A tree holding no editor of ours keeps the one it has, which the UI
 * delegate or a factory may have set; a tree made editable with none gets the UI delegate's own.
 */
internal fun JTree.takeCellEditor(editor: NodeContentEditor<*>?) {
    if (editor != null) {
        cellEditor = editor
    } else if (cellEditor is NodeContentEditor<*>) {
        cellEditor = null
    }
}
