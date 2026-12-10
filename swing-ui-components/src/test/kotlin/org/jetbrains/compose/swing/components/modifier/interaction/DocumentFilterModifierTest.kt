// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.modifier.interaction

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.text.EditorPane
import org.jetbrains.compose.swing.components.text.FormattedTextField
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.fixtures.components.modifier.interaction.DocumentFilterFixture
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.rawSwingTests
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.TestFactory
import javax.swing.JEditorPane
import javax.swing.JTextField
import javax.swing.text.AbstractDocument
import javax.swing.text.AttributeSet
import javax.swing.text.Document
import javax.swing.text.DocumentFilter
import javax.swing.text.PlainDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Behavioral coverage for the `SwingModifier.documentFilter` seam, driving a live text component's
 * document the way a typed edit would.
 */
class DocumentFilterModifierTest {
    /** A [Document] that is not an [AbstractDocument], so no [DocumentFilter] can be installed on it. */
    private class OpaqueDocument(
        delegate: Document,
    ) : Document by delegate

    private object DigitsOnlyFilter : DocumentFilter() {
        override fun insertString(
            fb: FilterBypass,
            offset: Int,
            string: String?,
            attr: AttributeSet?,
        ) {
            fb.insertString(offset, string?.filter(Char::isDigit).orEmpty(), attr)
        }

        override fun replace(
            fb: FilterBypass,
            offset: Int,
            length: Int,
            text: String?,
            attrs: AttributeSet?,
        ) {
            fb.replace(offset, length, text?.filter(Char::isDigit).orEmpty(), attrs)
        }
    }

    private object UppercaseFilter : DocumentFilter() {
        override fun insertString(
            fb: FilterBypass,
            offset: Int,
            string: String?,
            attr: AttributeSet?,
        ) {
            fb.insertString(offset, string.orEmpty().uppercase(), attr)
        }

        override fun replace(
            fb: FilterBypass,
            offset: Int,
            length: Int,
            text: String?,
            attrs: AttributeSet?,
        ) {
            fb.replace(offset, length, text.orEmpty().uppercase(), attrs)
        }
    }

    @TestFactory
    fun rawSwing() = DocumentFilterFixture.rawSwingTests()

    @TestFactory
    fun counts() = DocumentFilterFixture.countTests()

    @Test
    fun filterIsInstalledOnTheDocument() = runComposeSwingTest {
        setContent {
            val state = rememberDocumentState("")
            TextField(state = state, modifier = SwingModifier.documentFilter(DigitsOnlyFilter))
        }
        val document = onNodeOfType<JTextField>().fetch().document as AbstractDocument
        assertEquals(DigitsOnlyFilter, document.documentFilter, "the declared filter should reach the document")
    }

    // Covers the deprecated value form while it is supported.
    @Suppress("DEPRECATION")
    @Test
    fun validInputPassesThroughTheFilter() = runComposeSwingTest {
        var text by mutableStateOf("")
        val reported = mutableListOf<String>()
        setContent {
            TextField(
                value = text,
                onValueChange = {
                    reported += it
                    text = it
                },
                modifier = SwingModifier.documentFilter(DigitsOnlyFilter),
            )
        }
        val field = onNodeOfType<JTextField>().fetch()
        field.document.insertString(0, "123", null)
        awaitIdle()

        assertEquals("123", field.text, "valid input should reach the field unchanged")
        assertEquals("123", reported.last(), "onValueChange should report the valid input")
    }

    @Test
    fun invalidCharactersAreGatedOut() = runComposeSwingTest {
        setContent {
            val state = rememberDocumentState("")
            TextField(state = state, modifier = SwingModifier.documentFilter(DigitsOnlyFilter))
        }
        val field = onNodeOfType<JTextField>().fetch()
        field.document.insertString(0, "a1b2c3", null)
        awaitIdle()

        assertEquals("123", field.text, "the filter should keep the digits and drop the letters")
    }

