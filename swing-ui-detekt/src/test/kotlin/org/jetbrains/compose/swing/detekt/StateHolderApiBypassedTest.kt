// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class StateHolderApiBypassedTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a value a state holder owns that is kept or changed by hand`(
        label: String,
        body: String,
        positions: List<String>,
    ) {
        val code = composable(body)
        assertEquals(positions, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report code that holds no value of a state holder`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `names what is wrong, the reason and the way out`() {
        val finding = lint(composable("SideEffect { window.setSize(1, 2) }")).single()

        assertEquals(
            "This copies or writes a value that a Swing state holder already owns, so the two can disagree " +
                "after a sort, a filter or a change the user makes. Pass the state holder to the component and " +
                "read or change the value there.",
            finding.message,
        )
    }

    private fun lint(code: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("StateHolderApiBypassed"))
            .lintWithContext(environment, code)

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import java.awt.Dimension
import java.awt.Point
import javax.swing.JFrame
import javax.swing.JList
import javax.swing.JTextField
import javax.swing.JTree
import javax.swing.JViewport
import javax.swing.text.Document
import javax.swing.tree.TreePath
import javax.swing.undo.UndoManager
import org.jetbrains.compose.swing.components.modifier.listener.caretListener
import org.jetbrains.compose.swing.components.modifier.listener.documentListener
import org.jetbrains.compose.swing.components.modifier.listener.listSelectionListener
import org.jetbrains.compose.swing.components.modifier.listener.treeSelectionListener
import org.jetbrains.compose.swing.components.selection.ListBox
import org.jetbrains.compose.swing.components.selection.Tree
import org.jetbrains.compose.swing.components.text.EditorPane
import org.jetbrains.compose.swing.components.text.TextArea
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode

class Holder {
    var index: Int = 0
}

operator fun Point.plusAssign(dx: Int) {
    translate(dx, 0)
}

class Plain {
    fun setText(text: String) {}

    fun insertString(offset: Int, text: String) {}
}
"""

        private fun composable(body: String): String =
            """
            $HEADER

            @Composable
            fun Show(
                window: JFrame,
                field: JTextField,
                list: JList<String>,
                tree: JTree,
                viewport: JViewport,
                doc: Document,
                items: List<String>,
                holder: Holder,
                plain: Plain,
                other: Int,
            ) {
                $body
            }
            """.trimIndent()

        private fun case(
            label: String,
            body: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, body, positions.toList())

        private fun cleanBody(
            label: String,
            body: String,
        ): Arguments = Arguments.of(label, composable(body))

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(
                reportedCalls(),
                reportedReads(),
                reportedListeners(),
                reportedEventCopies(),
                reportedDocumentCopies(),
            ).flatten()

        private fun reportedCalls(): List<Arguments> =
            listOf(
                case("a size set in an effect", "SideEffect { window.setSize(1, 2) }", "setSize(1, 2)"),
                case("a text assigned through the property", "SideEffect { field.text = \"a\" }", "field.text = \"a\""),
                case(
                    "a size assigned through the property",
                    "SideEffect { window.size = Dimension(1, 2) }",
                    "window.size = Dimension(1, 2)",
                ),
                case(
                    "an extended state assigned through the property",
                    "SideEffect { window.extendedState = 6 }",
                    "window.extendedState = 6",
                ),
                case(
                    "an extended state changed through an augmented assignment",
                    "SideEffect { window.extendedState += JFrame.MAXIMIZED_HORIZ }",
                    "window.extendedState += JFrame.MAXIMIZED_HORIZ",
                ),
                case(
                    "a selected index read through an augmented assignment",
                    "SideEffect { list.selectedIndex += 1 }",
                    "selectedIndex",
                ),
                case("a location set in an effect", "SideEffect { window.setLocation(1, 2) }", "setLocation(1, 2)"),
                case("bounds set in an effect", "SideEffect { window.setBounds(0, 0, 1, 1) }", "setBounds(0, 0, 1, 1)"),
                case(
                    "an extended state set in an effect",
                    "SideEffect { window.setExtendedState(6) }",
                    "setExtendedState(6)",
                ),
                case(
                    "a size set in a launched effect",
                    "LaunchedEffect(other) { window.setSize(1, 2) }",
                    "setSize(1, 2)",
                ),
                case("a size set in the body", "window.setSize(Dimension(1, 2))", "setSize(Dimension(1, 2))"),
                case("a size set on an implicit receiver", "with(window) { setSize(1, 2) }", "setSize(1, 2)"),
                case("a text set in an effect", "SideEffect { field.setText(\"a\") }", "setText(\"a\")"),
                case(
                    "a string inserted in a document",
                    "SideEffect { doc.insertString(0, \"a\", null) }",
                    "insertString(0, \"a\", null)",
                ),
                case("a range removed from a document", "SideEffect { doc.remove(0, 1) }", "remove(0, 1)"),
                case("a held undo manager", "val undo = remember { UndoManager() }", "UndoManager()"),
            )

        private fun reportedReads(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a selected index read in the body",
                    "val index = list.selectedIndex",
                    listOf("selectedIndex"),
                ),
                Arguments.of(
                    "a selected index read through its getter",
                    "val index = list.getSelectedIndex()",
                    listOf("getSelectedIndex()"),
                ),
                Arguments.of(
                    "a selection path read in an effect",
                    "SideEffect { val path = tree.selectionPath }",
                    listOf("selectionPath"),
                ),
                Arguments.of(
                    "a view position read in an effect",
                    "SideEffect { val at = viewport.viewPosition }",
                    listOf("viewPosition"),
                ),
                Arguments.of("a text read in the body", "val text = field.text", listOf("text")),
                Arguments.of(
                    "a read through a value that holds a component another owner created",
                    "val held = remember { list }\nval index = held.selectedIndex",
                    listOf("selectedIndex"),
                ),
                Arguments.of(
                    "a text read on the right of a property assignment",
                    "SideEffect { window.title = field.text }",
                    listOf("text"),
                ),
            )

        private fun reportedListeners(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a list selection copied from the list",
                    "var selected by remember { mutableStateOf(0) }\n" +
                        "ListBox(items, SwingModifier.listSelectionListener { selected = list.selectedIndex })",
                    listOf("selected = list.selectedIndex"),
                ),
                Arguments.of(
                    "the selected indices of the receiver list copied into a state",
                    "var selected by remember { mutableStateOf(IntArray(0)) }\n" +
                        "ListBox(items, SwingModifier.listSelectionListener<JList<String>> " +
                        "{ selected = selectedIndices })",
                    listOf("selected = selectedIndices"),
                ),
            )

        private fun reportedDocumentCopies(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a document text copied from the event",
                    """
                    var copy by remember { mutableStateOf("") }
                    TextArea(copy, { }, SwingModifier.documentListener { copy = it.document.getText(0, it.document.length) })
                    """.trimIndent(),
                    listOf("copy = it.document.getText(0, it.document.length)"),
                ),
                Arguments.of(
                    "a document text copied in a later callback of the same modifier",
                    """
                    var copy by remember { mutableStateOf("") }
                    TextArea(copy, { }, SwingModifier.documentListener(onInsert = { }, onRemove = { copy = it.document.getText(0, it.document.length) }))
                    """.trimIndent(),
                    listOf("copy = it.document.getText(0, it.document.length)"),
                ),
            )

        private fun reportedEventCopies(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a caret position copied from a named event",
                    """
                    var dot by remember { mutableStateOf(0) }
                    TextArea("", { }, SwingModifier.caretListener { event -> dot = event.dot })
                    """.trimIndent(),
                    listOf("dot = event.dot"),
                ),
                Arguments.of(
                    "a caret mark written to the value of a state",
                    """
                    val mark = remember { mutableStateOf(0) }
                    TextArea("", { }, SwingModifier.caretListener { mark.value = it.mark })
                    """.trimIndent(),
                    listOf("mark.value = it.mark"),
                ),
                Arguments.of(
                    "a tree selection copied from the tree",
                    "var path by remember { mutableStateOf<TreePath?>(null) }\n" +
                        "Tree(items, { emptyList() }, " +
                        "SwingModifier.treeSelectionListener { path = tree.selectionPath })",
                    listOf("path = tree.selectionPath"),
                ),
                Arguments.of(
                    "a tree selection copied through the getter call",
                    "var path by remember { mutableStateOf<TreePath?>(null) }\n" +
                        "Tree(items, { emptyList() }, " +
                        "SwingModifier.treeSelectionListener { path = tree.getSelectionPath() })",
                    listOf("path = tree.getSelectionPath()"),
                ),
                Arguments.of(
                    "a caret position copied in a listener on an editor pane",
                    "var dot by remember { mutableStateOf(0) }\n" +
                        "EditorPane(rememberDocumentState(), SwingModifier.caretListener { dot = it.dot })",
                    listOf("dot = it.dot"),
                ),
                Arguments.of(
                    "a caret position copied from the event",
                    """
                    var dot by remember { mutableStateOf(0) }
                    TextArea("", { }, SwingModifier.caretListener { dot = it.dot })
                    """.trimIndent(),
                    listOf("dot = it.dot"),
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = listOf(passedCalls(), passedSites(), passedListeners()).flatten()

        private fun passedCalls(): List<Arguments> =
            listOf(
                cleanBody("a window placed relative to another", "SideEffect { window.setLocationRelativeTo(null) }"),
                cleanBody(
                    "a location moved by an operator that changes the point the getter returned",
                    "SideEffect { window.location += 1 }",
                ),
                cleanBody("a window brought to the front", "SideEffect { window.toFront() }"),
                cleanBody(
                    "a setter of a class that is not a Swing text or window",
                    "SideEffect { plain.setText(\"a\") }",
                ),
                cleanBody("an insert of a class that is not a document", "SideEffect { plain.insertString(0, \"a\") }"),
                cleanBody(
                    "a window the composable holds itself",
                    "val own = remember { JFrame() }\nSideEffect { own.setSize(1, 2) }",
                ),
                cleanBody(
                    "a component the composable holds itself",
                    "val own = remember { JList<String>() }\nval index = own.selectedIndex",
                ),
                cleanBody(
                    "a component the composable holds through a qualified remember",
                    "val own = androidx.compose.runtime.remember { JList<String>() }\nval index = own.selectedIndex",
                ),
                cleanBody(
                    "a size assigned through the property to a window the composable holds itself",
                    "val own = remember { JFrame() }\nSideEffect { own.size = Dimension(1, 2) }",
                ),
                cleanBody(
                    "a view position assigned through the property",
                    "SideEffect { viewport.viewPosition = Point(1, 2) }",
                ),
                cleanBody(
                    "a getter that is not one a holder replaces",
                    "val size = list.model.size",
                ),
            )

        private fun passedSites(): List<Arguments> =
            listOf(
                cleanBody(
                    "a size set in a node update",
                    "SwingNode(factory = { JFrame() }, update = { set(other) { setSize(1, 2) } })",
                ),
                cleanBody("a size set in a callback held in a value", "val callback = { window.setSize(1, 2) }"),
                cleanBody(
                    "a selected index read in a callback held in a value",
                    "val callback = { list.selectedIndex }",
                ),
                Arguments.of(
                    "a size set in a function that is not composable",
                    "$HEADER\nfun place(window: JFrame) { window.setSize(1, 2) }",
                ),
                Arguments.of(
                    "a text set in an effect of a function that is not composable",
                    """$HEADER
fun place(field: JTextField) { SideEffect { field.setText("a") } }""",
                ),
            )

        private fun passedListeners(): List<Arguments> =
            listOf(
                cleanBody(
                    "a listener in a later callback that copies nothing from the event",
                    "var selected by remember { mutableStateOf(0) }\n" +
                        "ListBox(items, SwingModifier.documentListener(onInsert = { }, " +
                        "onRemove = { selected = other }))",
                ),
                cleanBody(
                    "a listener that copies the changed index of the event",
                    "var selected by remember { mutableStateOf(0) }\n" +
                        "ListBox(items, SwingModifier.listSelectionListener { selected = it.firstIndex })",
                ),
                cleanBody(
                    "a listener that copies the adjusting flag of the event",
                    "var adjusting by remember { mutableStateOf(false) }\n" +
                        "ListBox(items, SwingModifier.listSelectionListener { adjusting = it.valueIsAdjusting })",
                ),
                cleanBody(
                    "a listener that counts events",
                    "var events by remember { mutableStateOf(0) }\n" +
                        "ListBox(items, SwingModifier.listSelectionListener { events++ })",
                ),
                cleanBody(
                    "a listener that writes a constant",
                    "var selected by remember { mutableStateOf(0) }\n" +
                        "ListBox(items, SwingModifier.listSelectionListener { selected = 0 })",
                ),
                cleanBody(
                    "a listener that writes a value not taken from the event",
                    "var selected by remember { mutableStateOf(0) }\n" +
                        "ListBox(items, SwingModifier.listSelectionListener { selected = other })",
                ),
                cleanBody(
                    "a listener that writes a field that is not state",
                    "ListBox(items, SwingModifier.listSelectionListener { holder.index = it.firstIndex })",
                ),
                cleanBody(
                    "a listener where the function emits no component with a holder",
                    "var selected by remember { mutableStateOf(0) }\n" +
                        "val modifier = SwingModifier.listSelectionListener { selected = it.firstIndex }",
                ),
            )
    }
}
