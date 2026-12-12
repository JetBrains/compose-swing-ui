// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("ListenerModifierKt")

package org.jetbrains.compose.swing.modifier.listener

import org.jetbrains.compose.swing.modifier.SwingModifier
import java.awt.Component
import java.awt.event.InputMethodEvent
import java.awt.event.InputMethodListener

/**
 * Runs [onInputMethodChange] whenever the component's input method text or caret position changes.
 *
 * AWT delivers input method events only to a component whose `getInputMethodRequests` returns an
 * `InputMethodRequests` instance (`Component.addInputMethodListener`). For any other component, the
 * input method commits its text as `KEY_TYPED` events, so a listener on it receives nothing.
 *
 * [onInputMethodChange] is read when the event fires, so writing a fresh lambda on every
 * recomposition registers nothing again.
 *
 * @param onInputMethodChange receives the [InputMethodEvent].
 * @return this chain with the input method callback declared on it.
 * @see java.awt.Component.addInputMethodListener
 */
public fun SwingModifier.inputMethodListener(onInputMethodChange: (InputMethodEvent) -> Unit): SwingModifier =
    inputMethodListener(
        onInputMethodTextChanged = onInputMethodChange,
        onCaretPositionChanged = onInputMethodChange,
    )

/**
 * Runs [onInputMethodTextChanged] when the text entered through an input method changes and
 * [onCaretPositionChanged] when the caret within composed text moves. A callback left undeclared
 * reports nowhere.
 *
 * AWT delivers input method events only to a component whose `getInputMethodRequests` returns an
 * `InputMethodRequests` instance (`Component.addInputMethodListener`). For any other component, the
 * input method commits its text as `KEY_TYPED` events, so a listener on it receives nothing.
 *
 * Each lambda is read when its event fires, so writing a fresh one on every recomposition registers
 * nothing again.
 *
 * Declaring none at all is refused.
 *
 * @param onInputMethodTextChanged runs when composed or committed text arrives through an input method.
 * @param onCaretPositionChanged runs when the caret within composed text moves.
 * @return this chain with the input method callbacks declared on it.
 * @see java.awt.Component.addInputMethodListener
 */
public fun SwingModifier.inputMethodListener(
    onInputMethodTextChanged: (InputMethodEvent) -> Unit = UNDECLARED,
    onCaretPositionChanged: (InputMethodEvent) -> Unit = UNDECLARED,
): SwingModifier {
    requireAnyDeclared(
        "inputMethodListener",
        declared(onInputMethodTextChanged) || declared(onCaretPositionChanged),
    )
    return listener(
        InputMethodCallbacks(onInputMethodTextChanged, onCaretPositionChanged),
        INPUT_METHOD_CALLBACKS,
    )
}

/**
 * Attaches an [InputMethodListener] (`addInputMethodListener`/`removeInputMethodListener`).
 *
 * AWT delivers input method events only to a component whose `getInputMethodRequests` returns an
 * `InputMethodRequests` instance (`Component.addInputMethodListener`). For any other component, the
 * input method commits its text as `KEY_TYPED` events, so a listener on it receives nothing.
 *
 * @param listener attached by identity, so a remembered instance stays put while a fresh one on every
 *   pass is detached and re-added.
 * @return this chain with the input method listener declared on it.
 * @see java.awt.Component.addInputMethodListener
 */
public fun SwingModifier.inputMethodListener(listener: InputMethodListener): SwingModifier =
    listener(listener, INPUT_METHOD)

/** The lambdas [inputMethodListener] was declared with, as one value the built listener reads. */
private class InputMethodCallbacks(
    val onInputMethodTextChanged: (InputMethodEvent) -> Unit,
    val onCaretPositionChanged: (InputMethodEvent) -> Unit,
)

private val INPUT_METHOD =
    ListenerRegistration<Component, InputMethodListener>(
        name = "inputMethodListener",
        Component::addInputMethodListener,
        Component::removeInputMethodListener,
    )

private val INPUT_METHOD_CALLBACKS =
    CallbackRegistration.byCallbackIdentity<Component, InputMethodCallbacks, InputMethodListener>(
        adapter = { callback ->
            object : InputMethodListener {
                override fun inputMethodTextChanged(event: InputMethodEvent): Unit =
                    callback.current.onInputMethodTextChanged(event)

                override fun caretPositionChanged(event: InputMethodEvent): Unit =
                    callback.current.onCaretPositionChanged(event)
            }
        },
        registration = INPUT_METHOD,
        InputMethodCallbacks::onInputMethodTextChanged,
        InputMethodCallbacks::onCaretPositionChanged,
    )