    @Test
    fun clearingTheFilterRestoresUnfilteredEditing() = runComposeSwingTest {
        var filtered by mutableStateOf(true)
        setContent {
            val state = rememberDocumentState("")
            TextField(
                state = state,
                modifier = SwingModifier.documentFilter(if (filtered) DigitsOnlyFilter else null),
            )
        }
        val document = onNodeOfType<JTextField>().fetch().document as AbstractDocument
        assertEquals(DigitsOnlyFilter, document.documentFilter, "the filter should be installed while present")

        filtered = false
        awaitIdle()
        assertNull(document.documentFilter, "clearing the modifier should remove the document filter")

        val field = onNodeOfType<JTextField>().fetch()
        field.document.insertString(0, "abc", null)
        awaitIdle()
        assertEquals("abc", field.text, "previously rejected characters should now land unfiltered")
    }

    @Test
    fun removingTheModifierRestoresThePreInstallFilter() = runComposeSwingTest {
        var filtering by mutableStateOf(false)
        setContent {
            val state = rememberDocumentState("")
            TextField(
                state = state,
                modifier = if (filtering) SwingModifier.documentFilter(DigitsOnlyFilter) else SwingModifier,
            )
        }
        val document = onNodeOfType<JTextField>().fetch().document as AbstractDocument
        // A filter the caller installed on the document itself, outside the modifier chain.
        document.documentFilter = UppercaseFilter

        filtering = true
        awaitIdle()
        assertSame(DigitsOnlyFilter, document.documentFilter, "the modifier should take over the document's filter")

        filtering = false
        awaitIdle()
        assertSame(
            UppercaseFilter,
            document.documentFilter,
            "leaving the modifier should hand the document back the filter it had before install",
        )

        val field = onNodeOfType<JTextField>().fetch()
        field.document.insertString(0, "ab", null)
        awaitIdle()
        assertEquals("AB", field.text, "the restored filter should gate edits again")
    }

