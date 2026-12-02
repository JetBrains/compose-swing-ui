// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

/** Two distinct delegating nodes that compare equal, in distinct slots, each declare their own delegate. */
class EqualDelegatorsInDistinctSlotsTest {
    @Test
    fun twoEqualDelegatorsInDistinctSlotsEachAttachTheirOwnDelegate() = runComposeSwingTest {
        val attached = mutableListOf<String>()
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        EqualNodeElement("first", Child("a", attached)) then
                        EqualNodeElement("second", Child("b", attached)),
            )
        }
        awaitIdle()

        assertEquals(listOf("a", "b"), attached.sorted())
    }

    @Test
    fun twoEqualDelegatorsInDistinctSlotsDeclaringEqualListsEachAttachTheirOwnDelegate() = runComposeSwingTest {
        val attached = mutableListOf<String>()
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        EqualNodeElement("first", Child("a", attached)) then
                        EqualNodeElement("second", Child("a", attached)),
            )
        }
        awaitIdle()

        assertEquals(listOf("a", "a"), attached)
    }

    private data class EqualNodeElement(
        val slot: String,
        val child: Child,
    ) : SwingModifier.NodeElement<JLabel, EqualNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val key: Any get() = slot
        override val name: String get() = "declarer"

        override fun create(): EqualNode = EqualNode()

        override fun update(node: EqualNode) = node.declare(child)
    }

    /** Every instance equals every other, as a node class with a value-based equals would. */
    private class EqualNode : DelegatingNode<JLabel>() {
        fun declare(child: Child) = declareElements(listOf(child))

        override fun equals(other: Any?): Boolean = other is EqualNode

        override fun hashCode(): Int = 1
    }

    /** Equal by tag alone, so the list the attachments are logged to does not change what an element equals. */
    private class Child(
        val tag: String,
        val attached: MutableList<String>,
    ) : SwingModifier.NodeElement<JLabel, ChildNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val key: Any get() = tag
        override val name: String get() = "child"

        override fun create(): ChildNode = ChildNode(this)

        override fun update(node: ChildNode) = Unit

        override fun equals(other: Any?): Boolean = other is Child && other.tag == tag

        override fun hashCode(): Int = tag.hashCode()
    }

    private class ChildNode(
        private val element: Child,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() {
            element.attached += element.tag
        }
    }
}
