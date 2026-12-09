// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.test.interaction.click
import org.jetbrains.compose.swing.test.interaction.performMouseInput
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.window.Window
import org.junit.jupiter.api.Assumptions.assumeFalse
import java.awt.GraphicsEnvironment
import java.awt.Point
import javax.swing.JButton
import javax.swing.JTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private data class ActionTopic(
    val name: String,
    val children: List<ActionTopic> = emptyList(),
)

/** A click on a control in a node of a [NodeEditor.Content] tree reaches the control and starts the edit. */
class NodeContentEditorGestureTest {
    @Test
    fun oneClickOnAButtonInANodeStartsTheEditAndRunsItsActionOnce() {
        assumeFalse(GraphicsEnvironment.isHeadless(), "the click is delivered through a showing window")
        runComposeSwingTest {
            var clicks = 0
            setContent {
                Window(onCloseRequest = {}, title = "Node editor click", visible = true) {
                    Tree(
                        root = ActionTopic("root", listOf(ActionTopic("a"))),
                        children = { it.children },
                        modifier = SwingModifier.testTag("tree"),
                        editor = NodeEditor.Content(),
                    ) { Button(it.name, onClick = { clicks++ }) }
                }
            }
            val window = onWindowWithTitle("Node editor click")
            window.awaitWindowSystemIdle()
            val node = window.onNodeWithTag("tree")
            val tree = node.fetch<JTree>()
            val row = tree.getRowBounds(1)

            node.performMouseInput { click(Point(row.x + 4, row.centerY.toInt())) }

            assertTrue(tree.isEditing, "the click starts the edit")
            assertEquals(1, clicks, "the click reaches the button in the live node once")
            assertTrue(tree.components.any { it is JButton }, "the live node is the button")
        }
    }
}
