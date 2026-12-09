// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.ComboBox
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.Layer
import org.jetbrains.compose.swing.components.ProgressBar
import org.jetbrains.compose.swing.components.Separator
import org.jetbrains.compose.swing.components.Slider
import org.jetbrains.compose.swing.components.Spinner
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.button.RadioButton
import org.jetbrains.compose.swing.components.button.ToggleButton
import org.jetbrains.compose.swing.components.desktop.DesktopPane
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.components.layout.Glue
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.RigidArea
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.components.layout.Spacer
import org.jetbrains.compose.swing.components.layout.SplitPane
import org.jetbrains.compose.swing.components.layout.Strut
import org.jetbrains.compose.swing.components.layout.TabbedPane
import org.jetbrains.compose.swing.components.layout.ToolBar
import org.jetbrains.compose.swing.components.layout.ToolBarSeparator
import org.jetbrains.compose.swing.components.menu.CheckBoxMenuItem
import org.jetbrains.compose.swing.components.menu.Menu
import org.jetbrains.compose.swing.components.menu.MenuItem
import org.jetbrains.compose.swing.components.menu.MenuSeparator
import org.jetbrains.compose.swing.components.menu.RadioButtonMenuGroup
import org.jetbrains.compose.swing.components.menu.RadioButtonMenuItem
import org.jetbrains.compose.swing.components.selection.ListBox
import org.jetbrains.compose.swing.components.selection.RadioGroup
import org.jetbrains.compose.swing.components.selection.Table
import org.jetbrains.compose.swing.components.selection.Tree
import org.jetbrains.compose.swing.components.selection.column
import org.jetbrains.compose.swing.components.selection.rememberListState
import org.jetbrains.compose.swing.components.selection.rememberTableState
import org.jetbrains.compose.swing.components.selection.rememberTreeState
import org.jetbrains.compose.swing.components.text.EditorPane
import org.jetbrains.compose.swing.components.text.FormattedTextField
import org.jetbrains.compose.swing.components.text.PasswordField
import org.jetbrains.compose.swing.components.text.TextArea
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.TextPane
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.composeMenu
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Color
import java.awt.Rectangle
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JList
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JTable
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.JTree
import javax.swing.table.DefaultTableModel
import javax.swing.text.StyledEditorKit
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import kotlin.test.assertEquals

class ComponentStyleParameterTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("components")
    fun everyComponentAppliesChangesAndRestoresABackgroundItsStyleSets(
        name: String,
        content: @Composable ComponentUnderTestScope.() -> Unit,
    ) = runComposeSwingTest {
        var stage by mutableIntStateOf(0)
        val style = stagedBackground { stage }
        setContent {
            Panel {
                ComponentUnderTestScope(name, style).content()
            }
        }

        onNodeWithTag(name).fetch().background = Color.YELLOW
        onNodeWithTag(name).assertProperty(Color.YELLOW) { background }

        stage = 1
        awaitIdle()
        onNodeWithTag(name).assertProperty(FIRST) { background }

        stage = 2
        awaitIdle()
        onNodeWithTag(name).assertProperty(SECOND) { background }

        stage = 0
        awaitIdle()
        onNodeWithTag(name).assertProperty(Color.YELLOW) { background }

        onNodeWithTag(name).fetch().background = null
        onNodeWithTag(name).assertProperty(false) { isBackgroundSet }
        stage = 1
        awaitIdle()
        onNodeWithTag(name).assertProperty(FIRST) { background }
        stage = 0
        awaitIdle()
        onNodeWithTag(name).assertProperty(false) { isBackgroundSet }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("menuComponents")
    fun everyMenuComponentAppliesChangesAndRestoresABackgroundItsStyleSets(
        name: String,
        content: @Composable ComponentUnderTestScope.() -> Unit,
    ) = runComposeSwingTest {
        var stage by mutableIntStateOf(0)
        val style = stagedBackground { stage }
        val popup = composeMenu { ComponentUnderTestScope(null, style).content() }
        assertEquals(1, popup.componentCount)
        val before = popup.components.map { it.isBackgroundSet to it.background }
        for (next in listOf(1, 2, 0)) {
            stage = next
            awaitIdle()
            assertEquals(1, popup.componentCount)
            popup.components.forEachIndexed { index, component ->
                val expected =
                    when (next) {
                        1 -> true to FIRST
                        2 -> true to SECOND
                        else -> before[index]
                    }
                assertEquals(expected, component.isBackgroundSet to component.background, "$name entry $index")
            }
        }
    }

    companion object {
        @JvmStatic
        fun components(): List<Arguments> = componentCases().map { Arguments.of(it.name, it.content) }

        @JvmStatic
        fun menuComponents(): List<Arguments> = menuComponentCases().map { Arguments.of(it.name, it.content) }
    }
}

