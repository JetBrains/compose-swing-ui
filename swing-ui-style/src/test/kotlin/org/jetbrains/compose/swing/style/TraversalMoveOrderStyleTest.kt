// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.ObserverModifierNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.findNearestAncestor
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.node.traverseAncestors
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

internal class TraversalMoveOrderStyleTest {
    @Test
    fun aMovedStyledComponentFindsTheLastDeclaredSameKeyProviderOfItsNewComposition() = runComposeSwingTest {
        var moved by mutableStateOf(false)
        lateinit var receiver: SwingModifier.Node
        val receiverElement = MoveOrderReceiverElement { receiver = it }
        val styled = SwingModifier.styleable(NestedProbe, SwingStyle)
        setContent {
            val content =
                remember {
                    movableContentOf {
                        SwingNode(factory = { StyleProbe() }, modifier = styled) {
                            Label("child", modifier = SwingModifier then receiverElement)
                        }
                    }
                }
            ProbeContainer(
                name = null,
                style =
                    SwingStyle<ProbeContainerScope> {
                        provideNestedStyle(Probes) {
                            ProviderAProperty.provide(Unit)
                            ProviderBProperty.provide(Unit)
                        }
                    },
            ) { if (!moved) content() }
            ProbeContainer(
                name = null,
                style =
                    SwingStyle<ProbeContainerScope> {
                        provideNestedStyle(Probes) {
                            ProviderBProperty.provide(Unit)
                            ProviderAProperty.provide(Unit)
                        }
                    },
            ) { if (moved) content() }
        }
        assertEquals("B", (receiver.findNearestAncestor(MATCHING_TRAVERSAL_KEY) as MoveOrderProviderNode).text)

        moved = true
        awaitIdle()

        assertEquals("A", (receiver.findNearestAncestor(MATCHING_TRAVERSAL_KEY) as MoveOrderProviderNode).text)
    }

    @Test
    fun onAttachTraversesStyleOwnedProvidersAtTheirNewDeclarationPosition() = runComposeSwingTest {
        var reordered by mutableStateOf(false)
        lateinit var child: ObservedCallbackNode
        val childElement = ObservedCallbackElement { child = this }
        val seen = mutableListOf<String>()
        val style = SwingModifier.styleable { MatchingTextStyleProperty.provide("X") }
        val unrelated = TextProviderElement("unrelated", "U")
        val direct = TextProviderElement(MATCHING_TRAVERSAL_KEY, "B")
        val added =
            TextProviderElement("added", "C") {
                child.traverseAncestors(MATCHING_TRAVERSAL_KEY) {
                    seen += (it as TextProviderNode).text
                    true
                }
            }
        setContent {
            val modifier =
                if (reordered) style then direct then unrelated then added else unrelated then style then direct
            SwingNode(factory = ::JPanel, modifier = modifier) {
                Label("child", modifier = SwingModifier then childElement)
            }
        }

        reordered = true
        awaitIdle()

        assertEquals(listOf("B", "X"), seen)
    }

    @Test
    fun aStyleableComponentMovesToACompositionThatProvidesOnlyItsTraversableTail() = runComposeSwingTest {
        var underFirst by mutableStateOf(true)
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        val styled = SwingModifier.styleable { applyNestedStyle(ProbesKey) }
        val providingFirst =
            SwingModifier.styleable {
                provideNestedStyle(ProbesKey) {
                    FirstProbeProperty.provide(Unit)
                    SecondProbeProperty.provide(Unit)
                    ThirdProbeProperty.provide(Unit)
                }
            }
        val providingTail =
            SwingModifier.styleable {
                provideNestedStyle(ProbesKey) {
                    SecondProbeProperty.provide(Unit)
                    ThirdProbeProperty.provide(Unit)
                }
            }
        setContent {
            val moved =
                remember {
                    movableContentOf {
                        SwingNode(factory = { JPanel() }, modifier = styled) {
                            Label("child", modifier = SwingModifier then receiverElement)
                        }
                    }
                }
            SwingNode(factory = { JPanel() }, modifier = providingFirst) { if (underFirst) moved() }
            SwingNode(factory = { JPanel() }, modifier = providingTail) { if (!underFirst) moved() }
        }
        val removed = assertIs<ProbeProvidedNode>(receiver.findNearestAncestor(FIRST_PROBE_TRAVERSAL_KEY))
        assertEquals("e1", removed.id)

        underFirst = false
        awaitIdle()

        assertNull(receiver.findNearestAncestor(FIRST_PROBE_TRAVERSAL_KEY))
        val remaining = mutableListOf<String>()
        receiver.traverseAncestors(PROBE_TRAVERSAL_KEY) {
            remaining += assertIs<ProbeProvidedNode>(it).id
            true
        }
        assertEquals(listOf("e3", "e2"), remaining)
    }
}

