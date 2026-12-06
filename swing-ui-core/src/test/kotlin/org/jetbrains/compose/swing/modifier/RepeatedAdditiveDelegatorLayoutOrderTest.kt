// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertSame

class RepeatedAdditiveDelegatorLayoutOrderTest {
    @Test
    fun aNewSecondOccurrenceOfARepeatedAdditiveDelegatorDeclaredAfterTheLayoutWinsOverIt() = runComposeSwingTest {
        val layout = InsetLayout()
        var second by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(factory = { JLabel() }, modifier = SwingModifier then InsetLayoutDeclaration(second))
            }
        }
        val label = onNodeOfType<JLabel>()
        lateinit var initialLabel: JLabel
        label.assertProperty(listOf(3)) {
            initialLabel = this
            layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount }
        }

        second = true
        awaitIdle()

        label.assertProperty(listOf(7)) {
            assertSame(initialLabel, this)
            layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount }
        }
    }

    private data class InsetLayoutDeclaration(
        val second: Boolean,
    ) : SwingModifier.NodeElement<JLabel, DeclarerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): DeclarerNode = DeclarerNode()

        override fun update(node: DeclarerNode) = node.declare(second)
    }

    private class DeclarerNode : DelegatingNode<JLabel>() {
        fun declare(second: Boolean) {
            declareElements(listOf(AdditiveInset))
            declareLayoutElements(listOf(Inset(3)))
            declareElements(if (second) listOf(AdditiveInset, AdditiveInset) else listOf(AdditiveInset))
        }
    }

    private object AdditiveInset : SwingModifier.NodeElement<JLabel, NestedNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "nested"
        override val additive: Boolean get() = true

        override fun create(): NestedNode = NestedNode()

        override fun update(node: NestedNode) = node.declare()

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    private class NestedNode : DelegatingNode<JLabel>() {
        fun declare() = declareLayoutElements(listOf(Inset(7)))
    }
}
