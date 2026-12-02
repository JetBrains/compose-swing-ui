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
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

class DelegatedLayoutAfterCollapsedElementsTest {
    @Test
    fun collapsingDuplicateDelegatesKeepsTheReplacementLayoutsPrecedence() = runComposeSwingTest {
        val layout = InsetLayout()
        var nested by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(factory = { JLabel() }, modifier = SwingModifier then InsetLayoutDeclaration(nested))
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf(3), layout.elementsOf(label).filterIsInstance<InsetNode>().map { it.amount })

        nested = true
        awaitIdle()

        assertEquals(listOf(7), layout.elementsOf(label).filterIsInstance<InsetNode>().map { it.amount })
    }

    private data class InsetLayoutDeclaration(
        val nested: Boolean,
    ) : SwingModifier.NodeElement<JLabel, InsetLayoutDeclarationNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): InsetLayoutDeclarationNode = InsetLayoutDeclarationNode()

        override fun update(node: InsetLayoutDeclarationNode) = node.declare(nested)
    }

    private class InsetLayoutDeclarationNode : DelegatingNode<JLabel>() {
        fun declare(nested: Boolean) {
            val duplicates: List<SwingModifier.NodeElement<*, *>> = listOf(Slotted("first"), Slotted("last"))
            declareElements(duplicates)
            declareLayoutElements(listOf(Inset(3)))
            declareElements(if (nested) duplicates + NestedLayout(7) else duplicates)
        }
    }

    private data class Slotted(
        val tag: String,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "slotted"

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }

    private data class NestedLayout(
        val amount: Int,
    ) : SwingModifier.NodeElement<JLabel, NestedNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "nestedLayout"

        override fun create(): NestedNode = NestedNode()

        override fun update(node: NestedNode) = node.declare(amount)
    }

    private class NestedNode : DelegatingNode<JLabel>() {
        fun declare(amount: Int) = declareLayoutElements(listOf(Inset(amount)))
    }
}
