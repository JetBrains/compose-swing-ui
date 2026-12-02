// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.Data
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.Mark
import org.jetbrains.compose.swing.node.MeasuringHost
import org.jetbrains.compose.swing.node.MeasuringProtocol
import org.jetbrains.compose.swing.node.NodeMark
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.tagsOf
import org.jetbrains.compose.swing.test.interaction.assertProperty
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

    @Test
    fun anEmptyLayoutDeclarationKeepsItsPositionUntilWithdrawn() = runComposeSwingTest {
        lateinit var declarer: LayoutPosition.Node
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                SwingNode(factory = ::JLabel, modifier = LayoutPosition { declarer = it })
            }
        }
        val host = onNodeOfType<MeasuringHost>()
        host.assertProperty(emptyList<String>()) { recording.tagsOf(components.single()) }

        declarer.addLater()
        declarer.fill()
        awaitIdle()

        host.assertProperty(listOf("first", "later")) { recording.tagsOf(components.single()) }

        declarer.withdraw()
        awaitIdle()
        host.assertProperty(listOf("later")) { recording.tagsOf(components.single()) }

        declarer.fill()
        awaitIdle()
        host.assertProperty(listOf("later", "first")) { recording.tagsOf(components.single()) }
    }

    @Test
    fun settlementDeliversDelegatedLayoutWithOuterParentData() = runComposeSwingTest {
        val data = Data("data", slot = 2, parentProtocol = MeasuringProtocol)
        val layout =
            LayoutPosition {
                it.addLater()
                it.fill()
            }
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                SwingNode(factory = ::JLabel, modifier = data then layout)
            }
        }

        onNodeOfType<MeasuringHost>().assertProperty(listOf("data") to listOf("first", "later")) {
            val child = components.single()
            recording.parentDataOf(child) to recording.tagsOf(child)
        }
    }

    private data class LayoutPosition(
        val attached: (Node) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, LayoutPosition.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node(attached)

        override fun update(node: Node) = Unit

        class Node(
            private val attached: (Node) -> Unit,
        ) : DelegatingNode<JLabel>() {
            override fun onAttach() {
                declareLayoutElements(emptyList())
                attached(this)
            }

            fun addLater() {
                delegate(LaterLayout)
            }

            fun fill() = declareLayoutElements(listOf(Mark("first", 1, inheritable = false, MeasuringProtocol)))

            fun withdraw() = declareLayoutElements(null)
        }
    }

    private data object LaterLayout : SwingModifier.NodeElement<JLabel, LaterLayout.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node()

        override fun update(node: Node) = Unit

        class Node : DelegatingNode<JLabel>() {
            override fun onAttach() = declareLayoutElements(listOf(NodeMark("later")))
        }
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
