// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.key
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ImplicitElementTest {
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aProviderChangeKeepsTheNodeUntilTheLastProviderWithdraws(replace: Boolean) = runComposeSwingTest {
        val nodes = mutableListOf<ImplicitName.Node>()
        val key = ImplicitElementKey(ImplicitName("inherited", nodes::add))
        var outer by mutableStateOf(true)
        var inner by mutableStateOf(true)
        var newProvider by mutableStateOf(false)
        setContent {
            SwingNode(factory = ::JPanel, modifier = if (outer) PublishImplicit(key) else SwingModifier) {
                SwingNode(
                    factory = ::JPanel,
                    modifier = SwingModifier.key(newProvider) then PublishImplicit(key, active = inner),
                ) {
                    SwingNode(factory = { JLabel().apply { name = "original" } })
                }
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("inherited") { name }
        val node = nodes.single()
        val component = node.component
        assertEquals(listOf("inherited"), node.updates)

        if (replace) newProvider = true else inner = false
        awaitIdle()
        assertSame(node, nodes.single())
        assertEquals(listOf("inherited", "inherited"), node.updates)

        outer = false
        inner = false
        awaitIdle()
        assertFalse(node.isAttached)
        label.assertProperty("original") { name }
        assertEquals(listOf("inherited", "inherited"), node.updates)

        component.name = "external"
        awaitIdle()
        label.assertProperty("external") { name }
        assertEquals(listOf("inherited", "inherited"), node.updates)
    }

    @Test
    fun anExplicitDormantElementMasksAnInheritedElementOfItsClass() = runComposeSwingTest {
        val nodes = mutableListOf<ImplicitName.Node>()
        val key = ImplicitElementKey(ImplicitName("inherited", nodes::add))
        var masked by mutableStateOf(true)
        setContent {
            SwingNode(factory = ::JPanel, modifier = PublishImplicit(key)) {
                SwingNode(
                    factory = { JLabel().apply { name = "original" } },
                    modifier = if (masked) ImplicitName("dormant", nodes::add, needed = false) else SwingModifier,
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("original") { name }
        assertTrue(nodes.isEmpty())
        masked = false
        awaitIdle()
        label.assertProperty("inherited") { name }
        val node = nodes.single()
        masked = true
        awaitIdle()
        label.assertProperty("original") { name }
        assertFalse(node.isAttached)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun anExplicitElementMasksABusyInheritedElementOfItsClass(needed: Boolean) = runComposeSwingTest {
        val nodes = mutableListOf<ImplicitName.Node>()
        val key = ImplicitElementKey(ImplicitName("inherited", nodes::add))
        val explicit = ImplicitName("explicit", {}, needed = needed)
        val maskedName = if (needed) "explicit" else "original"
        var masked by mutableStateOf(true)
        setContent {
            SwingNode(factory = ::JPanel, modifier = PublishImplicit(key)) {
                SwingNode(
                    factory = { JLabel().apply { name = "original" } },
                    modifier = if (masked) explicit else SwingModifier,
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(maskedName) { name }
        assertTrue(nodes.isEmpty())
        masked = false
        awaitIdle()
        label.assertProperty("inherited") { name }
        val node = nodes.single()
        masked = true
        awaitIdle()
        label.assertProperty(maskedName) { name }
        assertFalse(node.isAttached)
        assertEquals(listOf("inherited"), node.updates)
    }

    @Test
    fun theClosestProviderOfEachKeyOrdersItsNodeAfterTheExplicitModifier() = runComposeSwingTest {
        val nodes = mutableListOf<ImplicitName.Node>()
        val first = ImplicitElementKey(ImplicitName("first", nodes::add))
        val second = ImplicitElementKey(ImplicitName("second", nodes::add))
        var reversed by mutableStateOf(false)
        setContent {
            SwingNode(factory = ::JPanel, modifier = PublishImplicit(first)) {
                val nearer =
                    if (reversed) {
                        PublishImplicit(first) then PublishImplicit(second)
                    } else {
                        PublishImplicit(second) then PublishImplicit(first)
                    }
                SwingNode(factory = ::JPanel, modifier = nearer) {
                    VirtualSwingNode {
                        SwingNode(
                            factory = ::JLabel,
                            modifier = SwingModifier.property(ImplicitNameProperty, "explicit"),
                        )
                    }
                }
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("first") { name }
        val initial = nodes.toList()

        reversed = true
        awaitIdle()
        label.assertProperty("second") { name }
        assertEquals(initial, nodes.take(2))
        assertEquals(3, nodes.size)
        assertEquals(listOf(initial[1], nodes[2]), nodes.filter { it.isAttached })
    }

    @Test
    fun aWithdrawingEarlierKeyKeepsTheLaterProvidersValue() = runComposeSwingTest {
        val earlierNodes = mutableListOf<ImplicitName.Node>()
        val first = ImplicitElementKey(ImplicitName("first", earlierNodes::add))
        val second = ImplicitElementKey(ImplicitName("second", {}))
        var publishFirst by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = ::JPanel,
                modifier = PublishImplicit(first, publishFirst) then PublishImplicit(second),
            ) {
                SwingNode(factory = ::JLabel)
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("second") { name }

        publishFirst = false
        awaitIdle()
        val departing = earlierNodes.single()
        assertFalse(departing.isAttached)
        label.assertProperty("second") { name }
    }

    @Test
    fun movingNestedGroupsIntoAndOutOfAProviderReconcilesTheSameComponent() = runComposeSwingTest {
        val nodes = mutableListOf<ImplicitName.Node>()
        val key = ImplicitElementKey(ImplicitName("inherited", nodes::add))
        var inside by mutableStateOf(false)
        var active by mutableStateOf(true)
        val attachments = mutableListOf<SwingComponentNode<*>>()
        val moved =
            movableContentOf {
                VirtualSwingNode {
                    VirtualSwingNode {
                        SwingNode(
                            factory = { MovingLabel(attachments::add).apply { name = "original" } },
                        )
                    }
                }
            }
        setContent {
            SwingNode(factory = ::JPanel) { if (!inside) moved() }
            SwingNode(factory = ::JPanel, modifier = PublishImplicit(key, active)) { if (inside) moved() }
        }
        val label = onNodeOfType<MovingLabel>()
        val component = attachments.single().component
        label.assertProperty("original") { name }
        inside = true
        awaitIdle()
        label.assertProperty(true) { this === component }
        assertEquals(1, attachments.size)
        label.assertProperty("inherited") { name }

        inside = false
        active = false
        awaitIdle()
        label.assertProperty(true) { this === component }
        assertEquals(1, attachments.size)
        label.assertProperty("original") { name }
        assertFalse(nodes.single().isAttached)
    }

    @Test
    fun aMoveToAnotherCompositionDoesNotReinstallAWithdrawnElement() = runComposeSwingTest {
        val nodes = mutableListOf<ImplicitName.Node>()
        val key = ImplicitElementKey(ImplicitName("inherited", nodes::add))
        var nested by mutableStateOf(false)
        val moved = movableContentOf { SwingNode(factory = { JLabel().apply { name = "original" } }) }
        setContent {
            val context = rememberCompositionContext()
            SwingNode(factory = ::JPanel, modifier = PublishImplicit(key)) {
                if (!nested) moved()
            }
            NestedContentHost(parent = context) {
                if (nested) moved()
            }
        }
        val node = nodes.single()
        val component = node.component
        val writes = mutableListOf<String>()
        component.addPropertyChangeListener("name") { writes += component.name }
        nested = true
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(true) { this === component }.assertProperty("original") { name }
        assertEquals(listOf("original"), writes)
        assertFalse(node.isAttached)
    }
}

private data class PublishImplicit(
    val implicitKey: ImplicitElementKey,
    val active: Boolean = true,
) : SwingModifier.NodeElement<Component, PublishImplicit.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues get() = mapOf("key" to implicitKey, "active" to active)

    override fun create(): Node = Node()

    override fun update(node: Node) = node.publish(if (active) implicitKey else null)

    class Node : SwingModifier.ComponentNode<Component>() {
        private var current: ImplicitElementKey? = null

        fun publish(key: ImplicitElementKey?) {
            if (current !== key) {
                current?.let { withdrawImplicitElement(it) }
                current = key
            }
            key?.let { provideImplicitElement(it) }
        }
    }
}

private data class ImplicitName(
    val value: String,
    val onLabel: (Node) -> Unit,
    val needed: Boolean = true,
) : SwingModifier.NodeElement<Component, ImplicitName.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues get() = mapOf("value" to value, "needed" to needed)

    override fun NodeAttachScope.needsNode(): Boolean = needed

    override fun create(): Node = Node(onLabel)

    override fun update(node: Node) {
        node.updates += value
    }

    class Node(
        private val onLabel: (Node) -> Unit,
    ) : SwingModifier.ComponentNode<Component>(),
        PropertyModifierNode {
        val updates = mutableListOf<String>()

        override fun onAttach() {
            if (component is JLabel) onLabel(this)
        }

        override fun ComponentPropertyScope.applyProperties() {
            set(ImplicitNameProperty, updates.last())
        }
    }
}

private val ImplicitNameProperty =
    ComponentPropertyDescriptor<Component, String?>(
        name = "implicitName",
        read = { it.name },
        write = { component, value -> component.name = value },
    )

private class MovingLabel(
    private val attached: (SwingComponentNode<*>) -> Unit,
) : JLabel(),
    SwingComponentNodeListener {
    override fun onAttached(node: SwingComponentNode<*>) = attached(node)

    override fun onDetached(node: SwingComponentNode<*>) = Unit
}
