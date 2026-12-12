// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.mockk.every
import io.mockk.mockk
import org.jetbrains.compose.swing.components.modifier.listener.hyperlinkListener
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.fixtures.components.text.EditorPaneFixture
import org.jetbrains.compose.swing.fixtures.components.text.EditorPaneStateFixture
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.rawSwingTests
import org.jetbrains.compose.swing.test.SwingMatcher.Companion.isEditable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.assertTreeMatches
import org.jetbrains.compose.swing.test.interaction.performTextReplacement
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.TestFactory
import java.awt.Color
import java.io.Reader
import java.net.URI
import java.net.URL
import javax.swing.JEditorPane
import javax.swing.JTextPane
import javax.swing.event.DocumentListener
import javax.swing.event.HyperlinkEvent
import javax.swing.event.HyperlinkListener
import javax.swing.text.DefaultEditorKit
import javax.swing.text.Document
import javax.swing.text.StyledEditorKit
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Behavioral coverage for the markup-rendering [EditorPane] and the value-based [TextPane]. Each test
 * asserts the rendered Swing state - the document the declared source was parsed into, the content
 * type, editability - and the link events the pane publishes, driven through the public API and read
 * back from the live component.
 */
class EditorTextPaneTest {
    @Test
    fun anUndeclaredEditorPaneIsTheWidgetsOwn() = runComposeSwingTest {
        setContent { EditorPane(state = rememberDocumentState()) }
        onNodeOfType<JEditorPane>().assertTreeMatches(JEditorPane())
    }

    @Test
    fun anUndeclaredTextPaneIsTheWidgetsOwn() = runComposeSwingTest {
        setContent { TextPane(state = rememberDocumentState(remember { StyledEditorKit() }, "")) }
        onNodeOfType<JTextPane>().assertTreeMatches(JTextPane())
    }

    @Test
    fun editorPaneReRendersWhenTheMarkupChanges() = runComposeSwingTest {
        var markup by mutableStateOf("<p>before</p>")
        setContent { EditorPane(markup = markup, onLinkActivate = {}, contentType = "text/html") }
        awaitIdle()
        mainClock.autoAdvance = false

        val pane = onNodeOfType<JEditorPane>()
        pane.assertProperty(true, "the pane renders the declared markup") { document.textContains("before") }
        val paneBefore = onNodeOfType<JEditorPane>().fetch()

        markup = "<p>after</p>"
        awaitIdle()

        pane.assertProperty(true, "publishing a declaration is not itself what renders it") {
            document.textContains("before")
        }

        mainClock.advanceTimeByFrame()
        assertSame(paneBefore, onNodeOfType<JEditorPane>().fetch(), "the component is updated in place, not rebuilt")

        pane.assertProperty(true, "the pass declaring the markup should render it") { document.textContains("after") }
        pane.assertProperty(false, "the previous content is replaced") { document.textContains("before") }
    }

    @Test
    fun editorPaneReRendersItsMarkupUnderANewContentType() = runComposeSwingTest {
        var html by mutableStateOf(false)
        setContent {
            EditorPane(
                markup = "<b>keep me</b>",
                onLinkActivate = {},
                contentType = if (html) "text/html" else "text/plain",
            )
        }

        onNodeOfType<JEditorPane>().assertProperty("<b>keep me</b>", "plain text holds the markup as characters") {
            document.getText(0, 14)
        }

        // A content type brings the kit's own empty document with it, so the markup has to be rendered
        // into that document again even though the declaration itself did not change.
        html = true
        awaitIdle()

        val pane = onNodeOfType<JEditorPane>()
        pane.assertProperty(true, "the markup is rendered under the new content type") {
            document.textContains("keep me")
        }
    }

