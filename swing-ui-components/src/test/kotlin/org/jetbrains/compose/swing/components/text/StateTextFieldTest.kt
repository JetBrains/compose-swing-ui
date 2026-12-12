// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.test.interaction.performTextReplacement
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import javax.swing.JTextField
import javax.swing.text.PlainDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Tests the state-based [TextField] composable overload: the field shares the state's document,
 * typing recomposes a sibling reading `state.text`, and an unmount tears the binding down cleanly.
 */
class StateTextFieldTest {
    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun fieldSharesTheStateDocument(overload: TextOverload) = runComposeSwingTest {
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("seed")
            overload.Field(state = state)
        }

        // Sharing one document means an edit made through either side is what the other renders: a write
        // through the state reaches the field, and typing in the field reaches the state.
        state.edit { append(" grown") }
        awaitIdle()
        onNodeOfType<JTextField>().assertTextEquals("seed grown")

        onNodeOfType<JTextField>().performTextReplacement("typed")
        assertEquals("typed", state.text.toString())
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun callerSuppliedDocumentIsInstalledIntoTheField(overload: TextOverload) = runComposeSwingTest {
        val document = PlainDocument().apply { insertString(0, "preset", null) }
        setContent {
            overload.Field(state = rememberDocumentState(document = document))
        }

        val field = onNodeOfType<JTextField>()
        assertSame(document, field.fetch().document)
        field.assertTextEquals("preset")
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun typingRecomposesASiblingReadingStateText(overload: TextOverload) = runComposeSwingTest {
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("hi")
            Panel(PanelLayout.Box()) {
                overload.Field(state = state)
                Label(text = "Echo: ${state.text}")
            }
        }

        onNodeWithText("Echo: hi").assertExists()

        onNodeOfType<JTextField>().performTextReplacement("bye")

        onNodeWithText("Echo: bye").assertExists()
        onNodeWithText("Echo: hi").assertDoesNotExist()
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun externalDocumentMutationRecomposesASiblingReadingStateText(overload: TextOverload) = runComposeSwingTest {
        // A caller may mutate a document it supplied directly rather than through the state. Reading
        // state.text registers a snapshot subscription to the document generation, so a direct document
        // edit must invalidate that reader even though it never went through the state's API.
        val document = PlainDocument().apply { insertString(0, "hi", null) }
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState(document = document)
            Panel(PanelLayout.Box()) {
                overload.Field(state = state)
                Label(text = "Echo: ${state.text}")
            }
        }

        onNodeWithText("Echo: hi").assertExists()

        document.insertString(document.length, " there", null)
        awaitIdle()

        onNodeWithText("Echo: hi there").assertExists()
        onNodeWithText("Echo: hi").assertDoesNotExist()
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun movingCaretRecomposesASiblingReadingStateSelection(overload: TextOverload) = runComposeSwingTest {
        // Reading state.selection inside a composable subscribes to caret changes, so moving the caret in
        // the bound field must recompose the sibling that renders the selection.
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("hello world")
            Panel(PanelLayout.Box()) {
                overload.Field(state = state)
                Label(text = "Range: ${state.selection.start}-${state.selection.end}")
            }
        }

        onNodeWithText("Range: 11-11").assertExists()

        val field = onNodeOfType<JTextField>().fetch()
        field.select(0, 5)
        awaitIdle()

        onNodeWithText("Range: 0-5").assertExists()
        onNodeWithText("Range: 11-11").assertDoesNotExist()
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun undoAndRedoRecomposeASiblingReadingAvailability(overload: TextOverload) = runComposeSwingTest {
        // Reading state.canUndo / state.canRedo subscribes to the document generation, so an edit, an
        // undo, and a redo each recompose a sibling that renders undo/redo availability.
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("base")
            Panel(PanelLayout.Box()) {
                overload.Field(state = state)
                Label(text = "undo=${state.canUndo} redo=${state.canRedo}")
            }
        }

        onNodeWithText("undo=false redo=false").assertExists()

        state.edit { append("+more") }
        awaitIdle()
        onNodeWithText("undo=true redo=false").assertExists()

        state.undo()
        awaitIdle()
        onNodeWithText("undo=false redo=true").assertExists()

        state.redo()
        awaitIdle()
        onNodeWithText("undo=true redo=false").assertExists()
    }

    // Covers the deprecated value form while it is supported.
    @Suppress("DEPRECATION")
    @Test
    fun stateAndValueBasedOverloadsCoexist() = runComposeSwingTest {
        var controlled by mutableStateOf("controlled")
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("stateful")
            Panel(PanelLayout.Box()) {
                TextField(value = controlled, onValueChange = { controlled = it })
                TextField(state = state)
            }
        }

