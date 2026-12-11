// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("TextComponentsKt")

package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.components.style.PasswordFields
import org.jetbrains.compose.swing.components.style.TextFieldStyleScope
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.listener
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.MirrorState
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.SwingNodeUpdater
import org.jetbrains.compose.swing.node.declare
import org.jetbrains.compose.swing.node.rememberMirrorState
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.SwingStyleKind
import org.jetbrains.compose.swing.style.nestingStyleKind
import org.jetbrains.compose.swing.style.styleable
import java.nio.CharBuffer
import javax.swing.JPasswordField
import javax.swing.text.Document
import javax.swing.text.Segment

/**
 * A single line of editable text the `JPasswordField` shows as masking characters rather than as what
 * was typed, with its characters held by [state].
 *
 * The password lives in the [DocumentState]'s `Document`. [DocumentState.text] is a [CharSequence], and
 * reading it can build a `String`. Nothing here zeroes the password: neither the state's document nor
 * any copy a reader makes is cleared.
 *
 * The undo history can retain removed characters as strings. A caller that keeps [state] can
 * restore them with [DocumentState.undo] even after the field leaves composition.
 *
 * @param state the hoistable text state the field edits and reflects; see [DocumentState]
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param echoChar the masking character; `null`, the default, leaves the mask the component carries,
 *   which is the look-and-feel's installed echo character, and the NUL character (U+0000) shows the
 *   text in clear text. A character is written over the mask, and withdrawing it gives the mask back
 * @param columns the preferred width in columns; `0` by default, taking the width from the characters
 *   the field holds
 * @param editable whether the user can type into the field; `true` by default
 * @see javax.swing.JPasswordField
 */
@NonRestartableComposable
@Composable
public fun PasswordField(
    state: DocumentState,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextFieldStyleScope> = SwingStyle,
    echoChar: Char? = null,
    columns: Int = 0,
    editable: Boolean = true,
) {
    PasswordField(
        factory = { JPasswordField() },
        state = state,
        modifier = modifier,
        style = style,
        echoChar = echoChar,
        columns = columns,
        editable = editable,
    )
}

/**
 * A [PasswordField] whose characters are held by [state], showing the `JPasswordField` [factory] builds
 * instead of a stock one.
 *
 * [factory] runs once for each node and returns a new component on every call. A changed capture is not
 * applied, as with [SwingNode]: to build another component, wrap the call in `key(...)`. What the other
 * parameters declare is written over what the factory set, and the state's document replaces the
 * document the factory built; listeners or an undo manager the component attached to its construction
 * document stay on that document.
 *
 * The password lives in the [DocumentState]'s `Document`. [DocumentState.text] is a [CharSequence], and
 * reading it can build a `String`. Nothing here zeroes the password: neither the state's document nor
 * any copy a reader makes is cleared.
 *
 * The undo history can retain removed characters as strings. A caller that keeps [state] can
 * restore them with [DocumentState.undo] even after the field leaves composition.
 *
 * @param factory builds the component this composable drives.
 * @param state the hoistable text state the field edits and reflects; see [DocumentState]
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param echoChar the masking character; `null`, the default, leaves the mask the component carries,
 *   which is whatever the factory set, and the NUL character (U+0000) shows the text in clear text. A
 *   character is written over the mask, and withdrawing it gives the mask back
 * @param columns the preferred width in columns; `0` by default, taking the width from the characters
 *   the field holds
 * @param editable whether the user can type into the field; `true` by default
 * @see javax.swing.JPasswordField
 */
@SwingComponentLibraryApi
@Composable
public fun PasswordField(
    factory: () -> JPasswordField,
    state: DocumentState,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextFieldStyleScope> = SwingStyle,
    echoChar: Char? = null,
    columns: Int = 0,
    editable: Boolean = true,
) {
    SwingNode(
        factory = factory,
        modifier = modifier.documentStateBinding(state).declaredEchoChar(echoChar).styleable(PasswordFieldKind, style),
        update = {
            set(columns) {
                this.columns = it
                revalidate()
            }
            set(editable) { isEditable = it }
        },
    )
}

