// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.text

import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.io.IOException
import java.io.Reader
import java.io.StringReader
import javax.swing.JEditorPane
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.DefaultEditorKit
import javax.swing.text.Document
import javax.swing.text.PlainDocument
import javax.swing.text.html.HTMLDocument
import javax.swing.text.html.HTMLEditorKit
import javax.swing.text.html.StyleSheet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DocumentStateReplaceSourceTest {
    @Test
    fun replaceSourceReadsHtmlThroughKitAndPreservesIdentity() = runComposeSwingTest {
        val kit = HeadingKit("#ff0000")
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState(kit, "<h1>First</h1>")
            EditorPane(state = state, editable = false)
        }

        val pane = onNodeOfType<JEditorPane>().fetch()
        val initialDoc = assertIs<HTMLDocument>(pane.document)
        assertTrue(state.text.toString().contains("First"))
        assertFalse(state.text.toString().contains("<h1>"))

        state.replaceSource("<h1>Second</h1>")
        awaitIdle()
        assertSame(initialDoc, pane.document, "replacing source must keep the document identity")
        assertSame(pane, onNodeOfType<JEditorPane>().fetch(), "replacing source must keep the pane identity")
        assertTrue(state.text.toString().contains("Second"))
        assertFalse(state.text.toString().contains("First"))
        assertFalse(state.text.toString().contains("<h1>"))

        assertEquals(Color.RED, initialDoc.styleSheet.getForeground(initialDoc.styleSheet.getRule("h1")))

        state.replaceSource("<p>Third</p>")
        awaitIdle()
        assertTrue(state.text.toString().contains("Third"))
        assertFalse(state.text.toString().contains("Second"))
    }

    @Test
    fun replaceSourceIsOneUndoableEdit() = runComposeSwingTest {
        val kit = HTMLEditorKit()
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState(kit, "<p>Initial</p>")
            EditorPane(state = state, editable = false)
        }

        assertFalse(state.canUndo)
        state.replaceSource("<p>Replaced</p>")
        awaitIdle()

        assertTrue(state.canUndo)
        assertTrue(state.text.toString().contains("Replaced"))

        state.undo()
        awaitIdle()
        assertTrue(state.text.toString().contains("Initial"))
        assertFalse(state.text.toString().contains("Replaced"))
        assertFalse(state.canUndo)

        state.redo()
        awaitIdle()
        assertTrue(state.text.toString().contains("Replaced"))
    }

    @Test
    fun replaceSourceResetsSelectionAndNotifiesListenersAndSnapshots() = runComposeSwingTest {
        val kit = HTMLEditorKit()
        lateinit var state: DocumentState
        var observedText = ""
        var textReads = 0
        setContent {
            state = rememberDocumentState(kit, "<p>Alpha</p>")
            Panel {
                EditorPane(state = state)
                Label(
                    state.text.toString().also {
                        observedText = it
                        textReads++
                    },
                )
            }
        }

        val doc = onNodeOfType<JEditorPane>().fetch().document
        var documentEvents = 0
        doc.addDocumentListener(
            object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent) {
                    documentEvents++
                }

                override fun removeUpdate(e: DocumentEvent) {
                    documentEvents++
                }

                override fun changedUpdate(e: DocumentEvent) {
                    documentEvents++
                }
            },
        )
        state.selection = TextRange(1, 4)
        val readsBefore = textReads

        state.replaceSource("<p>Beta</p>")
        awaitIdle()

        assertEquals(TextRange(0, 0), state.selection, "selection should reset to the start after replacement")
        assertTrue(documentEvents > 0, "document listeners should observe the replacement")
        assertTrue(textReads > readsBefore, "snapshot readers of state.text should recompose")
        assertTrue(observedText.contains("Beta"))
    }

    @Test
    fun replaceSourceWithUnreadableSourceLeavesDocumentEmpty() = runComposeSwingTest {
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("""{\rtf1\ansi hello}""", contentType = "text/rtf")
            EditorPane(state = state, editable = false)
        }

        assertTrue(state.text.toString().contains("hello"))
        state.replaceSource("not valid rtf")
        awaitIdle()

        assertEquals("", state.text.toString(), "unreadable source should leave the document empty")
    }

    @Test
    fun replaceSourceOnPlainTextStateMatchesCharacters() = runComposeSwingTest {
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("first")
            TextField(state = state)
        }

        state.replaceSource("second")
        awaitIdle()
        assertEquals("second", state.text.toString())
        assertTrue(state.canUndo)

        state.undo()
        awaitIdle()
        assertEquals("first", state.text.toString())
    }

    @Test
    fun withDocumentEscapeHatchRecordsAsOneUndoableEditAndNotifiesSnapshots() = runComposeSwingTest {
        val kit = HTMLEditorKit()
        lateinit var state: DocumentState
        var observedText = ""
        setContent {
            state = rememberDocumentState(kit, "<p>Start</p>")
            Panel {
                EditorPane(state = state, editable = false)
                Label(state.text.toString().also { observedText = it })
            }
        }

        state.editDocument { document, stateKit ->
            assertSame(kit, stateKit)
            document.remove(0, document.length)
            requireNotNull(stateKit).read(StringReader("<p>ViaEscape</p>"), document, 0)
        }
        awaitIdle()

        assertTrue(observedText.contains("ViaEscape"))
        assertTrue(state.canUndo)

        state.undo()
        awaitIdle()
        assertTrue(observedText.contains("Start"))
        assertFalse(observedText.contains("ViaEscape"))
    }

    @Test
    fun adoptedDocumentWithoutAKitTakesLiteralSource() = runComposeSwingTest {
        val document = PlainDocument()
        lateinit var state: DocumentState
        setContent { state = rememberDocumentState(document) }

        state.replaceSource("<b>plain</b>")
        assertEquals("<b>plain</b>", document.getText(0, document.length))
        state.editDocument { adopted, kit ->
            assertSame(document, adopted)
            assertNull(kit)
        }
        state.undo()
        assertEquals("", state.text.toString())
    }

    @Test
    fun aFailedReadDiscardsPartialTextAndUndoRestoresThePreviousSource() = runComposeSwingTest {
        val kit =
            object : DefaultEditorKit() {
                override fun read(
                    input: Reader,
                    doc: Document,
                    pos: Int,
                ) {
                    super.read(input, doc, pos)
                    throw IOException("Incomplete source")
                }
            }
        lateinit var state: DocumentState
        setContent { state = rememberDocumentState(kit, "incomplete") }
        assertEquals("", state.text.toString())
        assertFalse(state.canUndo)
        state.text = "before"
        state.selection = TextRange(1, 3)

        state.replaceSource("partial")

        assertEquals("", state.text.toString())
        assertEquals(TextRange(0, 0), state.selection)
        state.undo()
        assertEquals("before", state.text.toString())
    }

    @Test
    fun aCharsetChangeRequestLeavesNoPartialHtml() = runComposeSwingTest {
        val kit = HTMLEditorKit()
        lateinit var state: DocumentState
        setContent { state = rememberDocumentState(kit, "<p>before</p>") }

        state.replaceSource(
            "<html><head><meta http-equiv='Content-Type' content='text/html; charset=UTF-8'></head>" +
                "<body>after</body></html>",
        )

        assertEquals("", state.text.toString())
        state.undo()
        assertTrue(state.text.toString().contains("before"))
    }

    @Test
    fun emptyEditsPreserveRedo() = runComposeSwingTest {
        lateinit var state: DocumentState
        setContent { state = rememberDocumentState() }
        state.text = "first"
        state.undo()
        assertTrue(state.canRedo)

        state.editDocument { _, _ -> }
        assertTrue(state.canRedo)
        state.replaceSource("")
        assertTrue(state.canRedo)
        state.edit {}
        assertTrue(state.canRedo)
        state.redo()
        assertEquals("first", state.text.toString())
    }
}

/** Keeps the heading color local to one kit. HTMLEditorKit shares replacement style sheets by default. */
internal class HeadingKit(
    color: String,
) : HTMLEditorKit() {
    private val styles = StyleSheet().apply { addRule("h1 { color: $color; }") }

    override fun getStyleSheet(): StyleSheet = styles
}
