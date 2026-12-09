// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import org.jetbrains.compose.swing.ExclusiveWindowSystem
import org.jetbrains.compose.swing.assumeKeyboardFocusIsPossible
import org.jetbrains.compose.swing.assumeWindowBecomesFocused
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.performKeyPress
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.window.Window
import java.awt.event.KeyEvent
import javax.swing.JFrame
import javax.swing.JTree
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private data class KeyTopic(
    val name: String,
    val children: List<KeyTopic> = emptyList(),
)

/** F2 starts a [NodeEditor.Content] edit on the lead path and Escape ends it. */
@ExclusiveWindowSystem
class NodeContentEditorKeyboardTest {
    @Test
    fun f2StartsEditingTheLeadPathAndEscapeEndsIt() {
        assumeKeyboardFocusIsPossible()
        runComposeSwingTest {
            setContent {
                Window(onCloseRequest = {}, title = "Node editor keys") {
                    Tree(
                        root = KeyTopic("root", listOf(KeyTopic("a"))),
                        children = { it.children },
                        editor = NodeEditor.Content { Label(it.name) },
                    )
                }
            }
            val window = onWindowWithTitle("Node editor keys")
            assumeWindowBecomesFocused(window.fetch<JFrame>())
            window.awaitWindowSystemIdle()
            val node = window.onNode(SwingMatcher.isOfType<JTree>())
            val tree = node.fetch<JTree>()
            tree.setSelectionRow(1)
            tree.requestFocusInWindow()
            waitUntil { tree.isFocusOwner }

            node.performKeyPress(KeyEvent.VK_F2)
            assertTrue(tree.isEditing, "F2 starts editing the lead path")

            node.performKeyPress(KeyEvent.VK_ESCAPE)
            assertFalse(tree.isEditing, "Escape ends the edit")
        }
    }
}