    @Test
    fun theModifierTakesOverAFilterAlreadyOnTheDocumentFromTheFirstComposition() = runComposeSwingTest {
        var filtering by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JTextField().apply { (document as AbstractDocument).documentFilter = UppercaseFilter } },
                modifier = if (filtering) SwingModifier.documentFilter(DigitsOnlyFilter) else SwingModifier,
            )
        }
        val field = onNodeOfType<JTextField>().fetch()

        // The modifier is present on the very first composition, so it gates the first edit too - the
        // filter the document already carried never gets to run.
        field.document.insertString(0, "a1b2c3", null)
        awaitIdle()
        assertEquals("123", field.text, "the modifier's filter should already be active on the first composition")

        filtering = false
        awaitIdle()

        // Leaving the modifier chain hands the document back the filter it carried before the modifier ever
        // attached.
        val position = field.text.length
        field.document.insertString(position, "ab", null)
        awaitIdle()
        assertEquals(
            "123AB",
            field.text,
            "removing the modifier should restore the filter the document carried before it attached",
        )
    }

    @Test
    fun aDocumentSwapKeepsTheFilterActive() = runComposeSwingTest {
        var contentType by mutableStateOf("text/plain")
        setContent {
            EditorPane(
                markup = "",
                onLinkActivate = {},
                modifier = SwingModifier.documentFilter(DigitsOnlyFilter),
                contentType = contentType,
            )
        }
        val pane = onNodeOfType<JEditorPane>().fetch()
        val before = pane.document as AbstractDocument
        assertSame(DigitsOnlyFilter, before.documentFilter, "the filter should start on the original document")

        // Switching content type installs a fresh document; the filter must follow onto it rather
        // than being left behind on the old one.
        contentType = "text/html"
        awaitIdle()
        val after = onNodeOfType<JEditorPane>().fetch().document as AbstractDocument
        assertSame(DigitsOnlyFilter, after.documentFilter, "the filter should migrate onto the new document")
        assertNull(before.documentFilter, "the old document's filter must be released on the swap")

        after.insertString(0, "a1b2", null)
        awaitIdle()
        assertEquals(
            "12",
            after.getText(0, after.length),
            "the migrated filter should still gate edits on the new document",
        )
    }

    @Test
    fun aDocumentArrivingOnASwapIsHandedBackItsOwnFilter() = runComposeSwingTest {
        var filtering by mutableStateOf(false)
        var contentType by mutableStateOf("text/plain")
        setContent {
            EditorPane(
                markup = "",
                onLinkActivate = {},
                modifier = if (filtering) SwingModifier.documentFilter(DigitsOnlyFilter) else SwingModifier,
                contentType = contentType,
            )
        }
        // A filter on the first document, so the record the declaration takes there is one the second
        // document must not be handed.
        val first = onNodeOfType<JEditorPane>().fetch().document as AbstractDocument
        first.documentFilter = UppercaseFilter

        filtering = true
        awaitIdle()
        contentType = "text/html"
        awaitIdle()
        val second = onNodeOfType<JEditorPane>().fetch().document as AbstractDocument
        assertSame(UppercaseFilter, first.documentFilter, "the document being left keeps what it carried")
        assertSame(DigitsOnlyFilter, second.documentFilter, "the declaration follows onto the document that arrived")

        filtering = false
        awaitIdle()
        assertNull(
            second.documentFilter,
            "the document that arrived on the swap carried no filter, so it must be left with none",
        )
    }

    @Test
    fun aFormattedFieldRejectsTheDeclarationBecauseItsFormatterOwnsTheFilter() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                runComposeSwingTest {
                    setContent {
                        FormattedTextField(
                            value = 42,
                            onValueChange = {},
                            modifier = SwingModifier.documentFilter(DigitsOnlyFilter),
                        )
                    }
                }
            }

        assertTrue(
            "getDocumentFilter" in failure.message.orEmpty(),
            "the message should name the formatter method that owns the filter, but was: ${failure.message}",
        )
    }

    @Test
    fun aDocumentThatIsNotAnAbstractDocumentIsRefusedAtAttach() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                runComposeSwingTest {
                    setContent {
                        SwingNode(
                            factory = { JTextField().apply { document = OpaqueDocument(PlainDocument()) } },
                            modifier = SwingModifier.documentFilter(DigitsOnlyFilter),
                        )
                    }
                }
            }

        val message = failure.message.orEmpty()
        assertTrue(
            "OpaqueDocument" in message && "AbstractDocument such as PlainDocument" in message &&
                "remove documentFilter" in message,
            "the message should name the document class and the remedy, but was: $message",
        )
    }

    @Test
    fun aSwapToADocumentThatIsNotAnAbstractDocumentIsReportedAndLaterListenersStillRun() = runComposeSwingTest {
        val before = PlainDocument()
        setContent {
            SwingNode(
                factory = { JTextField(before, null, 0) },
                modifier = SwingModifier.documentFilter(DigitsOnlyFilter),
            )
        }
        val field = onNodeOfType<JTextField>().fetch()
        val seenByLaterListener = mutableListOf<Document>()
        field.addPropertyChangeListener("document") { seenByLaterListener += field.document }
        val reported = mutableListOf<Throwable>()
        val thread = Thread.currentThread()
        val previousHandler = thread.uncaughtExceptionHandler
        thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, failure -> reported += failure }
        val opaque = OpaqueDocument(PlainDocument())
        try {
            field.document = opaque
        } finally {
            thread.uncaughtExceptionHandler = previousHandler
        }

        assertSame(opaque, field.document, "the component should keep the document that was set")
        assertEquals(listOf<Document>(opaque), seenByLaterListener, "listeners after the modifier's should run")
        assertNull(before.documentFilter, "the document that was left should be released")
        assertEquals(1, reported.size, "the refusal should reach the uncaught-exception handler once")
        assertTrue(
            reported.single() is IllegalArgumentException && "OpaqueDocument" in reported.single().message.orEmpty(),
            "the reported failure should be the refusal naming the document, but was: ${reported.single()}",
        )

        val next = PlainDocument()
        field.document = next
        assertSame(DigitsOnlyFilter, next.documentFilter, "a later AbstractDocument should get the filter again")
    }
}
