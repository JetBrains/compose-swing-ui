// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.awt.Component
import java.awt.ComponentOrientation.LEFT_TO_RIGHT
import java.awt.ComponentOrientation.RIGHT_TO_LEFT
import java.awt.Container
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTable
import javax.swing.JTree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A composable list or tree cell takes the component orientation of its widget, as the stock renderers
 * give theirs; a table cell keeps its own, as the stock table renderer leaves it.
 */
class ComposableCellOrientationTest {
    @Composable
    private fun TwoLabels(text: String) {
        Panel(PanelLayout.Flow()) {
            Label(text)
            Label("$text!")
        }
    }

    /** One declared widget and how it renders its first cell. */
    private class DeclaredWidget(
        val widget: JComponent,
        val render: () -> Component,
    )

    /** One widget kind: [setUp] declares it with a two-label cell. */
    private class WidgetCase(
        val name: String,
        val setUp: ComposeSwingTest.() -> DeclaredWidget,
    )

    private val widgets =
        listOf(
            WidgetCase("List") {
                setContent { ListBox(items = listOf("a")) { TwoLabels(it) } }
                val list = onNodeOfType<JList<String>>().fetch()
                DeclaredWidget(list) { list.renderCell(index = 0) }
            },
            WidgetCase("Tree") {
                setContent { Tree(root = "a", children = { emptyList() }, label = { it }) { TwoLabels(it) } }
                val tree = onNodeOfType<JTree>().fetch()
                DeclaredWidget(tree) { tree.renderRow(0) }
            },
        )

    /** Whether the cell lays its two labels out from the right edge, which is where a flow panel starts them. */
    private fun Component.laysOutRightToLeft(): Boolean {
        val cell = assertIs<Container>(this, "a composable cell renders as a container of its content")
        cell.setSize(300, 30)
        cell.doLayout()
        val (first, second) = cell.components
        return first.x > second.x
    }

    @TestFactory
    fun aCellTakesTheOrientationItsWidgetHasWhenItIsRendered(): List<DynamicTest> = widgets.map { case ->
        dynamicTest(case.name) {
            runComposeSwingTest {
                val declared = case.setUp(this)

                listOf(RIGHT_TO_LEFT, LEFT_TO_RIGHT, RIGHT_TO_LEFT).forEach { orientation ->
                    declared.widget.componentOrientation = orientation

                    assertEquals(
                        !orientation.isLeftToRight,
                        declared.render().laysOutRightToLeft(),
                        "${case.name}: a cell should lay out as its widget's orientation says",
                    )
                }
            }
        }
    }

    @TestFactory
    fun aCellOfALeftToRightWidgetIsUnchanged(): List<DynamicTest> = widgets.map { case ->
        dynamicTest(case.name) {
            runComposeSwingTest {
                val cell = case.setUp(this).render()

                assertTrue(cell.componentOrientation.isLeftToRight, "${case.name}: the cell should stay left-to-right")
                assertFalse(cell.laysOutRightToLeft(), "${case.name}: the labels should keep their order")
            }
        }
    }

    @Test
    fun aContentEditorTakesTheOrientationOfItsTree() = runComposeSwingTest {
        setContent {
            Tree(root = "a", children = { emptyList() }, label = { it }, editor = NodeEditor.Content { TwoLabels(it) })
        }
        val tree = onNodeOfType<JTree>().fetch()
        tree.componentOrientation = RIGHT_TO_LEFT

        tree.startEditingAtPath(tree.pathTo())

        val editor = tree.components.filterIsInstance<JPanel>().single()
        assertTrue(editor.laysOutRightToLeft(), "the live node should lay out as its tree's orientation says")
    }

    @Test
    fun aTableCellKeepsItsOwnOrientation() = runComposeSwingTest {
        setContent {
            Table(
                rows = listOf(Person("Ada", 36)),
                columns = { column("Name", value = { it.name }, cellContent = { row -> TwoLabels(row.name) }) },
            )
        }
        val table = onNodeOfType<JTable>().fetch()
        table.componentOrientation = RIGHT_TO_LEFT

        val cell = table.renderCell(row = 0, column = 0)

        assertTrue(cell.componentOrientation.isLeftToRight, "a table cell should not take its table's orientation")
    }
}
