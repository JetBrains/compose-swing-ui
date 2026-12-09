// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import org.jetbrains.compose.swing.components.ComboBox
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.awt.Container
import java.awt.Dimension
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JTable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What a composable cell hands the widget: the component the cell composes, with nothing of the
 * library's between it and the row.
 *
 * The widget bounds that component at the row it paints and measures rows by its preferred size; its
 * layout decides the spacing and alignment inside it. A cell composing several components has no single
 * component to hand over, which is why it is refused.
 */
class ComposableCellLayoutTest {
    @Test
    fun theWidgetIsHandedTheComponentTheCellComposes() = runComposeSwingTest {
        setContent {
            ListBox(items = listOf("alpha", "beta")) { item ->
                Label(item)
            }
        }

        val list = onNodeOfType<JList<*>>().fetch<JList<String>>()
        val cell = list.renderCell(index = 0)
        assertTrue(cell is JLabel, "a cell composing a label must be rendered by that label itself")
        assertEquals("alpha", (cell as JLabel).text, "the label must carry the row's own text")
    }

    @Test
    fun aRowIsMeasuredByTheCellsOwnComponent() = runComposeSwingTest {
        setContent {
            ListBox(items = listOf("alpha")) { item ->
                Panel { Label(item) }
            }
        }

        val list = onNodeOfType<JList<*>>().fetch<JList<String>>()
        val cell = list.renderCell(index = 0)
        assertEquals(
            cell.preferredSize.height,
            list.getCellBounds(0, 0).height,
            "the row must be exactly as tall as the component the cell composes",
        )
    }

    @Test
    fun aComboBoxIsMeasuredByTheCellsOwnComponent() = runComposeSwingTest {
        // A cell taller than any combo box lays itself out at, so a box measured by its own editor rather
        // than by the cell would come out shorter.
        setContent {
            ComboBox(items = listOf("Kotlin", "Java"), selectedItem = "Kotlin", onSelectionChange = {}) { item ->
                Panel(PanelLayout.Flow(), style = { preferredSize(80, 90) }) { Label(item) }
            }
        }

        val combo = onNodeOfType<JComboBox<*>>().fetch<JComboBox<String>>()
        val cell = combo.renderDisplayArea(combo.getItemAt(0))
        assertEquals(90, cell.preferredSize.height, "the cell must be as tall as the component it composes")
        assertTrue(
            combo.preferredSize.height >= 90,
            "and the combo box tall enough to hold it",
        )
    }

    @Test
    fun theSameComponentIsRerenderedForEveryRow() = runComposeSwingTest {
        setContent {
            ListBox(items = listOf("alpha", "beta")) { item ->
                Panel { Label(item) }
            }
        }

        val list = onNodeOfType<JList<*>>().fetch<JList<String>>()
        val first = list.renderCell(index = 0)
        val second = list.renderCell(index = 1)
        assertSame(first, second, "every row must be rendered by the same reused component")
        assertEquals("beta", second.firstLabelText(), "the reused cell must carry row 1")
    }

    @Test
    fun cellsOfDifferentWidgetsRenderIndependently() = runComposeSwingTest {
        setContent {
            ListBox(items = listOf("alpha")) { item -> Panel { Label(item) } }
            ListBox(items = listOf("beta")) { item -> Panel { Label(item) } }
        }

        // Every cell composition is rooted at the same empty container, so two widgets rendering composable
        // cells at once would collide there if a cell's component ever joined that root.
        val lists = onAllNodesOfType<JList<*>>().fetchAll()
        val first = lists[0].renderCell(index = 0)
        val second = lists[1].renderCell(index = 0)
        assertEquals("alpha", first.firstLabelText(), "the first widget renders its own row")
        assertEquals("beta", second.firstLabelText(), "the second widget renders its own row")
    }

    @TestFactory
    fun aCellComposingSeveralComponentsIsRefused(): List<DynamicTest> = listOf<Pair<String, Composing>>(
        "a list cell" to {
            setContent {
                ListBox(items = listOf("alpha")) { item ->
                    Label("*")
                    Label(item)
                }
            }
        },
        "a table cell" to {
            setContent {
                Table(
                    rows = listOf("alpha"),
                    columns = {
                        column(
                            header = "Name",
                            value = { it },
                            cellContent = { row ->
                                Label("*")
                                Label(row)
                            },
                        )
                    },
                )
            }
            onNodeOfType<JTable>().assertProperty(Unit, "the render is what refuses the cell") {
                getCellRenderer(0, 0).getTableCellRendererComponent(this, getValueAt(0, 0), false, false, 0, 0)
                Unit
            }
        },
        "a tree node" to {
            setContent {
                Tree(
                    root = "alpha",
                    children = { if (it == "alpha") listOf("beta") else emptyList() },
                    label = { it },
                ) { value ->
                    Label("*")
                    Label(value)
                }
            }
        },
    ).map { (name, compose) ->
        dynamicTest(name) {
            assertFailsWith<IllegalStateException> { runComposeSwingTest { compose() } }
        }
    }

    @Test
    fun aCellComposingNothingRendersAnEmptyComponent() = runComposeSwingTest {
        setContent {
            ListBox(items = listOf("alpha")) { }
        }

        // A cell body that composes no component leaves the widget with nothing to paint the row
        // with, which is a cell that takes up no room rather than a render that fails.
        val list = onNodeOfType<JList<*>>().fetch<JList<String>>()
        val cell = list.renderCell(index = 0)
        assertEquals(0, (cell as Container).componentCount, "an empty cell must hold nothing")
        assertEquals(Dimension(0, 0), cell.preferredSize, "an empty cell must ask for no room")
    }
}

/** A widget composed over a cell that composes two components, and any render the widget needs to ask for it. */
private typealias Composing = suspend ComposeSwingTest.() -> Unit
