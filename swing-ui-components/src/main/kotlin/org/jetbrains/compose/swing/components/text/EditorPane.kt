// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("TextComponentsKt")

package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.jetbrains.annotations.Nls
import org.jetbrains.compose.swing.annotations.ContentType
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.components.modifier.listener.hyperlinkListener
import org.jetbrains.compose.swing.components.style.EditorPanes
import org.jetbrains.compose.swing.components.style.TextPanes
import org.jetbrains.compose.swing.components.style.TextStyleScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.SwingStyleKind
import org.jetbrains.compose.swing.style.nestingStyleKind
import org.jetbrains.compose.swing.style.styleable
import java.net.URL
import javax.swing.JEditorPane
import javax.swing.JTextPane
import javax.swing.event.HyperlinkEvent
import javax.swing.text.EditorKit
import javax.swing.text.html.HTMLDocument

/**
 * Rendered markup: [markup] is source written in the language [contentType] names, and the
 * `JEditorPane` shows what the kit registered for that content type makes of it, so
 * `EditorPane("<h1>Report</h1>", { href -> open(href) }, contentType = "text/html")` renders a
 * heading rather than the characters that spell one.
 *
 * The pane renders and does not report: it holds no text the caller does not declare, and the user
 * cannot type into it. To let the user author rich text, drive a pane with a [DocumentState] through
 * the [state][EditorPane] overload, which owns the document and reports what is typed into it.
 *
 * A link the user activates is reported to [onLinkActivate] as the raw `href`, and nothing is opened -
 * where the link leads is the caller's to decide. [baseUrl] is the HTML document's base: what relative
 * references in the source, `href` and `<img src>` alike, resolve against, and without one they resolve
 * against nothing. A base reaches only a content type that renders into an HTML document, a kit whose
 * model holds no base having nothing to resolve against in the first place.
 *
 * @param markup the source, written in [contentType]'s language, the pane renders
 * @param onLinkActivate callback invoked with the raw `href` of a link the user activates
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param contentType the MIME type naming the kit that parses and renders [markup] (a [ContentType]
 *   MIME string); `text/plain` by default, which shows the source as written
 * @param baseUrl the location relative references in HTML [markup] resolve against; `null` by default
 * @throws IllegalArgumentException if no editor kit is registered for [contentType].
 * @see EditorPane the [DocumentState]-driven overload, for text the user authors
 * @see javax.swing.JEditorPane
 */
@Composable
public fun EditorPane(
    markup: @Nls String,
    onLinkActivate: (String) -> Unit,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextStyleScope> = SwingStyle,
    @ContentType contentType: String = "text/plain",
    baseUrl: URL? = null,
) {
    // The kit is held across recompositions so the pane can tell the one it already has from a new one:
    // the registry clones per call, and a pane asked for its content type answers with what its kit calls
    // itself, which need not be the type it was registered under - `application/rtf` reports `text/rtf`.
    val kit = remember(contentType) { editorKitFor(contentType) }
    RenderedPaneNode(
        markup = markup,
        modifier =
            modifier.hyperlinkListener { event ->
                if (event.eventType == HyperlinkEvent.EventType.ACTIVATED) onLinkActivate(event.description)
            },
        style = style,
        kit = kit,
        baseUrl = baseUrl,
    )
}

/**
 * Rendered markup: [markup] is source written in [kit]'s language, and the `JEditorPane` renders
 * it through [kit]. Reach for this over the [contentType][EditorPane] overload when the kit is
 * configured - a style sheet of your own, a custom parser, or a kit class the registry does not name.
 *
 * The pane renders and does not report: it holds no text the caller does not declare, and the user
 * cannot type into it. To let the user author rich text, drive a pane with a [DocumentState] through
 * the [state][EditorPane] overload, which owns the document and reports what is typed into it.
 *
 * Keep [kit] stable across recompositions (for example in a `remember`): switching to a different
 * [EditorKit] instance installs the new kit on the pane and replaces its document with the new kit's
 * default document.
 *
 * A link the user activates is reported to [onLinkActivate] as the raw `href`, and nothing is opened -
 * where the link leads is the caller's to decide. [baseUrl] resolves relative references in HTML
 * markup.
 *
 * @param markup the source, written in [kit]'s language, the pane renders
 * @param onLinkActivate callback invoked with the raw `href` of a link the user activates
 * @param kit the editor kit that parses and renders [markup]
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param baseUrl the location relative references in HTML [markup] resolve against; `null` by default
 * @see EditorPane the [DocumentState]-driven overload, for text the user authors
 * @see javax.swing.JEditorPane
 */
@Composable
public fun EditorPane(
    markup: @Nls String,
    onLinkActivate: (String) -> Unit,
    kit: EditorKit,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextStyleScope> = SwingStyle,
    baseUrl: URL? = null,
) {
    RenderedPaneNode(
        markup = markup,
        modifier =
            modifier.hyperlinkListener { event ->
                if (event.eventType == HyperlinkEvent.EventType.ACTIVATED) onLinkActivate(event.description)
            },
        style = style,
        kit = kit,
        baseUrl = baseUrl,
    )
}

/**
 * The `JEditorPane` node the rendering [EditorPane] renders; [modifier] already carries the
 * pane's link wiring.
 *
 * Inlined into its caller, so it shares the caller's restart scope.
 */