    @Test
    fun aContentTypeNoKitIsRegisteredForIsReported() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                runComposeSwingTest {
                    setContent {
                        EditorPane(markup = "<h2>Title</h2>", onLinkActivate = {}, contentType = "text/x-nothing")
                    }
                }
            }

        // Falling back to plain text would render the markup as the characters that spell it, silently.
        assertTrue(
            failure.message.orEmpty().contains("text/x-nothing"),
            "the refusal names the content type nothing is registered for: ${failure.message}",
        )
    }

    @Test
    fun aContentTypeCarryingParametersNamesTheKitOfItsMediaType() = runComposeSwingTest {
        setContent {
            EditorPane(markup = "<h2>Title</h2>", onLinkActivate = {}, contentType = "text/html; charset=UTF-8")
        }

        // The kit registry is keyed by media type alone, so the parameters are dropped before the lookup.
        val pane = onNodeOfType<JEditorPane>()
        pane.assertProperty(true, "the parameters name a charset, not another language") { document is HTMLDocument }
        pane.assertProperty(true, "the markup is rendered through the HTML kit") { document.textContains("Title") }
    }

    @Test
    fun aMarkupChangeKeepsTheDocumentOfAKitRegisteredUnderAnAliasedMediaType() = runComposeSwingTest {
        // A kit answers with the media type it calls itself, which need not be the one it is registered
        // under: application/rtf yields the kit that reports text/rtf. Installing the kit the pane
        // already holds would bring a fresh document with it and drop what is rendered, so the pane is
        // held to the source having changed and the kit not.
        var markup by mutableStateOf("{\\rtf1 before}")
        setContent { EditorPane(markup = markup, onLinkActivate = {}, contentType = "application/rtf") }

        val before = onNodeOfType<JEditorPane>().fetch().document

        markup = "{\\rtf1 after}"
        awaitIdle()

        val pane = onNodeOfType<JEditorPane>().fetch()
        assertSame(before, pane.document, "only the source changed, so the document it is read into stands")
        assertTrue(pane.document.textContains("after"), "the changed markup is rendered")
    }

    @Test
    fun aRenderedEditorPaneIsNotEditable() = runComposeSwingTest {
        setContent { EditorPane(markup = "read me", onLinkActivate = {}) }

        // A rendered pane holds only what is declared.
        onNodeOfType<JEditorPane>().assert(isEditable(false))
    }

    @Test
    fun activatingALinkReportsItsRawHref() = runComposeSwingTest {
        val reported = mutableListOf<String>()
        setContent {
            EditorPane(
                markup = "<p><a href=\"/q3/details\">details</a></p>",
                onLinkActivate = { reported += it },
                contentType = "text/html",
            )
        }

        val pane = onNodeOfType<JEditorPane>().fetch()
        pane.fireHyperlinkUpdate(hyperlinkEvent(pane, HyperlinkEvent.EventType.ACTIVATED, "/q3/details"))

        assertEquals(listOf("/q3/details"), reported, "an activated link is reported once, as its raw href")
    }

    @Test
    fun hoveringALinkIsNotAnActivation() = runComposeSwingTest {
        val reported = mutableListOf<String>()
        setContent {
            EditorPane(
                markup = "<p><a href=\"/q3\">details</a></p>",
                onLinkActivate = { reported += it },
                contentType = "text/html",
            )
        }

        val pane = onNodeOfType<JEditorPane>().fetch()
        pane.fireHyperlinkUpdate(hyperlinkEvent(pane, HyperlinkEvent.EventType.ENTERED, "/q3"))
        pane.fireHyperlinkUpdate(hyperlinkEvent(pane, HyperlinkEvent.EventType.EXITED, "/q3"))

        assertEquals(emptyList(), reported, "entering and leaving a link is not activating it")
    }

    @Test
    fun aRawHyperlinkListenerHearsEveryLinkEvent() = runComposeSwingTest {
        val seen = mutableListOf<HyperlinkEvent.EventType>()
        val listener = HyperlinkListener { seen += it.eventType }
        setContent {
            EditorPane(
                markup = "<p><a href=\"/q3\">details</a></p>",
                onLinkActivate = {},
                modifier = SwingModifier.hyperlinkListener(listener),
                contentType = "text/html",
            )
        }

        val pane = onNodeOfType<JEditorPane>().fetch()
        pane.fireHyperlinkUpdate(hyperlinkEvent(pane, HyperlinkEvent.EventType.ENTERED, "/q3"))
        pane.fireHyperlinkUpdate(hyperlinkEvent(pane, HyperlinkEvent.EventType.ACTIVATED, "/q3"))

        assertEquals(
            listOf(HyperlinkEvent.EventType.ENTERED, HyperlinkEvent.EventType.ACTIVATED),
            seen,
            "the raw listener hears hover as well as activation",
        )
    }

    @Test
    fun aBaseUrlIsWhatRelativeReferencesResolveAgainst() = runComposeSwingTest {
        var baseUrl: URL? by mutableStateOf(null)
        setContent {
            EditorPane(
                markup = "<p><a href=\"details\">details</a></p>",
                onLinkActivate = {},
                contentType = "text/html",
                baseUrl = baseUrl,
            )
        }

        onNodeOfType<JEditorPane>().assertProperty(
            null,
            "without a base there is nothing for a relative href to resolve against",
        ) { assertIs<HTMLDocument>(document, "expected an HTML document").base }

        baseUrl = URI("https://example.org/reports/").toURL()
        awaitIdle()

        val pane = onNodeOfType<JEditorPane>()
        pane.assertProperty(
            "https://example.org/reports/",
            "the declared base is what the document resolves against",
        ) { assertIs<HTMLDocument>(document, "expected an HTML document").base.toString() }
        pane.assertProperty(true, "the markup is rendered again under the new base") {
            document.textContains("details")
        }
    }

    @Test
    fun aRecompositionWithAnEqualBaseUrlLeavesTheDocumentAloneButAChangedOneReRenders() = runComposeSwingTest {
        // never-resolved.invalid never answers a DNS lookup. If RenderedSource ever compared baseUrl
        // itself rather than its string form, java.net.URL.equals would resolve this host on the event
        // dispatch thread and this test would hang instead of finishing. neverEqualPolicy forces the
        // reassignments below to be seen even where the new URL is equal in string form to the old one,
        // without the state itself calling URL.equals to find that out.
        var baseUrl by mutableStateOf(URI("http://never-resolved.invalid/docs/").toURL(), neverEqualPolicy())
        setContent {
            EditorPane(markup = "<p>hello</p>", onLinkActivate = {}, contentType = "text/html", baseUrl = baseUrl)
        }

        val document = onNodeOfType<JEditorPane>().fetch().document
        var edits = 0
        val listener = mockk<DocumentListener>(relaxed = true)
        every { listener.insertUpdate(any()) } answers { edits++ }
        every { listener.removeUpdate(any()) } answers { edits++ }
        document.addDocumentListener(listener)

        baseUrl = URI("http://never-resolved.invalid/docs/").toURL()
        awaitIdle()
        assertEquals(0, edits, "a recomposition with a baseUrl equal in string form leaves the document alone")

        baseUrl = URI("http://never-resolved.invalid/other/").toURL()
        awaitIdle()
        assertTrue(edits > 0, "changing only the baseUrl re-renders the document")
        onNodeOfType<JEditorPane>().assertProperty(
            "http://never-resolved.invalid/other/",
            "the new base is written into the document",
        ) { assertIs<HTMLDocument>(this.document, "expected an HTML document").base.toString() }
    }

    @Test
    fun renderedEditorPaneWithKitAppliesChangingMarkupWithoutEffect() = runComposeSwingTest {
        var kit by mutableStateOf(HeadingKit("#112233"))
        var markup by mutableStateOf("<h1>First</h1><a href='https://example.test/1'>One</a>")
        val activated = mutableListOf<String>()
        setContent {
            EditorPane(
                markup = markup,
                onLinkActivate = { activated += it },
                kit = kit,
            )
        }

        val pane = onNodeOfType<JEditorPane>().fetch()
        val initialDoc = assertIs<HTMLDocument>(pane.document)
        assertSame(kit, pane.editorKit, "the caller's kit must be installed on the pane")
        assertTrue(initialDoc.textContains("First"))
        assertFalse(initialDoc.textContains("<h1>"))

        markup = "<h1>Second</h1><a href='https://example.test/2'>Two</a>"
        awaitIdle()

        assertSame(pane, onNodeOfType<JEditorPane>().fetch(), "pane identity must be preserved")
        assertSame(initialDoc, pane.document, "document identity must be preserved across markup changes")
        assertTrue(initialDoc.textContains("Second"))
        assertFalse(initialDoc.textContains("First"))
        val styles = initialDoc.styleSheet
        assertEquals(Color(0x112233), styles.getForeground(styles.getRule("h1")))
        val link = initialDoc.getIterator(HTML.Tag.A)
        val href = link.attributes.getAttribute(HTML.Attribute.HREF).toString()
        assertEquals("https://example.test/2", href)
        pane.fireHyperlinkUpdate(hyperlinkEvent(pane, HyperlinkEvent.EventType.ACTIVATED, href))
        assertEquals(listOf("https://example.test/2"), activated)

        kit = HeadingKit("#ff0000")
        awaitIdle()
        assertSame(pane, onNodeOfType<JEditorPane>().fetch())
        assertSame(kit, pane.editorKit)
        val replacement = assertIs<HTMLDocument>(pane.document)
        assertNotSame(initialDoc, replacement)
        assertTrue(replacement.textContains("Second"))
        assertEquals(Color.RED, replacement.styleSheet.getForeground(replacement.styleSheet.getRule("h1")))
    }

    @Test
    fun aCallerKitFailureIsReportedAndTheNextMarkupStillRenders() = runComposeSwingTest {
        val failure = IllegalStateException("Kit failed")
        val kit =
            object : DefaultEditorKit() {
                override fun read(
                    input: Reader,
                    doc: Document,
                    pos: Int,
                ) {
                    super.read(input, doc, pos)
                    if (doc.textContains("bad")) throw failure
                }
            }
        var markup by mutableStateOf("first")
        setContent { EditorPane(markup, {}, kit) }

        markup = "bad"
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitIdle() })

        markup = "recovered"
        awaitIdle()
        onNodeOfType<JEditorPane>().assertTextEquals("recovered")
    }

    @Test
    fun textPaneRendersValueAndReportsEdits() = runComposeSwingTest {
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState(remember { StyledEditorKit() }, "hello")
            TextPane(state = state)
        }
        val pane = onNodeOfType<JTextPane>()
        pane.assertTextEquals("hello")

        pane.performTextReplacement("world")
        assertEquals("world", state.text.toString(), "the state should report the edited text")
        pane.assertTextEquals("world")
    }

    @TestFactory
    fun editorPaneRawSwing() = EditorPaneFixture.rawSwingTests()

    @TestFactory
    fun editorPaneStateRawSwing() = EditorPaneStateFixture.rawSwingTests()

    @TestFactory
    fun editorPaneStateCounts() = EditorPaneStateFixture.countTests()

    private fun Document.textContains(text: String): Boolean = getText(0, length).contains(text)

    // A link event as the HTML kit publishes one: the raw href as the description, and the URL it
    // resolves to against the document's base - null where the two do not make one.
    private fun hyperlinkEvent(
        pane: JEditorPane,
        type: HyperlinkEvent.EventType,
        href: String,
    ): HyperlinkEvent {
        val base = (pane.document as? HTMLDocument)?.base
        return HyperlinkEvent(pane, type, base?.let { URI(it.toString()).resolve(href).toURL() }, href)
    }
}
