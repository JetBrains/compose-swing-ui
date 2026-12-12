// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("TextComponentsKt")

package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import org.jetbrains.annotations.Nls
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.components.style.TextAreas
import org.jetbrains.compose.swing.components.style.TextStyleScope
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.MirrorState
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.rememberMirrorState
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.SwingStyleKind
import org.jetbrains.compose.swing.style.nestingStyleKind
import org.jetbrains.compose.swing.style.styleable
import javax.swing.JTextArea

/**
 * Multiple lines of editable plain text. The `JTextArea` shows the text [value] declares, and every
 * edit reports the area's whole text through [onValueChange].
 *
 * This area is strictly controlled: text the area settles on that [onValueChange] does not answer with
 * a matching [value] is settled back onto the declared value on the very next pass, so the area never
 * ends up holding text the caller has not adopted. A callback that filters a keystroke rather than
 * adopting it leaves the caret where that keystroke would have gone.
 *
 * Replaced by the [DocumentState] overload ([TextArea]), which takes a [DocumentState] from
 * `rememberDocumentState`.
 *
 * @param value the current text value
 * @param onValueChange callback invoked with the area's new text when the area is edited; applying
 *   [value] is not itself reported
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param rows the preferred height in rows; the area is at least this tall, and `0`, the default,
 *   takes the height from the text it holds
 * @param columns the preferred width in columns; the area is at least this wide, and `0`, the default,
 *   takes the width from the text it holds
 * @param editable whether the user can type into the area; `true` by default
 * @param lineWrap whether lines too long for the area's width are wrapped onto the next line; `false`
 *   by default, so long lines run past the width
 * @param wrapStyleWord whether wrapped lines break at word boundaries rather than at character
 *   boundaries; `false` by default, and only consulted while [lineWrap] is on
 * @param tabSize the number of characters a tab expands to, `8` by default
 * @see TextArea the [DocumentState] overload that replaces this one
 * @see javax.swing.JTextArea
 */
@Deprecated(
    "Use the TextArea(state: DocumentState, ...) overload with a DocumentState from rememberDocumentState(text).",
)
@Composable
public fun TextArea(
    value: @Nls String,
    onValueChange: (@Nls String) -> Unit,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextStyleScope> = SwingStyle,
    rows: Int = 0,
    columns: Int = 0,
    editable: Boolean = true,
    lineWrap: Boolean = false,
    wrapStyleWord: Boolean = false,
    tabSize: Int = DEFAULT_TAB_SIZE,
) {
    val mirror = rememberMirrorState(value)
    TextAreaNode(
        value = value,
        mirror = mirror,
        modifier = modifier.onTextEdit(mirror, onValueChange),
        style = style,
        rows = rows,
        columns = columns,
        editable = editable,
        lineWrap = lineWrap,
        wrapStyleWord = wrapStyleWord,
        tabSize = tabSize,
    )
}

/**
 * The `JTextArea` node [TextArea] renders. [value] is settled through [declareText].
 *
 * Inlined into its caller, so it shares the caller's restart scope.
 */
@Suppress("NOTHING_TO_INLINE")
@Composable
private inline fun TextAreaNode(
    value: @Nls String,
    mirror: MirrorState<String>,
    modifier: SwingModifier,
    style: SwingStyle<TextStyleScope>,
    rows: Int,
    columns: Int,
    editable: Boolean,
    lineWrap: Boolean,
    wrapStyleWord: Boolean,
    tabSize: Int,
) {
    SwingNode(
        factory = { JTextArea(rows, columns) },
        modifier = modifier.styleable(TextAreaKind, style),
        update = {
            update(rows) {
                this.rows = it
                revalidate()
            }
            update(columns) {
                this.columns = it
                revalidate()
            }
            declareText(value, mirror)
            set(editable) { this.isEditable = it }
            set(lineWrap) { this.lineWrap = it }
            set(wrapStyleWord) { this.wrapStyleWord = it }
            set(tabSize) { this.tabSize = it }
        },
    )
}

/**
 * A [TextArea] driven by a [DocumentState]. The area renders the state's own document, so text typed
 * into the area and edits made through the state are the same content, and the caret is kept two-way
 * with [DocumentState.selection]. The state is the single source of truth; there is no
 * `onValueChange`.
 *
 * @param state the hoistable text state the area renders and drives.
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param rows the preferred height in rows; the area is at least this tall, and `0`, the default,
 *   takes the height from the text it holds
 * @param columns the preferred width in columns; the area is at least this wide, and `0`, the default,
 *   takes the width from the text it holds
 * @param editable whether the user can type into the area; `true` by default
 * @param lineWrap whether lines too long for the area's width are wrapped onto the next line; `false`
 *   by default, so long lines run past the width
 * @param wrapStyleWord whether wrapped lines break at word boundaries rather than at character
 *   boundaries; `false` by default, and only consulted while [lineWrap] is on
 * @param tabSize the number of characters a tab expands to, `8` by default
 * @see javax.swing.JTextArea
 */
