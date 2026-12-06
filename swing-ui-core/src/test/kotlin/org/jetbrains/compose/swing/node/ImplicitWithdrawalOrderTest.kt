// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JButton
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

class ImplicitWithdrawalOrderTest {
    @Test
    fun windDownSeesTheProviderDetachedAfterAButtonActionUndelegatesIt() = runComposeSwingTest {
        lateinit var delegator: ProviderDelegator.Node
        val providerAttachments = mutableListOf<Boolean>()
        val key = ImplicitElementKey(AttachmentRecorder { providerAttachments += delegator.provider.isAttached })
        val modifier = ProviderDelegator(key) { delegator = it }
        setContent {
            SwingNode(factory = ::JPanel, modifier = modifier) {
                SwingNode(factory = ::JButton)
            }
        }
        awaitIdle()
        assertEquals(listOf(true), providerAttachments)

        val button = onNodeOfType<JButton>().fetch()
        button.addActionListener { delegator.removeProvider() }
        button.doClick(0)
        awaitIdle()

        assertEquals(listOf(true, false), providerAttachments)
    }
}

private class ProviderDelegator(
    private val keyToProvide: ImplicitElementKey,
    private val onCreate: (Node) -> Unit,
) : SwingModifier.NodeElement<JPanel, ProviderDelegator.Node>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val declaredValues: Map<String, Any?> get() = mapOf("key" to keyToProvide)

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun create(): Node = Node(keyToProvide).also(onCreate)

    override fun update(node: Node) = Unit

    class Node(
        private val key: ImplicitElementKey,
    ) : DelegatingNode<JPanel>() {
        lateinit var provider: Provider.Node
            private set

        override fun onAttach() {
            provider = delegate(Provider(key))
        }

        fun removeProvider() = undelegate(provider)
    }
}

private class Provider(
    private val keyToProvide: ImplicitElementKey,
) : SwingModifier.NodeElement<JPanel, Provider.Node>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val declaredValues: Map<String, Any?> get() = mapOf("key" to keyToProvide)

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun create(): Node = Node(keyToProvide)

    override fun update(node: Node) = Unit

    class Node(
        private val key: ImplicitElementKey,
    ) : SwingModifier.ComponentNode<JPanel>() {
        override fun onAttach() = provideImplicitElement(key)

        override fun onDetach() = withdrawImplicitElement(key)
    }
}

private class AttachmentRecorder(
    private val recordAttachment: () -> Unit,
) : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>) = recordAttachment()
}