/**
 * A single line of editable text the `JPasswordField` shows as masking characters rather than as what
 * was typed. It holds the characters [value] declares and reports every edit as the field's whole
 * contents.
 *
 * The value is a [CharArray] of raw characters rather than a `String`, so [value], [onValueChange] and
 * the comparison this wrapper makes against the field's characters need no extra, unzeroable `String`
 * copy of the password. Committing an edit still makes one for the span it changes: only the changed
 * span of the characters is turned into a `String` on its way into the field's document. That copy,
 * the characters this wrapper goes on mirroring to settle a change away from [value], and any copy
 * Swing itself retains are all outside what a caller can zero.
 *
 * Replaced by the [DocumentState] overload, which takes a [DocumentState] from `rememberDocumentState()`.
 *
 * This field is strictly controlled: characters the field settles on that [onValueChange] does not
 * answer with a matching [value] are settled back onto the declared value on the very next pass, so the
 * field never ends up holding characters the caller has not adopted.
 *
 * Array ownership: the array delivered to [onValueChange] is a fresh copy owned by the receiver,
 * free to retain or zero. The [value] array stays owned by the caller, read only through the next
 * recomposition; zeroing it once it stops being the current value is the caller's responsibility.
 *
 * @param value the current text value, as raw characters
 * @param onValueChange callback invoked with the field's new characters when the field is edited;
 *   applying [value] is not itself reported
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param echoChar the masking character; `null`, the default, applies the look-and-feel's installed
 *   echo character, and the NUL character (U+0000) shows the text in clear text
 * @param columns the preferred width in columns; `0` by default, taking the width from the characters
 *   the field holds
 * @param editable whether the user can type into the field; `true` by default
 * @see javax.swing.JPasswordField
 */
@Deprecated(
    "Use the PasswordField(state: DocumentState, ...) overload with a DocumentState from rememberDocumentState().",
)
@Composable
public fun PasswordField(
    value: CharArray,
    onValueChange: (CharArray) -> Unit,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<TextFieldStyleScope> = SwingStyle,
    echoChar: Char? = null,
    columns: Int = 0,
    editable: Boolean = true,
) {
    val mirror = rememberMirrorState(PasswordChars(value))
    PasswordFieldNode(
        value = value,
        mirror = mirror,
        // Delivers the characters read out of the document into a char array through a Segment, not a
        // String. See PASSWORD_EDITS.
        modifier = modifier.listener(PasswordEdit(mirror, onValueChange), PASSWORD_EDITS),
        style = style,
        echoChar = echoChar,
        columns = columns,
        editable = editable,
    )
}

/**
 * The `JPasswordField` node [PasswordField] renders. [value] is settled
 * through [declarePassword].
 *
 * Inlined into its caller, so it shares the caller's restart scope.
 */
@Suppress("NOTHING_TO_INLINE")
@Composable
private inline fun PasswordFieldNode(
    value: CharArray,
    mirror: MirrorState<PasswordChars>,
    modifier: SwingModifier,
    style: SwingStyle<TextFieldStyleScope>,
    echoChar: Char?,
    columns: Int,
    editable: Boolean,
) {
    PasswordFieldImpl(
        echoChar = echoChar,
        columns = columns,
        editable = editable,
        modifier = modifier,
        style = style,
        update = { declarePassword(value, mirror) },
    )
}

/**
 * The characters a password field declares or holds, compared by content rather than the reference
 * identity a [CharArray] otherwise has, so a settlement runs exactly when the characters change.
 */
private class PasswordChars(
    val chars: CharArray,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is PasswordChars && chars.contentEquals(other.chars))

    override fun hashCode(): Int = chars.contentHashCode()
}

/**
 * Declares [value] as this password field's characters, keeping [mirror] in sync with them through
 * [declare]: they are written where the field does not already hold them, through [mirror] so
 * the write does not echo back as the user's own, and characters the field settles on that the caller
 * does not answer with a matching [value] are settled back onto the declared ones on the pass that
 * carries their answer.
 *
 * `getPassword()` answers with a fresh array on every call and leaves zeroing it to whoever read it, and
 * a settlement reads one for each comparison it makes. Each read zeroes the array the read before it
 * produced, so the one array left standing is the last: the characters [mirror] goes on mirroring as
 * what the field held.
 */
