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
import javax.swing.JTable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A real click on a control in a `ColumnEditor.Content` cell, through a showing window. */
class ColumnEditorClickTest {
    @Test
    fun oneClickOnAButtonInAContentCellStartsTheEditAndRunsItsOnClickOnce() = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        var clicks = 0
        setContent {
            Window(onCloseRequest = {}, title = "Content editor click", visible = true) {
                Table(
                    rows = listOf(Person("Ada", 36), Person("Alan", 41)),
                    columns = {
                        column("Run", value = { it.name }, editor = ColumnEditor.Content()) { row ->
                            Button(row.name, onClick = { clicks++ })
                        }
                    },
                    modifier = SwingModifier.testTag("table"),
                )
            }
        }

        val window = onWindowWithTitle("Content editor click")
        window.awaitWindowSystemIdle()
        val node = window.onNodeWithTag("table")
        val table = node.fetch<JTable>()
        val cell = table.getCellRect(0, 0, true)
        node.performMouseInput { click(Point(cell.centerX.toInt(), cell.centerY.toInt())) }

        assertTrue(table.isEditing, "the click should start the edit")
        val button = assertIs<JButton>(table.editorComponent, "the live cell should be the content's button")
        assertSame(table, button.parent)
        assertEquals(1, clicks, "the press the edit started with should reach the button, once")
    }
}
