// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable

/**
 * How a [Tree]'s nodes are edited; a `null` editor leaves them read-only.
 *
 * Editing is a report, never a mutation: an editor hands the caller what the user did, and the tree goes on
 * showing what the data says until a later composition supplies data that says otherwise.
 *
 * An editor is compared by its fields, each by identity.
 */
public sealed interface NodeEditor<in T> {
    /**
     * Swing's default editor: a text field beside the node's icon, started by F2, a triple click, or a pause
     * after a click on a selected node. A committed edit calls [onValueChange].
     *
     * A [Tree] with this editor takes no `nodeContent`: the text field would cover a node the caller designed.
     * [Content] with a composable field covers that case.
     *
     * @property onValueChange invoked when an edit is committed, with the value edited, its index path, and the
     *   value entered; update the backing data from here so the next composition shows the edit. An edit still
     *   open on a node a later composition hands another value to - or takes out of the structure - ends there
     *   and commits nothing
     */
    public class Default<T>(
        public val onValueChange: (value: T, path: List<Int>, newValue: Any?) -> Unit,
    ) : NodeEditor<T> {
        override fun equals(other: Any?): Boolean = other is Default<*> && onValueChange === other.onValueChange

        override fun hashCode(): Int = System.identityHashCode(onValueChange)
    }

    /**
     * Composable content that runs live in the node being edited, as a Swing `TreeCellEditor` does. Any
     * gesture over a node starts the edit, so the first click on a control in the node reaches that control.
     *
     * The content owns its changes: a control in it changes data through the caller's state, as the same
     * control does anywhere else. Swing's stop or cancel, as Escape gives, ends the edit and writes nothing,
     * and a change the content already made stays.
     * Each edit starts the content afresh, so state remembered in one edit does not carry over to the next.
     *
     * In the live node, [TreeNodeScope.isEditing] and [TreeNodeScope.hasFocus] are `true`,.
     *
     * A [Tree] with this editor and no [content] of its own needs a `nodeContent` to run.
     *
     * @property content the content run live in the edited node; `null` - the default - runs the tree's
     *   `nodeContent`
     */
    public class Content<T>(
        public val content: (@Composable TreeNodeScope.(value: T) -> Unit)? = null,
    ) : NodeEditor<T> {
        override fun equals(other: Any?): Boolean = other is Content<*> && content === other.content

        override fun hashCode(): Int = System.identityHashCode(content)
    }
}
