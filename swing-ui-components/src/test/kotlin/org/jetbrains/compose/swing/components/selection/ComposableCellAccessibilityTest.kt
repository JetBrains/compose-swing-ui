// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.accessibility.Accessible
import javax.accessibility.AccessibleRole
import javax.swing.JList
import javax.swing.JTable
import javax.swing.JTree
import kotlin.test.Test

/** A composable cell is read by assistive technology through its widget's accessible API, as a stock cell is. */
class ComposableCellAccessibilityTest {
    private fun <T : Component> SwingNodeInteraction<T>.assertCellReadsAsLabel(
        name: String,
        widget: String,
        cell: T.() -> Accessible,
    ) {
        assertProperty(name, "$widget: the cell's accessible name") { cell().accessibleContext.accessibleName }
        assertProperty(AccessibleRole.LABEL, "$widget: the cell's accessible role") {
            cell().accessibleContext.accessibleRole
        }
    }

    @Test
    fun aListCellIsReadThroughTheListsAccessibleChildren() = runComposeSwingTest {
        setContent { ListBox(items = listOf("alpha", "beta")) { Label(it) } }

        onNodeOfType<JList<*>>().assertCellReadsAsLabel("beta", "List") { accessibleContext.getAccessibleChild(1) }
    }

    @Test
    fun aTableCellIsReadThroughTheTablesAccessibleCells() = runComposeSwingTest {
        setContent {
            Table(
                rows = listOf(Person("Ada", 36), Person("Alan", 41)),
                columns = { column("Name", value = { it.name }, cellContent = { row -> Label(row.name) }) },
            )
        }

        onNodeOfType<JTable>().assertCellReadsAsLabel("Alan", "Table") {
            accessibleContext.accessibleTable.getAccessibleAt(1, 0)
        }
    }

    @Test
    fun aNodeIsReadThroughTheTreesAccessibleChildren() = runComposeSwingTest {
        setContent { Tree(root = "root", children = { emptyList() }, label = { it }) { Label(it) } }

        onNodeOfType<JTree>().assertCellReadsAsLabel("root", "Tree") { accessibleContext.getAccessibleChild(0) }
    }
}
