// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier.listener

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.awt.event.InputMethodEvent
import java.awt.event.InputMethodListener
import java.awt.font.TextHitInfo
import java.text.AttributedString
import javax.swing.JTextField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class InputMethodListenerTest {
    @Test
    fun singleLambdaReceivesTextAndCaretEventsWithoutReattaching() = runComposeSwingTest {
        var pass by mutableIntStateOf(0)
        val received = mutableListOf<Pair<Int, Int>>()
        setContent {
            val currentPass = pass
            SwingNode(
                factory = { JTextField() },
                modifier =
                    SwingModifier.inputMethodListener { event ->
                        received += currentPass to event.id
                    },
            )
        }

        val field = onNodeOfType<JTextField>().fetch()
        val initialListener = field.inputMethodListeners.single()

        dispatchEvent(field, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED)
        dispatchEvent(field, InputMethodEvent.CARET_POSITION_CHANGED)
        assertEquals(
            listOf(
                0 to InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                0 to InputMethodEvent.CARET_POSITION_CHANGED,
            ),
            received,
        )

        pass = 1
        awaitIdle()
        assertSame(initialListener, field.inputMethodListeners.single(), "fresh lambda must not re-attach")

        dispatchEvent(field, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED)
        assertEquals(1 to InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, received.last())
    }

    @Test
    fun directionalOverloadRoutesEachEventAndDetachesOnRemoval() = runComposeSwingTest {
        var attached by mutableStateOf(true)
        var textChanges = 0
        var caretChanges = 0
        setContent {
            SwingNode(
                factory = { JTextField() },
                modifier =
                    if (attached) {
                        SwingModifier.inputMethodListener(
                            onInputMethodTextChanged = { textChanges++ },
                            onCaretPositionChanged = { caretChanges++ },
                        )
                    } else {
                        SwingModifier
                    },
            )
        }

        val field = onNodeOfType<JTextField>().fetch()
        dispatchEvent(field, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED)
        assertEquals(1, textChanges)
        assertEquals(0, caretChanges)

        dispatchEvent(field, InputMethodEvent.CARET_POSITION_CHANGED)
        assertEquals(1, textChanges)
        assertEquals(1, caretChanges)

        attached = false
        awaitIdle()
        assertTrue(field.inputMethodListeners.isEmpty(), "removing modifier must detach the listener")
    }

    @Test
    fun rawListenerInstanceIsAttachedAndRemovedByIdentity() = runComposeSwingTest {
        var attached by mutableStateOf(true)
        var events = 0
        val listener =
            object : InputMethodListener {
                override fun inputMethodTextChanged(event: InputMethodEvent) {
                    events++
                }

                override fun caretPositionChanged(event: InputMethodEvent) {
                    events++
                }
            }
        setContent {
            SwingNode(
                factory = { JTextField() },
                modifier = if (attached) SwingModifier.inputMethodListener(listener) else SwingModifier,
            )
        }

        val field = onNodeOfType<JTextField>().fetch()
        assertTrue(field.inputMethodListeners.any { it === listener })

        dispatchEvent(field, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED)
        assertEquals(1, events)

        attached = false
        awaitIdle()
        assertFalse(field.inputMethodListeners.any { it === listener })
    }

    @Test
    fun onlyTheDeclaredEventIsDeliveredWhenTheCallbackChanges() = runComposeSwingTest {
        var listenForText by mutableStateOf(true)
        val received = mutableListOf<Int>()
        setContent {
            SwingNode(
                factory = { JTextField() },
                modifier =
                    if (listenForText) {
                        SwingModifier.inputMethodListener(onInputMethodTextChanged = { received += it.id })
                    } else {
                        SwingModifier.inputMethodListener(onCaretPositionChanged = { received += it.id })
                    },
            )
        }

        val field = onNodeOfType<JTextField>().fetch()
        dispatchEvent(field, InputMethodEvent.CARET_POSITION_CHANGED)
        dispatchEvent(field, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED)
        assertEquals(listOf(InputMethodEvent.INPUT_METHOD_TEXT_CHANGED), received)

        listenForText = false
        awaitIdle()
        dispatchEvent(field, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED)
        dispatchEvent(field, InputMethodEvent.CARET_POSITION_CHANGED)
        assertEquals(
            listOf(InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, InputMethodEvent.CARET_POSITION_CHANGED),
            received,
        )
    }

    private fun dispatchEvent(
        target: Component,
        id: Int,
    ) {
        val text = if (id == InputMethodEvent.INPUT_METHOD_TEXT_CHANGED) AttributedString("a").iterator else null
        target.dispatchEvent(
            InputMethodEvent(
                target,
                id,
                text,
                if (text != null) 1 else 0,
                TextHitInfo.leading(0),
                TextHitInfo.leading(0),
            ),
        )
    }
}
