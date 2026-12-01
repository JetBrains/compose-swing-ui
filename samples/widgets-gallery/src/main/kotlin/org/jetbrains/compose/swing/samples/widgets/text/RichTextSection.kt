// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.samples.widgets.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.components.modifier.listener.hyperlinkListener
import org.jetbrains.compose.swing.components.text.EditorPane
import org.jetbrains.compose.swing.components.text.TextArea
import org.jetbrains.compose.swing.components.text.TextPane
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.foundation.layout.ColumnScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.samples.widgets.ExampleCard
import org.jetbrains.compose.swing.samples.widgets.SectionColumn
import org.jetbrains.compose.swing.samples.widgets.SectionHeading
import org.jetbrains.compose.swing.style.enabled
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.tooling.Preview
import java.awt.Dimension
import java.net.URI
import javax.swing.event.HyperlinkEvent
import javax.swing.event.HyperlinkListener
import javax.swing.text.StyledEditorKit

// The rich-text editors. Markup and the rendering of it are two different things, so they get a card
// each: a source area above the pane that renders what it holds, then a pane over an HTML document
// state, where the rendered content itself is what the user types into. TextPane is driven by a
// DocumentState, the state holding the document the pane renders.
@Preview
@Composable
internal fun RichTextSection() {
    SectionColumn {
        SectionHeading("Rich text")
        MarkupPreviewCard()
        RichTextEditorCard()
        BaseUrlCard()
        TextPaneCard()
        TextPaneStateCard()
    }
}

@Composable
private fun ColumnScope.MarkupPreviewCard() {
    ExampleCard("EditorPane (source and rendered preview)") {
        var markup by remember {
            mutableStateOf(
                "<h2>Hello</h2><p>Edit the source and watch it render. " +
                    "Activate the <a href=\"https://example.org/docs\">link</a> - nothing opens, the " +
                    "href is simply reported.</p>",
            )
        }
        var activated by remember { mutableStateOf("nothing yet") }

        Label("Source")
        ScrollPane(style = { preferredSize(Dimension(360, 90)) }) {
            Viewport {
                TextArea(
                    value = markup,
                    onValueChange = { markup = it },
                    lineWrap = true,
                )
            }
        }
        Label("Rendered")
        ScrollPane(style = { preferredSize(Dimension(360, 120)) }) {
            Viewport {
                EditorPane(
                    markup = markup,
                    onLinkActivate = { activated = it },
                    contentType = "text/html",
                )
            }
        }
        Label("Link activated: $activated")
    }
}

@Composable
private fun ColumnScope.RichTextEditorCard() {
    ExampleCard("EditorPane (rich text the user authors)") {
        val notes =
            rememberDocumentState(
                "<h2>Notes</h2><p>Type into the <b>rendered</b> content.</p>",
                contentType = "text/html",
            )
        var editable by remember { mutableStateOf(true) }

        CheckBox(text = "Editable", checked = editable, onCheckedChange = { editable = it })
        ScrollPane(style = { preferredSize(Dimension(360, 120)) }) {
            Viewport { EditorPane(state = notes, editable = editable) }
        }
        Label("Length: ${notes.text.length}   Undo available: ${if (notes.canUndo) "yes" else "no"}")
    }
}

@Composable
private fun ColumnScope.BaseUrlCard() {
    ExampleCard("EditorPane (baseUrl + raw hyperlinkListener)") {
        var lastEvent by remember { mutableStateOf("nothing yet") }
        val baseUrl = remember { URI("https://example.org/docs/").toURL() }
        // The raw listener reaches every link event a pane publishes and the resolved URL, where
        // onLinkActivate reports only the activated one's raw href.
        val listener =
            remember {
                HyperlinkListener { event ->
                    val kind =
                        when (event.eventType) {
                            HyperlinkEvent.EventType.ACTIVATED -> "activated"
                            HyperlinkEvent.EventType.ENTERED -> "entered"
                            else -> "exited"
                        }
                    lastEvent = "$kind ${event.url?.toString() ?: event.description}"
                }
            }
        EditorPane(
            markup =
                """<p>The relative link below resolves against the base "$baseUrl": """ +
                    """<a href="guide.html">guide.html</a></p>""",
            onLinkActivate = {},
            modifier = SwingModifier.hyperlinkListener(listener),
            contentType = "text/html",
            baseUrl = baseUrl,
        )
        Label("Last link event: $lastEvent")
    }
}

@Composable
private fun ColumnScope.TextPaneCard() {
    ExampleCard("TextPane") {
        val notes = rememberDocumentState(remember { StyledEditorKit() }, "A styled-document editor.\nType here.")
        var editable by remember { mutableStateOf(true) }

        CheckBox(text = "Editable", checked = editable, onCheckedChange = { editable = it })
        ScrollPane(style = { preferredSize(Dimension(360, 100)) }) {
            Viewport { TextPane(state = notes, editable = editable) }
        }
        Label("Length: ${notes.text.length}")
    }
}

@Composable
private fun ColumnScope.TextPaneStateCard() {
    ExampleCard("TextPane (DocumentState)") {
        val state =
            rememberDocumentState(
                """{\rtf1\ansi\deff0 {\b A styled document} driven by state.\par """ +
                    """Edits here go through the undo manager.}""",
                contentType = "text/rtf",
            )
        Button("Undo", onClick = state::undo, style = { enabled(state.canUndo) })
        ScrollPane(style = { preferredSize(Dimension(360, 100)) }) {
            Viewport { TextPane(state = state) }
        }
        Label("Length: ${state.text.length}")
    }
}