        onNodeWithText("controlled").assertExists()
        onNodeWithText("stateful").assertExists()
    }

    @Test
    fun forgettingTheStateDetachesItsListenersFromACallerDocument() = runComposeSwingTest {
        // A caller-supplied document outlives the state, so leaving the composition must detach the
        // state's listeners; otherwise the discarded state stays reachable from the live document. No
        // field is mounted here, so only the state registers listeners and the counts are unambiguous.
        val document = PlainDocument()
        var mounted by mutableStateOf(true)
        setContent {
            if (mounted) {
                val state = rememberDocumentState(document = document)
                Label(text = state.text.toString())
            }
        }
        awaitIdle()
        assertEquals(1, document.documentListeners.size, "the live state listens to its document")
        assertEquals(1, document.undoableEditListeners.size, "the live state records undo on its document")

        mounted = false
        awaitIdle()
        assertEquals(0, document.documentListeners.size, "forgetting the state removes its document listener")
        assertEquals(0, document.undoableEditListeners.size, "forgetting the state removes its undo listener")
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun swappingTheStateParamDetachesTheFormerStatesCaretListener(overload: TextOverload) = runComposeSwingTest {
        // A field is owned by at most one state. Swapping `state` installs the new state's document,
        // which resets the caret, so the former state must already be unbound - otherwise that reset
        // would drive the former state's caret listener too.
        lateinit var stateA: DocumentState
        lateinit var stateB: DocumentState
        var useA by mutableStateOf(true)
        setContent {
            stateA = rememberDocumentState("first")
            stateB = rememberDocumentState("second")
            overload.Field(state = if (useA) stateA else stateB)
        }

        val field = onNodeOfType<JTextField>().fetch()
        assertEquals("first", field.text)

        // Give stateA a distinctive selection so a stray caret event driven by the swap would change it.
        field.select(1, 4)
        awaitIdle()
        assertEquals(TextRange(1, 4), stateA.selection)

        useA = false
        awaitIdle()

        assertEquals("second", field.text, "after the swap the field renders the new state's document")
        assertEquals(
            TextRange(1, 4),
            stateA.selection,
            "installing the new state's document must not drive the former state's caret listener",
        )

        field.select(0, 2)
        awaitIdle()

        assertEquals(TextRange(0, 2), stateB.selection, "the caret drives the currently bound state")
        assertEquals(
            TextRange(1, 4),
            stateA.selection,
            "the former state's caret listener was detached from the field",
        )
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun unmountingTheFieldStopsCaretWriteBack(overload: TextOverload) = runComposeSwingTest {
        lateinit var state: DocumentState
        var mounted by mutableStateOf(true)
        setContent {
            state = rememberDocumentState("hello world")
            Panel(PanelLayout.Box()) {
                if (mounted) overload.Field(state = state)
            }
        }

        val field = onNodeOfType<JTextField>().fetch()
        field.select(0, 5)
        awaitIdle()
        assertEquals(TextRange(0, 5), state.selection)

        mounted = false
        awaitIdle()

        // Editing the now-detached field must not write back into the unbound state.
        field.select(6, 11)
        awaitIdle()
        assertEquals(TextRange(0, 5), state.selection, "an unmounted field must not drive the state")
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun aParkedFieldDoesNotDriveASurvivingStateUntilReactivated(overload: TextOverload) = runComposeSwingTest {
        // The state is constructed outside the composition, so it is never forgotten when the field
        // parks - standing in for a state hoisted above a collapsible or reused region. Parking
        // (ReusableContentHost deactivated) must detach the binding through the node's modifiers, so the
        // parked field stops driving the surviving state; reactivating rebinds it.
        val document = PlainDocument().apply { insertString(0, "parked text", null) }
        val state = DocumentState(document)
        var active by mutableStateOf(true)
        setContent {
            ReusableContentHost(active = active) {
                overload.Field(state = state)
            }
        }

        val field = onNodeOfType<JTextField>().fetch()
        field.select(0, 6)
        awaitIdle()
        assertEquals(TextRange(0, 6), state.selection)

        // Snapshot the document's listener census while the field is bound: the state's own document
        // listener is part of it, so an unchanged census across the park proves the state survived.
        val documentListenersWhileBound = document.documentListeners.size

        active = false
        awaitIdle()

        // The state genuinely survives the park (never remembered, so never forgotten): its own document
        // listener stays attached, so this test exercises the binding's detach, not a full state teardown.
        assertEquals(
            documentListenersWhileBound,
            document.documentListeners.size,
            "the directly-constructed state is not forgotten by the park",
        )

        // The parked field's caret must not reach the surviving state.
        field.select(1, 3)
        awaitIdle()
        assertEquals(TextRange(0, 6), state.selection, "a parked field's caret does not drive the state")

        active = true
        awaitIdle()

        val reattached = onNodeOfType<JTextField>().fetch()
        assertSame(document, reattached.document, "reactivating restores the binding")
        assertEquals(TextRange(0, 6), state.selection, "the state's selection survives parking")
    }
}
