// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.performTextReplacement
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import javax.swing.JPasswordField
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Tests the state-based [PasswordField] overload: the field shares the state's document, so typing
 * reaches [DocumentState.text] and a state edit reaches the field's password, and the echo character,
 * `editable` and `columns` declarations land on the rendered `JPasswordField`.
 */
class PasswordFieldStateTest {
    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun typingReachesTheStateText(overload: TextOverload) = runComposeSwingTest {
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("")
            overload.Password(state = state)
        }

        onNodeOfType<JPasswordField>().performTextReplacement("abc")

        assertEquals("abc", state.text.toString())
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun aStateEditReachesTheFieldPassword(overload: TextOverload) = runComposeSwingTest {
        lateinit var state: DocumentState
        setContent {
            state = rememberDocumentState("first")
            overload.Password(state = state)
        }

        val field = onNodeOfType<JPasswordField>()
        field.assertProperty("first") { String(password) }

        state.text = "abc"
        awaitIdle()

        field.assertProperty("abc", "a write through the state should reach the field") { String(password) }
    }

    @Test
    fun echoCharIsShownAndNullRestoresTheLookAndFeelMask() = runComposeSwingTest {
        val lookAndFeelEchoChar = JPasswordField().echoChar
        var echoChar by mutableStateOf<Char?>(null)
        setContent { PasswordField(state = rememberDocumentState("hunter2"), echoChar = echoChar) }

        val field = onNodeOfType<JPasswordField>()
        field.assertProperty(lookAndFeelEchoChar, "an undeclared echo character should keep the look-and-feel mask") {
            this.echoChar
        }

        echoChar = '#'
        awaitIdle()
        field.assertProperty('#', "a non-null echo character should be applied") { this.echoChar }

        echoChar = null
        awaitIdle()
        field.assertProperty(lookAndFeelEchoChar, "null should restore the look-and-feel mask") { this.echoChar }

        echoChar = '\u0000'
        awaitIdle()
        field.assertProperty('\u0000', "NUL should be applied to show clear text") { this.echoChar }
    }

    @Test
    fun editableAndColumnsApplyToTheField() = runComposeSwingTest {
        setContent { PasswordField(state = rememberDocumentState("hunter2"), columns = 12, editable = false) }

        val field = onNodeOfType<JPasswordField>()
        field.assertProperty(12) { columns }
        field.assertProperty(false) { isEditable }
    }

    @ParameterizedTest
    @EnumSource(TextOverload::class)
    fun swappingTheStateInstallsTheNewStatesDocument(overload: TextOverload) = runComposeSwingTest {
        lateinit var stateA: DocumentState
        lateinit var stateB: DocumentState
        var useA by mutableStateOf(true)
        setContent {
            stateA = rememberDocumentState("first")
            stateB = rememberDocumentState("second")
            overload.Password(state = if (useA) stateA else stateB)
        }

        val field = onNodeOfType<JPasswordField>()
        field.assertProperty("first") { String(password) }

        useA = false
        awaitIdle()
        field.assertProperty("second", "after the swap the field shows the new state's document") {
            String(password)
        }

        field.performTextReplacement("typed")
        assertEquals("typed", stateB.text.toString())
        assertEquals("first", stateA.text.toString(), "the former state is no longer edited")
    }
}
