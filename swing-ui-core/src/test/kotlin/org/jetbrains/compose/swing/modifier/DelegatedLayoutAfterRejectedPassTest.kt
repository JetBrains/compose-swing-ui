// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.MeasuredAnywhere
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DelegatedLayoutAfterRejectedPassTest {
    @Test
    fun theRemainingDelegatedLayoutReachesTheParentInOrderWhenTheSamePassRefusesAnElement() = runComposeSwingTest {
        val layout = InsetLayout()
        var refuse by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then
                            DelegateDeclarationElement(
                                layout =
                                    if (refuse) {
                                        listOf(Inset(7, "b"))
                                    } else {
                                        listOf(Inset(3, "a"), Inset(7, "b"))
                                    },
                                elements = if (refuse) listOf(ButtonOnlyElement) else emptyList(),
                            ) then Inset(5, "a"),
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf(7, 5), amountsOf(layout, label))

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals(listOf(7, 5), amountsOf(layout, label))
    }

    @Test
    fun aRefusedLayoutReplacementDetachesDepartedComponentDelegates() = runComposeSwingTest {
        val child = CountingChild()
        var refuse by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel() }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then
                            DelegateDeclarationElement(
                                elements = if (refuse) emptyList() else listOf(child),
                                layout = if (refuse) listOf(MeasuredAnywhere) else emptyList(),
                            ),
                )
            }
        }
        assertEquals(1, child.node.attaches, "the listener delegate is attached before the refused update")

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals(1, child.node.detaches, "the departed delegate detaches although its layout was refused")
    }

    private fun amountsOf(
        layout: InsetLayout,
        label: JLabel,
    ): List<Int> = layout.elementsOf(label).filterIsInstance<InsetNode>().map { it.amount }

    private data class DelegateDeclarationElement(
        val layout: List<ParentLayoutElement>,
        val elements: List<SwingModifier.NodeElement<*, *>>,
    ) : SwingModifier.NodeElement<JLabel, DeclarerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): DeclarerNode = DeclarerNode()

        override fun update(node: DeclarerNode) = node.declare(layout, elements)
    }

    private class DeclarerNode : DelegatingNode<JLabel>() {
        fun declare(
            layout: List<ParentLayoutElement>,
            elements: List<SwingModifier.NodeElement<*, *>>,
        ) {
            declareElements(elements)
            declareLayoutElements(layout)
        }
    }

    private class CountingChild : SwingModifier.NodeElement<JLabel, CountingNode>() {
        val node = CountingNode()
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "listener"

        override fun create(): CountingNode = node

        override fun update(node: CountingNode) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    private class CountingNode : SwingModifier.ComponentNode<JLabel>() {
        var attaches = 0
        var detaches = 0

        override fun onAttach() {
            attaches++
        }

        override fun onDetach() {
            detaches++
        }
    }

    private object ButtonOnlyElement : SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
        override val targetType: Class<JButton> get() = JButton::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "buttonOnly"

        override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }
}
