// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.beans.PropertyChangeListener
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A declared list whose live-callback element is replaced by an instance carrying a new callback reaches the node
 * as a modifier chain does. The pass is a recomposition: the declarer's update runs because its own callback changed.
 */
class DeclaredLiveCallbackElementTest {
    @Test
    fun declaredLiveCallbackElementWithANewCallbackReachesTheListenerOfADelegate() = runComposeSwingTest {
        var generation by mutableIntStateOf(0)
        val calls = mutableListOf<String>()
        setContent {
            val current = generation
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then DeclaringElement(callback = { calls += "gen$current" }),
            )
        }
        val label = onNodeOfType<JLabel>().fetch()
        label.name = "a"
        generation = 1
        awaitIdle()
        label.name = "b"

        assertEquals(listOf("gen0", "gen1"), calls)
    }

    @Test
    fun theSameLiveCallbackElementInAPlainChainReachesTheListener() = runComposeSwingTest {
        var generation by mutableIntStateOf(0)
        val calls = mutableListOf<String>()
        setContent {
            val current = generation
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then LiveElement(callback = { calls += "gen$current" }),
            )
        }
        val label = onNodeOfType<JLabel>().fetch()
        label.name = "a"
        generation = 1
        awaitIdle()
        label.name = "b"

        assertEquals(listOf("gen0", "gen1"), calls)
    }

    private class LiveNode(
        var callback: () -> Unit,
    ) : SwingModifier.ComponentNode<JLabel>() {
        private val listener = PropertyChangeListener { callback() }

        override fun onAttach() = component.addPropertyChangeListener("name", listener)

        override fun onDetach() = component.removePropertyChangeListener("name", listener)
    }

    /** Equal on the registration and the callback identity, as the equals contract asks. */
    private class LiveElement(
        val callback: () -> Unit,
    ) : SwingModifier.NodeElement<JLabel, LiveNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val additive: Boolean get() = true
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "live"

        override fun create(): LiveNode = LiveNode(callback)

        override fun update(node: LiveNode) {
            node.callback = callback
        }

        override fun reuse(
            node: LiveNode,
            next: SwingModifier.NodeElement<*, *>,
        ): Boolean {
            if (next !is LiveElement) return false
            node.callback = next.callback
            return true
        }

        override fun equals(other: Any?): Boolean = other is LiveElement && other.callback === callback

        override fun hashCode(): Int = System.identityHashCode(callback)
    }

    private class DeclaringElement(
        val callback: () -> Unit,
    ) : SwingModifier.NodeElement<JLabel, DeclaringNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declaring"

        override fun create(): DeclaringNode = DeclaringNode()

        override fun update(node: DeclaringNode) = node.declare(LiveElement(callback))

        // Own callback changes must reach update, so the declarer is unequal whenever the callback is.
        override fun equals(other: Any?): Boolean = other is DeclaringElement && other.callback === callback

        override fun hashCode(): Int = System.identityHashCode(callback)
    }

    private class DeclaringNode : DelegatingNode<JLabel>() {
        fun declare(element: LiveElement) = declareElements(listOf(element))
    }
}
