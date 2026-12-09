// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.remember
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.underMetal
import org.jetbrains.compose.swing.withLookAndFeelDefault
import java.awt.Font
import javax.swing.JLabel
import javax.swing.JTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

private data class LiveTopic(
    val name: String,
    val children: List<LiveTopic> = emptyList(),
)

/** A [NodeEditor.Content] runs its content live in the node being edited, through Swing's tree editing. */
class NodeContentEditorTest {
    private val sample = LiveTopic("root", listOf(LiveTopic("a"), LiveTopic("b")))

    /** The label Swing put in the tree for the node being edited. */
    private fun JTree.liveLabel(): JLabel? = components.filterIsInstance<JLabel>().singleOrNull()

    @Test
    fun theLiveNodeIsEditingAndThePaintedNodeIsNot() = runComposeSwingTest {
        setContent {
            Tree(
                root = sample,
                children = { it.children },
                editor = NodeEditor.Content(),
            ) { Label(if (isEditing) "live ${it.name}" else "painted ${it.name}") }
        }

        val tree = onNodeOfType<JTree>().fetch()
        val node = tree.pathTo(1).lastPathComponent
        val painted = tree.cellRenderer.getTreeCellRendererComponent(tree, node, false, false, true, 2, false)
        assertEquals("painted b", (painted as JLabel).text)

        tree.startEditingAtPath(tree.pathTo(1))

        assertEquals("live b", tree.liveLabel()?.text, "the node runs live while it is edited")
        assertEquals(
            "painted b",
            (tree.cellRenderer.getTreeCellRendererComponent(tree, node, false, false, true, 2, false) as JLabel).text,
            "a node painted meanwhile is not the live one",
        )
    }

    @Test
    fun theContentOfTheEditorIsItsOwnWhereItHasOne() = runComposeSwingTest {
        setContent {
            Tree(
                root = sample,
                children = { it.children },
                editor = NodeEditor.Content { Label("editor ${it.name}") },
            ) { Label("node ${it.name}") }
        }

        val tree = onNodeOfType<JTree>().fetch()
        tree.startEditingAtPath(tree.pathTo(0))

        assertEquals("editor a", tree.liveLabel()?.text)
    }

    @Test
    fun eachEditStartsTheContentAfreshAndTheEditorIsReused() = runComposeSwingTest {
        var started = 0
        setContent {
            Tree(
                root = sample,
                children = { it.children },
                editor =
                    NodeEditor.Content {
                        val serial = remember { started++ }
                        Label("edit $serial")
                    },
            )
        }

        val tree = onNodeOfType<JTree>().fetch()
        val editor = tree.cellEditor
        tree.startEditingAtPath(tree.pathTo(0))
        val first = tree.liveLabel()
        assertEquals("edit 0", first?.text)
        tree.stopEditing()
        assertNull(first?.parent, "Swing takes the editor's component out of the tree when the edit ends")

        tree.startEditingAtPath(tree.pathTo(1))

        assertEquals("edit 1", tree.liveLabel()?.text, "nothing remembered in the first edit reaches the second")
        assertSame(editor, tree.cellEditor, "one editor serves every edit")
    }

    @Test
    fun anEditStartedAfterAUiUpdateIsComposedUnderTheNewLookAndFeel() = runComposeSwingTest {
        setContent {
            Tree(root = sample, children = { it.children }, editor = NodeEditor.Content { Label(it.name) })
        }

        val tree = onNodeOfType<JTree>().fetch()
        tree.startEditingAtPath(tree.pathTo(0))
        assertNotNull(tree.liveLabel())
        tree.stopEditing()

        val freshFont = Font(Font.DIALOG, Font.ITALIC, 23)
        withLookAndFeelDefault("Label.font", freshFont) {
            tree.updateUI()
            tree.startEditingAtPath(tree.pathTo(0))

            assertEquals(
                freshFont,
                tree.liveLabel()?.font,
                "the live node takes the look and feel the tree now carries",
            )
        }
    }

    @Test
    fun theEditorsScopeIsTheLiveNode() = runComposeSwingTest {
        underMetal {
            var seen: LiveScope? = null
            setContent {
                Tree(
                    root = sample,
                    children = { it.children },
                    editor = NodeEditor.Content(),
                ) {
                    if (isEditing) seen = LiveScope(isSelected, hasFocus)
                    Label(it.name)
                }
            }

            val tree = onNodeOfType<JTree>().fetch()
            tree.startEditingAtPath(tree.pathTo(0))
            assertEquals(
                LiveScope(
                    isSelected = false,
                    hasFocus = true,
                ),
                seen,
                "an unselected node stays unselected in the editor",
            )

            tree.stopEditing()
            tree.selectionPath = tree.pathTo(0)
            tree.startEditingAtPath(tree.pathTo(0))
            assertEquals(
                LiveScope(
                    isSelected = true,
                    hasFocus = true,
                ),
                seen,
                "a selected node stays selected in the editor",
            )
        }
    }
}

private data class LiveScope(
    val isSelected: Boolean,
    val hasFocus: Boolean,
)