private fun <C : JPasswordField> SwingNodeUpdater<C>.declarePassword(
    value: CharArray,
    mirror: MirrorState<PasswordChars>,
) {
    val lastRead = arrayOfNulls<CharArray>(1)
    declare(
        value = PasswordChars(value),
        mirror = mirror,
        read = {
            lastRead[0]?.fill('\u0000')
            PasswordChars(password).also { lastRead[0] = it.chars }
        },
        // Diffed as a view over the two arrays, so the only characters reaching a String are the ones
        // the declaration changes - and a settle putting a refused keystroke back changes none. What is
        // diffed against is the array the settlement has already read, which the read after the write
        // zeroes with every other one, so no further copy of the characters is made here.
        write = { held, declared ->
            document.replaceChangedSpan(CharBuffer.wrap(held.chars), CharBuffer.wrap(declared.chars))
        },
    )
}

/**
 * Constructs the [PasswordField] field, keeps [echoChar], [columns] and [editable] applied, and
 * threads the caller's binding through [update].
 *
 * Inlined into its caller, so it shares the caller's restart scope.
 */
@SwingComponentLibraryApi
@Composable
private inline fun PasswordFieldImpl(
    echoChar: Char?,
    columns: Int,
    editable: Boolean,
    modifier: SwingModifier,
    style: SwingStyle<TextFieldStyleScope>,
    crossinline update: SwingNodeUpdater<JPasswordField>.() -> Unit = {},
) {
    SwingNode(
        factory = { JPasswordField() },
        modifier = modifier.declaredEchoChar(echoChar).styleable(PasswordFieldKind, style),
        update = {
            set(columns) {
                this.columns = it
                revalidate()
            }
            set(editable) { this.isEditable = it }
            update()
        },
    )
}

/**
 * The masking character, read off the field and written back from there. Declared only when a caller
 * supplies one, so withdrawing it gives back the mask the field carried.
 */
private val EchoCharProperty =
    ComponentPropertyDescriptor<JPasswordField, Char>(
        name = "echoChar",
        read = { it.echoChar },
        write = { field, char -> field.echoChar = char },
    )

private fun SwingModifier.declaredEchoChar(echoChar: Char?): SwingModifier =
    if (echoChar == null) this else property(EchoCharProperty, echoChar)

/**
 * Reads the full text of the receiver [Document] into a fresh [CharArray] via a [Segment], keeping
 * the password out of an unzeroable `String`, so a security-sensitive caller can zero the returned
 * array after use.
 */
private fun Document.fullPassword(): CharArray {
    val segment = Segment().apply { isPartialReturn = false }
    getText(0, length, segment)
    return segment.array.copyOfRange(segment.offset, segment.offset + segment.count)
}

/** What the `onValueChange`-driven overload declares, as one value the listener it registers reads. */
private class PasswordEdit(
    val mirror: MirrorState<PasswordChars>,
    val onValueChange: (CharArray) -> Unit,
)

// The array the mirror retains is kept as it stands; the callback is handed a copy of its own, which it
// is free to zero without corrupting that mirror.
private val PASSWORD_EDITS =
    documentMirrorRegistration<PasswordEdit>(
        onEdit = { edit, document ->
            if (!edit.mirror.isWriting) {
                val current = document.fullPassword()
                if (edit.mirror.observed(PasswordChars(current))) edit.onValueChange(current.copyOf())
            }
        },
        onAdopt = { edit, document -> edit.mirror.observed(PasswordChars(document.fullPassword())) },
    )

/** [TextFieldStyleScope] for PasswordField styles. No component state is supplied. */
@SwingComponentLibraryApi
public val PasswordFieldKind: SwingStyleKind<TextFieldStyleScope, Unit> =
    nestingStyleKind<TextFieldStyleScope, Unit>(
        { base, _ -> object : TextFieldStyleScope, ComponentStyleScope by base {} },
    ) {
        applyNestedStyle(PasswordFields)
    }