private data class MoveOrderProviderElement(
    val text: String,
) : SwingModifier.NodeElement<JComponent, MoveOrderProviderNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("text" to text)

    override val targetType: Class<JComponent> get() = JComponent::class.java
    override val key: String get() = text
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): MoveOrderProviderNode = MoveOrderProviderNode(text)

    override fun update(node: MoveOrderProviderNode) = Unit
}

private class MoveOrderProviderNode(
    val text: String,
) : SwingModifier.ComponentNode<JComponent>(),
    TraversableNode {
    override val traverseKey: String get() = MATCHING_TRAVERSAL_KEY
}

private class MoveOrderReceiverElement(
    private val onAttached: (SwingModifier.Node) -> Unit,
) : SwingModifier.NodeElement<Component, MoveOrderReceiverNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): MoveOrderReceiverNode = MoveOrderReceiverNode(onAttached)

    override fun update(node: MoveOrderReceiverNode) = Unit

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class MoveOrderReceiverNode(
    private val onAttached: (SwingModifier.Node) -> Unit,
) : SwingModifier.ComponentNode<Component>() {
    override fun onAttach() = onAttached(this)
}

private data class TextProviderElement(
    val keyName: String,
    val text: String,
    override val key: String = keyName,
    val attached: () -> Unit = {},
) : SwingModifier.NodeElement<JComponent, TextProviderNode>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java
    override val declaredValues: Map<String, Any?> get() = mapOf("keyName" to keyName, "text" to text)
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): TextProviderNode = TextProviderNode(keyName, text, attached)

    override fun update(node: TextProviderNode) = Unit
}

private class TextProviderNode(
    override val traverseKey: String,
    text: String,
    private val attached: () -> Unit,
) : SwingModifier.ComponentNode<JComponent>(),
    TraversableNode {
    var text by mutableStateOf(text)

    override fun onAttach() = attached()
}

internal class ObservedCallbackElement(
    private val read: ObservedCallbackNode.() -> Unit,
) : SwingModifier.NodeElement<Component, ObservedCallbackNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ObservedCallbackNode = ObservedCallbackNode(read)

    override fun update(node: ObservedCallbackNode) = Unit

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

internal class ObservedCallbackNode(
    private val read: ObservedCallbackNode.() -> Unit,
) : SwingModifier.ComponentNode<Component>(),
    CompositionLocalConsumerModifierNode,
    ObserverModifierNode {
    override fun onAttach() = refresh()

    override fun onObservedReadsChanged() = refresh()

    override fun onDetach() {
        component.name = null
    }

    fun refresh() = observeReads { read() }
}

private const val MATCHING_TRAVERSAL_KEY = "matching"

private val ProviderAProperty = stylePropertyOf<Unit> { MoveOrderProviderElement("A") }
private val ProviderBProperty = stylePropertyOf<Unit> { MoveOrderProviderElement("B") }

private val MatchingTextStyleProperty =
    stylePropertyOf { text: String -> TextProviderElement(MATCHING_TRAVERSAL_KEY, text, key = text) }

private const val FIRST_PROBE_TRAVERSAL_KEY = "first"

private const val PROBE_TRAVERSAL_KEY = "probe-matching"

private val ProbesKey = NestedStyleKey<ComponentStyleScope>("Probes")
private val FirstProbeProperty = stylePropertyOf<Unit> { ProbeProvidedElement(FIRST_PROBE_TRAVERSAL_KEY, "e1") }
private val SecondProbeProperty = stylePropertyOf<Unit> { ProbeProvidedElement(PROBE_TRAVERSAL_KEY, "e2") }
private val ThirdProbeProperty = stylePropertyOf<Unit> { ProbeProvidedElement(PROBE_TRAVERSAL_KEY, "e3") }

private data class ProbeProvidedElement(
    val keyName: String,
    override val key: String,
) : SwingModifier.NodeElement<JComponent, ProbeProvidedNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("keyName" to keyName, "key" to key)

    override val targetType: Class<JComponent> get() = JComponent::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): ProbeProvidedNode = ProbeProvidedNode(keyName, key)

    override fun update(node: ProbeProvidedNode) = Unit
}

private class ProbeProvidedNode(
    override val traverseKey: String,
    val id: String,
) : SwingModifier.ComponentNode<JComponent>(),
    TraversableNode