@NonRestartableComposable
@Composable
public fun TextArea(
    state: DocumentState,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextStyleScope> = SwingStyle,
    rows: Int = 0,
    columns: Int = 0,
    editable: Boolean = true,
    lineWrap: Boolean = false,
    wrapStyleWord: Boolean = false,
    tabSize: Int = DEFAULT_TAB_SIZE,
) {
    TextArea(
        factory = { JTextArea() },
        state = state,
        modifier = modifier,
        style = style,
        rows = rows,
        columns = columns,
        editable = editable,
        lineWrap = lineWrap,
        wrapStyleWord = wrapStyleWord,
        tabSize = tabSize,
    )
}

/**
 * A [TextArea] driven by a [DocumentState], showing the `JTextArea` [factory] builds instead of a
 * stock one. The state's document replaces the document the factory built; listeners or an undo manager
 * the component attached to its construction document stay on that document.
 *
 * [factory] runs once for each node and returns a new component on every call. A changed capture is not
 * applied, as with [SwingNode]: to build another component, wrap the call in `key(...)`. What the other
 * parameters declare is written over what the factory set.
 *
 * @param factory builds the component this composable drives.
 * @param state the hoistable text state the area renders and drives.
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param rows the preferred height in rows; the area is at least this tall, and `0`, the default,
 *   takes the height from the text it holds
 * @param columns the preferred width in columns; the area is at least this wide, and `0`, the default,
 *   takes the width from the text it holds
 * @param editable whether the user can type into the area; `true` by default
 * @param lineWrap whether lines too long for the area's width are wrapped onto the next line; `false`
 *   by default, so long lines run past the width
 * @param wrapStyleWord whether wrapped lines break at word boundaries rather than at character
 *   boundaries; `false` by default, and only consulted while [lineWrap] is on
 * @param tabSize the number of characters a tab expands to, `8` by default
 * @see javax.swing.JTextArea
 */
@SwingComponentLibraryApi
@Composable
public fun TextArea(
    factory: () -> JTextArea,
    state: DocumentState,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextStyleScope> = SwingStyle,
    rows: Int = 0,
    columns: Int = 0,
    editable: Boolean = true,
    lineWrap: Boolean = false,
    wrapStyleWord: Boolean = false,
    tabSize: Int = DEFAULT_TAB_SIZE,
) {
    SwingNode(
        factory = factory,
        modifier = modifier.documentStateBinding(state).tabSize(state, tabSize).styleable(TextAreaKind, style),
        update = {
            set(rows) {
                this.rows = it
                revalidate()
            }
            set(columns) {
                this.columns = it
                revalidate()
            }
            set(editable) { this.isEditable = it }
            set(lineWrap) { this.lineWrap = it }
            set(wrapStyleWord) { this.wrapStyleWord = it }
        },
    )
}

/** The tab width `JTextArea.getTabSize` reports by default, where the document names none. */
private const val DEFAULT_TAB_SIZE = 8

/**
 * Declares the tab size behind the binding that puts [state]'s document into the area: a `JTextArea`
 * holds its tab size on its document, so a size written before that swap stays behind on the document
 * the swap discards. Keyed on the state as well, so the document a later state brings is written the
 * size too.
 */
private fun SwingModifier.tabSize(
    state: DocumentState,
    size: Int,
): SwingModifier = property(TabSizeProperty, TabSizeValue(state, size))

/**
 * [state]'s document identity plus [size]: equal only for the same state and the same size, so a state
 * swap forces the size to be written again even where the number is unchanged. A `JTextArea` holds its
 * tab size on its document, and a size written before a document swap stays behind on the document the
 * swap discards; making the declared value carry the state's identity is what has the framework's own
 * equality check drive that rewrite.
 */
private class TabSizeValue(
    private val state: DocumentState?,
    val size: Int,
) {
    override fun equals(other: Any?): Boolean = other is TabSizeValue && state === other.state && size == other.size

    override fun hashCode(): Int = 31 * System.identityHashCode(state) + size
}

private val TabSizeProperty =
    ComponentPropertyDescriptor<JTextArea, TabSizeValue>(
        name = "tabSize",
        read = { TabSizeValue(state = null, size = it.tabSize) },
        write = { area, value -> area.tabSize = value.size },
    )

/** [TextStyleScope] for TextArea styles. No component state is supplied. */
@SwingComponentLibraryApi
public val TextAreaKind: SwingStyleKind<TextStyleScope, Unit> =
    nestingStyleKind<TextStyleScope, Unit>({ base, _ -> object : TextStyleScope, ComponentStyleScope by base {} }) {
        applyNestedStyle(TextAreas)
    }