@Suppress("NOTHING_TO_INLINE")
@Composable
private inline fun RenderedPaneNode(
    markup: @Nls String,
    modifier: SwingModifier,
    style: SwingStyle<TextStyleScope>,
    kit: EditorKit,
    baseUrl: URL?,
) {
    SwingNode(
        factory = { JEditorPane() },
        modifier = modifier.styleable(EditorPaneKind, style),
        update = {
            // A JEditorPane publishes link events only while it is not editable, so this pane is fixed
            // non-editable.
            set(false) { this.isEditable = it }
            set(RenderedSource(kit, baseUrl, markup)) { source ->
                // Installing a kit brings its own empty document with it, so the base and the source are
                // written into whichever document the pane is left holding. The three are pushed together
                // for that reason: a change to any one of them re-renders all three.
                report {
                    if (this.editorKit !== source.kit) this.editorKit = source.kit
                    (document as? HTMLDocument)?.base = source.baseUrl
                    this.text = source.markup
                }
            }
        },
    )
}

/**
 * The source a rendered [EditorPane] shows: the kit reading its language, base location, and markup.
 *
 * Equality compares [baseUrl] by its external form rather than as a `URL`: `URL.equals` resolves the
 * host to compare addresses, a blocking DNS lookup this class must not trigger on every
 * recomposition's equality check. The kit is compared by identity, not structurally - the registry
 * clones a fresh kit per call, so two renders of the same content type never share an instance to
 * compare equal by.
 */
private class RenderedSource(
    val kit: EditorKit,
    val baseUrl: URL?,
    val markup: @Nls String,
) {
    private val baseHref = baseUrl?.toExternalForm()

    override fun equals(other: Any?): Boolean =
        other is RenderedSource && kit === other.kit && baseHref == other.baseHref && markup == other.markup

    override fun hashCode(): Int = 31 * (31 * System.identityHashCode(kit) + baseHref.hashCode()) + markup.hashCode()
}

/**
 * An [EditorPane] driven by a [DocumentState]. The pane renders the state's own document, so text
 * typed into the pane and edits made through the state are the same content, and the caret is kept
 * two-way with [DocumentState.selection]. The state is the single source of truth; there is no
 * `onValueChange`.
 *
 * The pane renders the state's document through the editor kit the state was built with, so markup is
 * rendered rather than shown as the characters that spell it:
 * ```
 * EditorPane(state = rememberDocumentState("<h1>Report</h1>", contentType = "text/html"))
 * ```
 * A state that adopted a document without naming a kit is rendered through the pane's own, plain text.
 *
 * With [editable] the pane is Swing's rich-text editor: the user authors the rendered content, and what
 * they write is the state's own text. Hyperlinks in an HTML document are live only while the pane is
 * not editable.
 *
 * @param state the hoistable text state the pane renders and drives.
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param editable whether the user can type into the pane; `true` by default
 * @see javax.swing.JEditorPane
 */
@Composable
public fun EditorPane(
    state: DocumentState,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextStyleScope> = SwingStyle,
    editable: Boolean = true,
) {
    SwingNode(
        factory = { JEditorPane() },
        modifier = modifier.documentStateBinding(state).styleable(EditorPaneKind, style),
        update = {
            // Install the kit before binding the document: a kit brings its own default document with
            // it, so whichever goes in second is what the pane is left holding. Update blocks run in
            // recorded order and the modifier is applied last, so the binding element installs the
            // state's document over the kit's default once the kit is in place.
            set(state.editorKit) { kit ->
                if (kit == null) this.contentType = "text/plain" else this.editorKit = kit
            }
            set(editable) { this.isEditable = it }
        },
    )
}

/**
 * A [TextPane] driven by a [DocumentState]. The pane renders the state's own document, so text typed
 * into the pane and edits made through the state are the same content, and the caret is kept two-way
 * with [DocumentState.selection]. The state is the single source of truth; there is no
 * `onValueChange`.
 *
 * A `JTextPane` renders a styled document, so [state] must wrap a `StyledDocument` - the model
 * `rememberDocumentState(contentType = "text/rtf")` builds.
 *
 * @param state the hoistable text state, over a `StyledDocument`, the pane renders and drives.
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param editable whether the user can type into the pane; `true` by default
 * @see javax.swing.JTextPane
 */
@Composable
public fun TextPane(
    state: DocumentState,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextStyleScope> = SwingStyle,
    editable: Boolean = true,
) {
    SwingNode(
        factory = { JTextPane() },
        modifier = modifier.documentStateBinding(state).styleable(TextPaneKind, style),
        update = {
            set(editable) { this.isEditable = it }
        },
    )
}

/** [TextStyleScope] for EditorPane styles. No component state is supplied. */
@SwingComponentLibraryApi
public val EditorPaneKind: SwingStyleKind<TextStyleScope, Unit> =
    nestingStyleKind<TextStyleScope, Unit>({ base, _ -> object : TextStyleScope, ComponentStyleScope by base {} }) {
        applyNestedStyle(EditorPanes)
    }

/** [TextStyleScope] for TextPane styles. No component state is supplied. */
@SwingComponentLibraryApi
public val TextPaneKind: SwingStyleKind<TextStyleScope, Unit> =
    nestingStyleKind<TextStyleScope, Unit>({ base, _ -> object : TextStyleScope, ComponentStyleScope by base {} }) {
        applyNestedStyle(TextPanes)
    }
