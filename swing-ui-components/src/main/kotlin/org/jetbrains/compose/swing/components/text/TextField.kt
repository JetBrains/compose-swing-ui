// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("TextComponentsKt")

package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import org.jetbrains.annotations.Nls
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.components.style.TextFieldStyleScope
import org.jetbrains.compose.swing.components.style.TextFields
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.MirrorState
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.rememberMirrorState
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.SwingStyleKind
import org.jetbrains.compose.swing.style.nestingStyleKind
import org.jetbrains.compose.swing.style.styleable
import javax.swing.JTextField

/**
 * A single line of editable plain text. The `JTextField` shows the text [value] declares, and every
 * edit reports the field's whole text through [onValueChange].
 *
 * This field is strictly controlled: if [onValueChange] does not answer with a matching [value], the
 * field is settled back onto the declared value on the very next pass. It never ends up holding text
 * the caller has not adopted. A callback that filters a keystroke rather than adopting it leaves the
 * caret where that keystroke would have gone.
 *
 * Replaced by the [DocumentState] overload, which takes a [DocumentState] from `rememberDocumentState`.
 *
 * @param value the current text value
 * @param onValueChange callback invoked with the field's new text when the field is edited; applying
 *   [value] is not itself reported
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param columns the preferred width in columns; `0` by default, taking the width from the text the
 *   field holds
 * @param editable whether the user can type into the field; `true` by default
 * @see TextField the [DocumentState] overload that replaces this one
 * @see javax.swing.JTextField
 */
@Deprecated(
    "Use the TextField(state: DocumentState, ...) overload with a DocumentState from rememberDocumentState(text).",
)
@Composable
public fun TextField(
    value: @Nls String,
    onValueChange: (@Nls String) -> Unit,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextFieldStyleScope> = SwingStyle,
    columns: Int = 0,
    editable: Boolean = true,
) {
    val mirror = rememberMirrorState(value)
    TextFieldNode(
        value = value,
        mirror = mirror,
        modifier = modifier.onTextEdit(mirror, onValueChange),
        style = style,
        columns = columns,
        editable = editable,
    )
}

/**
 * The `JTextField` node [TextField] renders. [value] is settled through [declareText].
 *
 * Inlined into its caller, so it shares the caller's restart scope.
 */
@Suppress("NOTHING_TO_INLINE")
@Composable
private inline fun TextFieldNode(
    value: @Nls String,
    mirror: MirrorState<String>,
    modifier: SwingModifier,
    style: SwingStyle<TextFieldStyleScope>,
    columns: Int,
    editable: Boolean,
) {
    SwingNode(
        factory = { JTextField(columns) },
        modifier = modifier.styleable(TextFieldKind, style),
        update = {
            update(columns) {
                this.columns = it
                revalidate()
            }
            declareText(value, mirror)
            set(editable) { this.isEditable = it }
        },
    )
}

/**
 * A [TextField] driven by a [DocumentState]. The field renders the state's own document, so text
 * typed into the field and edits made through the state are the same content, and the caret is kept
 * two-way with [DocumentState.selection]. The state is the single source of truth; there is no
 * `onValueChange`.
 *
 * @param state the hoistable text state the field renders and drives.
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param columns the preferred width in columns; `0` by default, taking the width from the text the
 *   field holds
 * @param editable whether the user can type into the field; `true` by default
 * @see javax.swing.JTextField
 */
@NonRestartableComposable
@Composable
public fun TextField(
    state: DocumentState,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextFieldStyleScope> = SwingStyle,
    columns: Int = 0,
    editable: Boolean = true,
) {
    TextField(
        factory = { JTextField() },
        state = state,
        modifier = modifier,
        style = style,
        columns = columns,
        editable = editable,
    )
}

/**
 * A [TextField] driven by a [DocumentState], showing the `JTextField` [factory] builds instead of a
 * stock one. The state's document replaces the document the factory built; listeners or an undo manager
 * the component attached to its construction document stay on that document.
 *
 * [factory] runs once for each node and returns a new component on every call. A changed capture is not
 * applied, as with [SwingNode]: to build another component, wrap the call in `key(...)`. What the other
 * parameters declare is written over what the factory set.
 *
 * @param factory builds the component this composable drives.
 * @param state the hoistable text state the field renders and drives.
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param columns the preferred width in columns; `0` by default, taking the width from the text the
 *   field holds
 * @param editable whether the user can type into the field; `true` by default
 * @see javax.swing.JTextField
 */
@SwingComponentLibraryApi
@Composable
public fun TextField(
    factory: () -> JTextField,
    state: DocumentState,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextFieldStyleScope> = SwingStyle,
    columns: Int = 0,
    editable: Boolean = true,
) {
    SwingNode(
        factory = factory,
        modifier = modifier.documentStateBinding(state).styleable(TextFieldKind, style),
        update = {
            set(columns) {
                this.columns = it
                revalidate()
            }
            set(editable) { this.isEditable = it }
        },
    )
}

/** [TextFieldStyleScope] for TextField styles. No component state is supplied. */
@SwingComponentLibraryApi
public val TextFieldKind: SwingStyleKind<TextFieldStyleScope, Unit> =
    nestingStyleKind<TextFieldStyleScope, Unit>(
        { base, _ -> object : TextFieldStyleScope, ComponentStyleScope by base {} },
    ) {
        applyNestedStyle(TextFields)
    }
