// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.components.style

import org.jetbrains.compose.swing.style.NestedStyleKey
import org.jetbrains.compose.swing.style.SwingComponentStyleScope

/**
 * TextField, PasswordField, FormattedTextField, TextArea, EditorPane and TextPane: the properties of a
 * `JTextComponent`.
 *
 * Animated changes to [margin] interpolate between present values.
 * Animated changes to [caretColor], [selectionColor], [selectedTextColor], and [disabledTextColor] interpolate between
 * different colors in Oklab.
 */
public interface TextStyleScope : SwingComponentStyleScope

/** TextField, PasswordField and FormattedTextField: the properties of a `JTextField`. */
public interface TextFieldStyleScope : TextStyleScope

/** Styles provided for every TextField. */
public val TextFields: NestedStyleKey<TextFieldStyleScope> = NestedStyleKey("TextFields")

/** Styles provided for every PasswordField. */
public val PasswordFields: NestedStyleKey<TextFieldStyleScope> = NestedStyleKey("PasswordFields")

/** Styles provided for every FormattedTextField. */
public val FormattedTextFields: NestedStyleKey<TextFieldStyleScope> = NestedStyleKey("FormattedTextFields")

/** Styles provided for every TextArea. */
public val TextAreas: NestedStyleKey<TextStyleScope> = NestedStyleKey("TextAreas")

/** Styles provided for every EditorPane. */
public val EditorPanes: NestedStyleKey<TextStyleScope> = NestedStyleKey("EditorPanes")

/** Styles provided for every TextPane. */
public val TextPanes: NestedStyleKey<TextStyleScope> = NestedStyleKey("TextPanes")
