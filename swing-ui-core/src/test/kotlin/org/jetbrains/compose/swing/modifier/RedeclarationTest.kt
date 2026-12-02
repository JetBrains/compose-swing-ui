// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.interaction.FocusRequester
import org.jetbrains.compose.swing.modifier.interaction.focusRequester
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What a chain does with a second declaration of an element that allows one value. */
class RedeclarationTest {
    @Test
    fun aSecondDifferentDeclarationIsRefused() = runComposeSwingTest {
        val error =
            assertFailsWith<IllegalStateException> {
                setContent {
                    Label("x", modifier = SwingModifier.then(Value(KEY, "a")).then(Value(KEY, "b")))
                }
                awaitIdle()
            }

        assertConflictNames(error)
    }

    @Test
    fun aSecondDifferentFocusRequesterIsRefused() = runComposeSwingTest {
        val modifier = SwingModifier.focusRequester(FocusRequester()).focusRequester(FocusRequester())
        val error =
            assertFailsWith<IllegalStateException> {
                setContent {
                    Label("x", modifier = modifier)
                }
                awaitIdle()
            }

        assertTrue("focusRequester" in error.message.orEmpty(), "the error names the declaration: ${error.message}")
        assertTrue("declared twice" in error.message.orEmpty(), "the error says why: ${error.message}")
    }

    private fun assertConflictNames(error: IllegalStateException) {
        assertTrue(KEY in error.message.orEmpty(), "the error names the declaration: ${error.message}")
        assertTrue("declared twice" in error.message.orEmpty(), "the error says why: ${error.message}")
    }

    private class Value(
        private val slot: String,
        private val value: String,
    ) : SwingModifier.NodeElement<JLabel, Value.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java

        override val key: Any get() = slot

        override val name: String get() = KEY

        override val allowsRedeclaration: Boolean get() = false

        override fun create(): Node = Node()

        override fun update(node: Node) {
            node.component.putClientProperty(slot, value)
        }

        override fun equals(other: Any?): Boolean = other is Value && other.slot == slot && other.value == value

        override fun hashCode(): Int = 31 * slot.hashCode() + value.hashCode()

        class Node : SwingModifier.ComponentNode<JLabel>()
    }

    private companion object {
        const val KEY = "oneValue"
        const val OTHER = "otherValue"
    }
}
