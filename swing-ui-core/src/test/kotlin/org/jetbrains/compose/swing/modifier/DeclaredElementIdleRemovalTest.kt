// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.beans.PropertyChangeListener
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

class DeclaredElementIdleRemovalTest {
    @Test
    fun aBusyDelegateKeepsItsListenerUntilItSignalsIdle() = runComposeSwingTest {
        val listener = PropertyChangeListener { }
        val created = mutableListOf<WindingNode>()
        val declarers = mutableListOf<DeclarerNode>()
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then DeclarerElement(declarers))
        }
        val label = onNodeOfType<JLabel>().fetch()
        declarers.single().declare(listOf(WindingElement(listener, created, needed = true)))
        assertEquals(1, label.propertyChangeListeners.count { it === listener })

        declarers.single().declare(listOf(WindingElement(listener, created, needed = false)))
        assertEquals(1, label.propertyChangeListeners.count { it === listener })

        created.single().finish()
        awaitIdle()

        assertEquals(0, label.propertyChangeListeners.count { it === listener })
    }

    private class DeclarerElement(
        private val created: MutableList<DeclarerNode>,
    ) : SwingModifier.NodeElement<JLabel, DeclarerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): DeclarerNode = DeclarerNode().also { created.add(it) }

        override fun update(node: DeclarerNode) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    private class DeclarerNode : DelegatingNode<JLabel>() {
        fun declare(elements: List<SwingModifier.NodeElement<*, *>>) = declareElements(elements)
    }

    private data class WindingElement(
        val listener: PropertyChangeListener,
        val created: MutableList<WindingNode>,
        val needed: Boolean,
    ) : SwingModifier.NodeElement<JLabel, WindingNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "winding"

        override fun needsNode(scope: NodeDemandScope): Boolean = needed

        override fun create(): WindingNode = WindingNode(listener).also { created.add(it) }

        override fun update(node: WindingNode) = Unit
    }

    private class WindingNode(
        private val listener: PropertyChangeListener,
    ) : SwingModifier.ComponentNode<JLabel>() {
        private var finished = false

        override val isIdle: Boolean get() = finished

        fun finish() {
            finished = true
            idle()
        }

        override fun onAttach() = component.addPropertyChangeListener(listener)

        override fun onDetach() = component.removePropertyChangeListener(listener)
    }
}
