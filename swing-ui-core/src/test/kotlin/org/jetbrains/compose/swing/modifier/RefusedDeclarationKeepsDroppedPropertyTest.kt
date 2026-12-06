// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JButton
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertFailsWith

class RefusedDeclarationKeepsDroppedPropertyTest {
    @Test
    fun aRefusedUpdateKeepsThePropertyItDropped() = runComposeSwingTest {
        var refuse by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        if (refuse) {
                            LabelDeclaration(null, listOf(ButtonOnly))
                        } else {
                            LabelDeclaration("declared", emptyList())
                        },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("declared") { name }

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        label.assertProperty("declared") { name }
    }

    private data class LabelDeclaration(
        val declared: String?,
        val elements: List<SwingModifier.NodeElement<*, *>>,
    ) : SwingModifier.NodeElement<JLabel, LabelDeclarationNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): LabelDeclarationNode = LabelDeclarationNode()

        override fun update(node: LabelDeclarationNode) = node.declare(declared, elements)
    }

    private class LabelDeclarationNode : DelegatingNode<JLabel>() {
        fun declare(
            declared: String?,
            elements: List<SwingModifier.NodeElement<*, *>>,
        ) {
            declareProperties(
                if (declared == null) {
                    emptyList()
                } else {
                    listOf(ComponentProperty(ComponentPropertyFixtures.Name, declared))
                },
            )
            declareElements(elements)
        }
    }

    private object ButtonOnly : SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
        override val targetType: Class<JButton> get() = JButton::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "buttonOnly"

        override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }
}