/**
 * What a component under test is declared with: the style it is handed, and a test tag as its modifier unless [tag]
 * is null.
 *
 * Equal scopes hold equal tags and styles, so a recomposition that changes neither skips the content composed in it.
 */
@Immutable
class ComponentUnderTestScope internal constructor(
    private val tag: String?,
    val testedStyle: SwingStyle<ComponentStyleScope>,
) {
    fun SwingModifier.tagged(): SwingModifier = tag?.let { testTag(it) } ?: this

    override fun equals(other: Any?): Boolean =
        other is ComponentUnderTestScope && other.tag == tag && other.testedStyle == testedStyle

    override fun hashCode(): Int = 31 * tag.hashCode() + testedStyle.hashCode()
}

/** One component, declared with the style and test tag its [ComponentUnderTestScope] gives and any parent it needs. */
private class ComponentCase(
    val name: String,
    val content: @Composable ComponentUnderTestScope.() -> Unit,
)

private val FIRST = Color(10, 20, 30)
private val SECOND = Color(40, 50, 60)

private fun stagedBackground(stage: () -> Int) = SwingStyle<ComponentStyleScope> {
    when (stage()) {
        1 -> background(FIRST)
        2 -> background(SECOND)
    }
}

private fun componentCases(): List<ComponentCase> = listOf(
    ComponentCase("Label") { Label("Label", modifier = SwingModifier.tagged(), style = testedStyle) },
    ComponentCase("Button") { Button("Button", onClick = {}, modifier = SwingModifier.tagged(), style = testedStyle) },
    ComponentCase("CheckBox") {
        CheckBox(
            "CheckBox",
            checked = false,
            onCheckedChange = {},
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("RadioButton") {
        RadioButton(
            "RadioButton",
            selected = false,
            onSelectedChange = {},
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("ToggleButton") {
        ToggleButton(
            "ToggleButton",
            selected = false,
            onSelectedChange = {},
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("ComboBox") {
        ComboBox(
            items = listOf("a"),
            selectedItem = "a",
            onSelectionChange = {},
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("ProgressBar") { ProgressBar(value = 1, modifier = SwingModifier.tagged(), style = testedStyle) },
    ComponentCase("Separator") { Separator(modifier = SwingModifier.tagged(), style = testedStyle) },
    ComponentCase("Slider") {
        Slider(value = 1, onValueChange = {}, modifier = SwingModifier.tagged(), style = testedStyle)
    },
    ComponentCase("Spinner") {
        Spinner(value = 1, onValueChange = {}, modifier = SwingModifier.tagged(), style = testedStyle)
    },
    ComponentCase("RigidArea") {
        RigidArea(width = 1, height = 1, modifier = SwingModifier.tagged(), style = testedStyle)
    },
    ComponentCase("Spacer") { Spacer(size = 1, modifier = SwingModifier.tagged(), style = testedStyle) },
    ComponentCase("Strut") {
        Strut(BoxLayout.X_AXIS, size = 1, modifier = SwingModifier.tagged(), style = testedStyle)
    },
    ComponentCase("Glue") { Glue(modifier = SwingModifier.tagged(), style = testedStyle) },
) + containerComponentCases() + selectionComponentCases() + textComponentCases() +
    listAndTreeFactoryComponentCases() + tableFactoryComponentCases() + textFactoryComponentCases()

private fun containerComponentCases(): List<ComponentCase> = listOf(
    ComponentCase("Panel") { Panel(modifier = SwingModifier.tagged(), style = testedStyle) {} },
    ComponentCase("ScrollPane") { ScrollPane(modifier = SwingModifier.tagged(), style = testedStyle) {} },
    ComponentCase("ScrollPane(factory)") {
        ScrollPane(factory = { JScrollPane() }, modifier = SwingModifier.tagged(), style = testedStyle) {}
    },
    ComponentCase("Viewport") {
        ScrollPane { Viewport(modifier = SwingModifier.tagged(), style = testedStyle) { Label("view") } }
    },
    ComponentCase("VerticalScrollbar") {
        ScrollPane { VerticalScrollbar(modifier = SwingModifier.tagged(), style = testedStyle) }
    },
    ComponentCase("HorizontalScrollbar") {
        ScrollPane { HorizontalScrollbar(modifier = SwingModifier.tagged(), style = testedStyle) }
    },
    ComponentCase("SplitPane") { SplitPane(modifier = SwingModifier.tagged(), style = testedStyle) {} },
    ComponentCase("TabbedPane") {
        TabbedPane(
            selectedIndex = -1,
            onSelectedIndexChange = {},
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        ) {}
    },
    ComponentCase("ToolBar") { ToolBar(modifier = SwingModifier.tagged(), style = testedStyle, floatable = false) },
    ComponentCase(
        "ToolBarSeparator",
    ) { ToolBar(floatable = false) { ToolBarSeparator(modifier = SwingModifier.tagged(), style = testedStyle) } },
    ComponentCase("LayeredPane") { LayeredPane(modifier = SwingModifier.tagged(), style = testedStyle) {} },
    ComponentCase("Layer") { Layer(modifier = SwingModifier.tagged(), style = testedStyle) {} },
    ComponentCase("Layer.GlassPane") { Layer { GlassPane(modifier = SwingModifier.tagged(), style = testedStyle) {} } },
    ComponentCase("DesktopPane") { DesktopPane(modifier = SwingModifier.tagged(), style = testedStyle) {} },
    ComponentCase("InternalFrame") {
        DesktopPane {
            InternalFrame(
                "InternalFrame",
                Rectangle(0, 0, 50, 50),
                onClose = {},
                modifier = SwingModifier.tagged(),
                style = testedStyle,
            ) {}
        }
    },
    ComponentCase("InternalFrame.GlassPane") {
        DesktopPane {
            InternalFrame("frame", Rectangle(0, 0, 50, 50), onClose = {}) {
                GlassPane(modifier = SwingModifier.tagged(), style = testedStyle) {}
            }
        }
    },
)

private fun selectionComponentCases(): List<ComponentCase> = listOf(
    ComponentCase("RadioGroup") {
        RadioGroup(
            selectedIndex = 0,
            onSelectionChange = {},
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        ) {
            option("a")
        }
    },
    ComponentCase("RadioGroup.option") {
        RadioGroup(
            selectedIndex = 0,
            onSelectionChange = {},
        ) {
            option("option", modifier = SwingModifier.tagged(), style = testedStyle)
        }
    },
    ComponentCase("ListBox") { ListBox(items = listOf("a"), modifier = SwingModifier.tagged(), style = testedStyle) },
    ComponentCase("Table") {
        Table(
            rows = listOf("a"),
            columns = { column("c", value = { it }) },
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("Table.Header") {
        ScrollPane {
            Viewport {
                Table(rows = listOf("a"), columns = { column("c", value = { it }) }) {
                    Header(modifier = SwingModifier.tagged(), style = testedStyle)
                }
            }
        }
    },
    ComponentCase("Tree") {
        Tree(root = "r", children = { emptyList() }, modifier = SwingModifier.tagged(), style = testedStyle)
    },
)

private fun textComponentCases(): List<ComponentCase> = listOf(
    ComponentCase("EditorPane") {
        EditorPane(markup = "x", onLinkActivate = {}, modifier = SwingModifier.tagged(), style = testedStyle)
    },
    ComponentCase("TextPane") {
        TextPane(
            state = rememberDocumentState(remember { StyledEditorKit() }, "x"),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("FormattedTextField") {
        FormattedTextField(value = 1, onValueChange = {}, modifier = SwingModifier.tagged(), style = testedStyle)
    },
    ComponentCase("PasswordField") {
        PasswordField(
            state = rememberDocumentState("x"),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("TextArea") {
        TextArea(state = rememberDocumentState("x"), modifier = SwingModifier.tagged(), style = testedStyle)
    },
    ComponentCase("TextField") {
        TextField(state = rememberDocumentState("x"), modifier = SwingModifier.tagged(), style = testedStyle)
    },
)

private fun listAndTreeFactoryComponentCases(): List<ComponentCase> = listOf(
    ComponentCase("ListBox(factory, items)") {
        ListBox(
            factory = { JList<String>() },
            items = listOf("a"),
            state = rememberListState(),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("ListBox(factory, model)") {
        ListBox(
            factory = { JList<String>() },
            model = DefaultListModel<String>(),
            state = rememberListState(),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("Tree(factory, values)") {
        Tree(
            factory = { JTree() },
            root = "r",
            children = { emptyList() },
            state = rememberTreeState(),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("Tree(factory, model)") {
        Tree(
            factory = { JTree() },
            model = DefaultTreeModel(DefaultMutableTreeNode("r")),
            state = rememberTreeState(),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
)

private fun tableFactoryComponentCases(): List<ComponentCase> = listOf(
    ComponentCase("Table(factory, rows)") {
        Table(
            factory = { JTable() },
            rows = listOf("a"),
            columns = { column("c", value = { it }) },
            state = rememberTableState(),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("Table(factory, model)") {
        Table(
            factory = { JTable() },
            model = DefaultTableModel(),
            state = rememberTableState(),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
)

private fun textFactoryComponentCases(): List<ComponentCase> = listOf(
    ComponentCase("TextField(factory, state)") {
        TextField(
            factory = { JTextField() },
            state = rememberDocumentState("x"),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("TextArea(factory, state)") {
        TextArea(
            factory = { JTextArea() },
            state = rememberDocumentState("x"),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("PasswordField(factory, state)") {
        PasswordField(
            factory = { JPasswordField() },
            state = rememberDocumentState("x"),
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
)

private fun menuComponentCases(): List<ComponentCase> = listOf(
    ComponentCase("MenuItem") {
        MenuItem("MenuItem", onClick = {}, modifier = SwingModifier.tagged(), style = testedStyle)
    },
    ComponentCase("Menu") { Menu("Menu", modifier = SwingModifier.tagged(), style = testedStyle) },
    ComponentCase("CheckBoxMenuItem") {
        CheckBoxMenuItem(
            "CheckBoxMenuItem",
            checked = false,
            onCheckedChange = {},
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("RadioButtonMenuItem") {
        RadioButtonMenuItem(
            "RadioButtonMenuItem",
            selected = false,
            onSelectedChange = {},
            modifier = SwingModifier.tagged(),
            style = testedStyle,
        )
    },
    ComponentCase("MenuSeparator") { MenuSeparator(modifier = SwingModifier.tagged(), style = testedStyle) },
    ComponentCase("RadioButtonMenuGroup.option") {
        RadioButtonMenuGroup(selectedIndex = 0, onSelectionChange = {}) {
            option("option", modifier = SwingModifier.tagged(), style = testedStyle)
        }
    },
)
