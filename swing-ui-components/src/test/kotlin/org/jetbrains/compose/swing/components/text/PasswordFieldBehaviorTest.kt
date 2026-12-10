// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.text

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.assertUnadoptedChangeIsNeverPainted
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.fixtures.components.text.PasswordFieldFixture
import org.jetbrains.compose.swing.rawSwingTests
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.assertTreeMatches
import org.jetbrains.compose.swing.test.interaction.performTextReplacement
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.type
import org.junit.jupiter.api.TestFactory
import javax.swing.JPasswordField
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * End-to-end tests for [PasswordField] over a real
 * [SwingApplier][org.jetbrains.compose.swing.node.SwingApplier], asserting observable behavior on the
 * rendered [JPasswordField]: the controlled [CharArray] round-trips through `getPassword()`, an external
 * value change reflects without thrashing the caret (the content-equality guard skips a no-op set), and
 * an edit the caller does not adopt settles back onto the declared value.
 * Covers the deprecated value form while it is supported.
 */
@Suppress("DEPRECATION")
class PasswordFieldBehaviorTest {
    @Test
    fun anUndeclaredPasswordFieldIsTheWidgetsOwn() = runComposeSwingTest {
        setContent { PasswordField(value = CharArray(0), onValueChange = {}) }
        onNodeOfType<JPasswordField>().assertTreeMatches(JPasswordField())
    }

    @Test
    fun typingFiresOnValueChangeWithTypedCharacters() = runComposeSwingTest {
        var latest = CharArray(0)
        setContent { PasswordField(value = "".toCharArray(), onValueChange = { latest = it }) }

        onNodeOfType<JPasswordField>().performTextReplacement("abc")

        assertEquals("abc", String(latest))
    }

    @Test
    fun externalValueChangeReflectsWithoutCaretThrash() = runComposeSwingTest {
        var value by mutableStateOf("first".toCharArray())
        setContent { PasswordField(value = value, onValueChange = {}) }

        val field = onNodeOfType<JPasswordField>().fetch()
        // Park the caret in the middle of the text; a no-op set on an unchanged content would call
        // setText and reset it to the end.
        field.caretPosition = 2
        awaitIdle()

        // Recompose with the SAME content (new array, equal characters): the content-equality guard
        // must skip the set, leaving the caret untouched.
        value = "first".toCharArray()
        awaitIdle()
        assertEquals(2, field.caretPosition, "no-op set thrashed the caret")

        value = "second".toCharArray()
        awaitIdle()
        assertEquals("second", String(field.password), "a genuinely different value should update the field")
    }

    @Test
    fun echoCharTracksComposedValueAcrossRecomposition() = runComposeSwingTest {
        val defaultEchoChar = JPasswordField().echoChar
        var echoChar by mutableStateOf<Char?>('#')
        setContent { PasswordField(value = "hunter2".toCharArray(), onValueChange = {}, echoChar = echoChar) }

        val field = onNodeOfType<JPasswordField>()
        field.assertProperty('#', "a non-null echo character should be applied") { this.echoChar }

        // Re-applying null must revert to the look-and-feel default rather than leaving the custom mask.
        echoChar = null
        awaitIdle()
        field.assertProperty(defaultEchoChar, "null should reset to the look-and-feel default") { this.echoChar }

        echoChar = '\u0000'
        awaitIdle()
        field.assertProperty('\u0000', "NUL should be applied to show clear text") { this.echoChar }
    }

    @Test
    fun successiveEditsTheCallerDoesNotAdoptEachSettleBack() = runComposeSwingTest {
        setContent { PasswordField(value = "hunter2".toCharArray(), onValueChange = {}) }

        val field = onNodeOfType<JPasswordField>()
        field.performTextReplacement("intruder")
        // The declared value is written back on the pass the edit itself provokes, so the field never
        // stands on characters the caller has not adopted.
        field.assertProperty("hunter2") { String(password) }

        // A settlement measures against the characters the field holds on its own pass, so the second
        // edit is settled back just as the first was rather than being taken for one already answered.
        field.performTextReplacement("interloper")
        field.assertProperty("hunter2") { String(password) }
    }

    @Test
    fun columnsApplyToTheField() = runComposeSwingTest {
        setContent { PasswordField(value = CharArray(0), onValueChange = {}, columns = 12) }

        onNodeOfType<JPasswordField>().assertProperty(12) { columns }
    }

    @Test
    fun anEditTheUserMakesAndTheCallerRefusesIsNeverPainted() = runSwingTest {
        assertUnadoptedChangeIsNeverPainted(
            type = JPasswordField::class.java,
            declared = "hunter2",
            content = { report -> PasswordField(value = "hunter2".toCharArray(), onValueChange = { report() }) },
            change = { field -> field.type("3") },
            read = { String(it.password) },
        )
    }

    @Test
    fun anUnadoptedEditPreservesTheCaretPosition() = runComposeSwingTest {
        setContent { PasswordField(value = "abc".toCharArray(), onValueChange = {}) }

        val field = onNodeOfType<JPasswordField>().fetch()
        field.caretPosition = 1
        awaitIdle()

        field.type("x")
        awaitIdle()

        assertEquals("abc", String(field.password), "the declaration refuses the keystroke")
        assertEquals(1, field.caretPosition, "the unadopted edit should be rolled back without collapsing the caret")
    }

    @Test
    fun zeroingTheArrayDeliveredToOnValueChangeLeavesTheFieldAndTheNextComparisonIntact() = runComposeSwingTest {
        var value by mutableStateOf(CharArray(0))
        var delivered = CharArray(0)
        setContent {
            PasswordField(
                value = value,
                onValueChange = {
                    delivered = it
                    value = it.copyOf()
                },
            )
        }

        val field = onNodeOfType<JPasswordField>()
        field.performTextReplacement("abc")
        assertEquals("abc", String(delivered))

        delivered.fill('\u0000')
        awaitIdle()
        field.assertProperty("abc", "zeroing the delivered copy must not reach the field") { String(password) }

        value = "abcd".toCharArray()
        awaitIdle()
        field.assertProperty("abcd", "a declaration after the zeroing still compares against the field") {
            String(password)
        }
    }

    @Test
    fun aContentEqualNewValueArrayWritesNothing() = runComposeSwingTest {
        var value by mutableStateOf("hunter2".toCharArray())
        setContent { PasswordField(value = value, onValueChange = {}) }

        val field = onNodeOfType<JPasswordField>().fetch()
        var documentEvents = 0
        field.document.addDocumentListener(
            object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent) {
                    documentEvents++
                }

                override fun removeUpdate(e: DocumentEvent) {
                    documentEvents++
                }

                override fun changedUpdate(e: DocumentEvent) {
                    documentEvents++
                }
            },
        )

        value = "hunter2".toCharArray()
        awaitIdle()

        assertEquals(0, documentEvents, "an equal declaration must not touch the document")
        assertEquals("hunter2", String(field.password))
    }

    @TestFactory
    fun passwordFieldRawSwing() = PasswordFieldFixture.rawSwingTests()

    @TestFactory
    fun passwordFieldCounts() = PasswordFieldFixture.countTests()
}
