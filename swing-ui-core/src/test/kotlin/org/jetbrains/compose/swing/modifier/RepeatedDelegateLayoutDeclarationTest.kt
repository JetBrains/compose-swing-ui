// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

class RepeatedDelegateLayoutDeclarationTest {
    @Test
    fun aLayoutOnlyDeclarationKeepsTheNodeOfARepeatedDelegateThatFollowsOneNeedingNone() = runComposeSwingTest {
        val created = mutableListOf<TaggedNode>()
        val declarers = mutableListOf<RepeatedDeclarationNode>()
        var tag by mutableStateOf("first")
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then RepeatedElementDeclaration(tag, created, declarers),
            )
        }
        assertEquals(1, created.size)

        declarers.single().declareLayout()
        awaitIdle()
        tag = "second"
        awaitIdle()

        assertEquals(1, created.size)
        assertEquals("second", created.single().component.name)
    }

    @Test
    fun aDormantElementKeepsItsOccurrenceBeforeAPropertyOnlyDelegator() = runComposeSwingTest {
        val created = mutableListOf<TaggedNode>()
        val occurrences = mutableListOf<Int>()
        val first = LabelNameElement("absent", false, created) { occurrences += it.occurrence }
        val second = LabelNameElement("present", true, created) { occurrences += it.occurrence }

        setContent { SwingNode(factory = ::JLabel, modifier = first then second then AttachDeclarer) }
        awaitIdle()

        assertEquals(listOf(0, 1), occurrences)
        assertEquals("present", created.single().component.name)
    }

    private class RepeatedElementDeclaration(
        private val tag: String,
        private val created: MutableList<TaggedNode>,
        private val declarers: MutableList<RepeatedDeclarationNode>,
    ) : SwingModifier.NodeElement<JLabel, RepeatedDeclarationNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): RepeatedDeclarationNode = RepeatedDeclarationNode().also { declarers += it }

        override fun update(node: RepeatedDeclarationNode) = node.declare(
            listOf(LabelNameElement("unneeded", false, created), LabelNameElement(tag, true, created)),
        )

        override fun equals(other: Any?): Boolean = other is RepeatedElementDeclaration && tag == other.tag

        override fun hashCode(): Int = tag.hashCode()
    }

    private class RepeatedDeclarationNode : DelegatingNode<JLabel>() {
        fun declare(elements: List<SwingModifier.NodeElement<*, *>>) = declareElements(elements)

        fun declareLayout() = declareLayoutElements(listOf(Inset(1)))
    }

    private class LabelNameElement(
        private val tag: String,
        private val needed: Boolean,
        private val created: MutableList<TaggedNode>,
        private val asked: (NodeDemandScope) -> Unit = {},
    ) : SwingModifier.NodeElement<JLabel, TaggedNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "tagged"
        override val key: Any get() = TaggedKey
        override val repeats: Boolean get() = true

        override fun needsNode(scope: NodeDemandScope): Boolean {
            asked(scope)
            return needed
        }

        override fun create(): TaggedNode = TaggedNode().also { created += it }

        override fun update(node: TaggedNode) {
            node.component.name = tag
        }

        override fun equals(other: Any?): Boolean =
            other is LabelNameElement && tag == other.tag && needed == other.needed

        override fun hashCode(): Int = tag.hashCode() + 31 * needed.hashCode()
    }

    private class TaggedNode : SwingModifier.ComponentNode<JLabel>() {
        private var original: String? = null

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }
    }

    private object TaggedKey
}
