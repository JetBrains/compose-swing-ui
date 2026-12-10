// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.components.style.TextFieldStyleScope
import org.jetbrains.compose.swing.components.style.TextStyleScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.SwingStyle
import javax.swing.JPasswordField
import javax.swing.JTextArea
import javax.swing.JTextField

/** The state overload a test runs against: the stock one, or the one taking a factory of a stock component. */
enum class TextOverload {
    Stock,
    Factory,
    ;

    @Composable
    fun Field(
        state: DocumentState,
        modifier: SwingModifier = SwingModifier,
        style: SwingStyle<TextFieldStyleScope> = SwingStyle,
    ) {
        when (this) {
            Stock -> TextField(state = state, modifier = modifier, style = style)
            Factory -> TextField(factory = { JTextField() }, state = state, modifier = modifier, style = style)
        }
    }

    @Composable
    fun Area(
        state: DocumentState,
        modifier: SwingModifier = SwingModifier,
        style: SwingStyle<TextStyleScope> = SwingStyle,
        rows: Int = 0,
        columns: Int = 0,
        tabSize: Int = 8,
    ) {
        when (this) {
            Stock -> {
                TextArea(
                    state = state,
                    modifier = modifier,
                    style = style,
                    rows = rows,
                    columns = columns,
                    tabSize = tabSize,
                )
            }

            Factory -> {
                TextArea(
                    factory = { JTextArea() },
                    state = state,
                    modifier = modifier,
                    style = style,
                    rows = rows,
                    columns = columns,
                    tabSize = tabSize,
                )
            }
        }
    }

    @Composable
    fun Password(
        state: DocumentState,
        modifier: SwingModifier = SwingModifier,
        echoChar: Char? = null,
        columns: Int = 0,
        editable: Boolean = true,
    ) {
        when (this) {
            Stock -> {
                PasswordField(
                    state = state,
                    modifier = modifier,
                    echoChar = echoChar,
                    columns = columns,
                    editable = editable,
                )
            }

            Factory -> {
                PasswordField(
                    factory = { JPasswordField() },
                    state = state,
                    modifier = modifier,
                    echoChar = echoChar,
                    columns = columns,
                    editable = editable,
                )
            }
        }
    }
}
