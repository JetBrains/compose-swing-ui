// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.style.toolTip
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Rectangle
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JTable
import javax.swing.JTree
import javax.swing.ToolTipManager
import kotlin.test.Test

/** A constant `toolTip` on a composable cell's root is the tip its widget answers over that cell. */
class CellToolTipTest {
    private fun JComponent.toolTipOver(cell: Rectangle?): String? {
        val (x, y) = checkNotNull(cell).let { it.centerX.toInt() to it.centerY.toInt() }
        return getToolTipText(MouseEvent(this, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false))
    }

    @Test
    fun aListCellsTipIsTheListsTip() = runComposeSwingTest {
        setContent { ListBox(items = listOf("a")) { Label(it, style = { toolTip("tip of $it") }) } }

        onNodeOfType<JList<*>>().assertProperty("tip of a") { toolTipOver(getCellBounds(0, 0)) }
    }

    @Test
    fun aTableCellsTipIsTheTablesTip() = runComposeSwingTest {
        setContent {
            Table(
                rows = listOf(Person("Ada", 36)),
                columns = {
                    column("Name", value = { it.name }) { row ->
                        Label(row.name, style = { toolTip("tip of ${row.name}") })
                    }
                },
            )
        }

        onNodeOfType<JTable>().assertProperty("tip of Ada") { toolTipOver(getCellRect(0, 0, false)) }
    }

    @Test
    fun aTreeNodesTipIsTheTreesTipOnceTheApplicationRegistersTheTree() = runComposeSwingTest {
        setContent {
            Tree(root = "root", children = { emptyList() }, label = { it }) {
                Label(it, style = { toolTip("tip of $it") })
            }
        }
        val tree = onNodeOfType<JTree>().fetch()
        ToolTipManager.sharedInstance().registerComponent(tree)

        onNodeOfType<JTree>().assertProperty("tip of root") { toolTipOver(getPathBounds(pathTo())) }
    }
}
