// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JButton
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RefusedDeclarationKeepsSharedElementTest {
    @Test
    fun aRefusedUpdateKeepsTheSurvivingOccurrenceOfASharedElement() = runComposeSwingTest {
        val trace = Trace()
        val shared = Tracked("m", trace, additive = true)
        var refuse by mutableStateOf(false)
        setContent {
            val declarer =
                if (refuse) {
                    LabelDeclarationElement(trace, null, listOf(shared, ButtonOnly))
                } else {
                    LabelDeclarationElement(trace, null, listOf(shared, shared))
                }
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then declarer then LabelDeclarationElement(trace, null, emptyList(), tag = "other"),
            )
        }
        onNodeOfType<JLabel>().fetch()
        assertEquals(2, trace.count("m attach"))

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }
        assertEquals(1, trace.count("m detach"))

        // A throw out of an update block ends recomposition, so the next pass is another node's own call.
        trace.declarers.last().declare(null, listOf(Tracked("x", trace)))

        assertEquals(1, trace.count("m detach"))
    }

    private class Trace {
        val events = mutableListOf<String>()
        val declarers = mutableListOf<DeclarerNode>()

        fun count(event: String): Int = events.count { it == event }
    }

    private data class LabelDeclarationElement(
        val trace: Trace,
        val declared: String?,
        val elements: List<SwingModifier.NodeElement<*, *>>,
        val tag: String = "d",
    ) : SwingModifier.NodeElement<JLabel, DeclarerNode>() {
        override val key: Any get() = tag

        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): DeclarerNode = DeclarerNode().also { trace.declarers += it }

        override fun update(node: DeclarerNode) = node.declare(declared, elements)
    }

    private class DeclarerNode : DelegatingNode<JLabel>() {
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

    private data class Tracked(
        val tag: String,
        val trace: Trace,
        val writesName: String? = null,
        override val additive: Boolean = false,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "tracked"
        override val heldProperties: Set<String> get() = setOfNotNull("name".takeIf { writesName != null })

        override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>>
            get() = listOfNotNull(NameDescriptor.takeIf { writesName != null })

        override fun create(): SwingModifier.ComponentNode<JLabel> = Node(this)

        override fun update(node: SwingModifier.ComponentNode<JLabel>) {
            writesName?.let { node.component.name = it }
        }

        private class Node(
            private val element: Tracked,
        ) : SwingModifier.ComponentNode<JLabel>() {
            override fun onAttach() {
                element.trace.events += "${element.tag} attach"
            }

            override fun onDetach() {
                element.trace.events += "${element.tag} detach"
            }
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

private val NameDescriptor =
    ComponentPropertyDescriptor<JLabel, String?>(name = "name", read = { it.name }, write = { l, v -> l.name = v })
