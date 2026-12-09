// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeCellEditor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

private data class EditableTopic(
    val name: String,
    val children: List<EditableTopic> = emptyList(),
)

/** The equality and commit behavior of a [Tree]'s [NodeEditor]; its refusals are in [ColumnEditorRefusalTest]. */
class NodeEditorTest {
    private val sample = EditableTopic("root", listOf(EditableTopic("a"), EditableTopic("b")))

    @Test
    fun editorsAreComparedByTheirFieldsEachByIdentity() {
        val commit: (EditableTopic, List<Int>, Any?) -> Unit = { _, _, _ -> }
        val content: @Composable TreeNodeScope.(EditableTopic) -> Unit = {}

        assertEquals(NodeEditor.Default(commit), NodeEditor.Default(commit))
        assertNotEquals(NodeEditor.Default(commit), NodeEditor.Default<EditableTopic> { _, _, _ -> })
        assertEquals(NodeEditor.Content(content), NodeEditor.Content(content))
        assertNotEquals(NodeEditor.Content(content), NodeEditor.Content<EditableTopic>())
        assertNotEquals<NodeEditor<EditableTopic>>(NodeEditor.Content(), NodeEditor.Default(commit))
    }

    @Test
    fun aDefaultEditorReportsTheValueItsPathAndWhatWasEntered() = runComposeSwingTest {
        val edits = mutableListOf<Triple<String, List<Int>, Any?>>()
        setContent {
            Tree(
                root = sample,
                children = { it.children },
                editor = NodeEditor.Default { value, path, newValue -> edits += Triple(value.name, path, newValue) },
            )
        }

        val tree = onNodeOfType<JTree>().fetch()
        tree.startEditingAtPath(tree.pathTo(1))
        tree.cellEditor.stopCellEditing()

        assertEquals(1, edits.size, "a stopped default edit commits once")
        assertEquals("b", edits.single().first, "against the value edited")
        assertEquals(listOf(1), edits.single().second, "at its index path")
    }

    @Test
    fun aContentEditorCommitsNothingWhenTheEditStops() = runComposeSwingTest {
        setContent {
            Tree(
                root = sample,
                children = { it.children },
                label = { it.name },
                editor = NodeEditor.Content { Label(it.name) },
            )
        }

        val tree = onNodeOfType<JTree>().fetch()
        tree.startEditingAtPath(tree.pathTo(1))
        onNodeOfType<JTree>().assertProperty(true, "the content editor starts on the node") { isEditing }
        tree.stopEditing()

        onNodeOfType<JTree>().assertProperty(false, "a stop ends the edit") { isEditing }
        assertEquals("b", (tree.pathTo(1).lastPathComponent as DefaultMutableTreeNode).userObject.toString())
    }

    @Test
    fun switchingFromContentToDefaultGivesTheTreeSwingsEditorBack() = runComposeSwingTest {
        var editor by mutableStateOf<NodeEditor<EditableTopic>?>(NodeEditor.Content { Label(it.name) })
        setContent { Tree(root = sample, children = { it.children }, editor = editor) }

        val tree = onNodeOfType<JTree>()
        tree.assertProperty(true, "a content editor is the tree's editor") {
            cellEditor != null &&
                cellEditor !is DefaultTreeCellEditor
        }

        editor = NodeEditor.Default { _, _, _ -> }
        awaitIdle()
        tree.assertProperty(true, "a default editor is Swing's own") { cellEditor is DefaultTreeCellEditor }

        editor = null
        awaitIdle()
        tree.assertProperty(false, "no editor leaves the nodes read-only") { isEditable }
    }
}
