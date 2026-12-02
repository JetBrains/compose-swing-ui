// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A delegator's own `declareElements` call runs outside composition, so its refusal reaches the caller and the
 * recomposer survives. The unrelated outer update that follows is the next pass.
 */
class RefusedDeclarationConflictTest {
    @Test
    fun aRefusedConflictDoesNotRethrowOnTheNextUnrelatedUpdate() = runComposeSwingTest {
        val log = Log()
        val declarer = ConflictingDeclarationElement(log)
        var outer by mutableIntStateOf(0)
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then declarer then Outer(outer),
            )
        }
        val node = checkNotNull(log.node)
        node.declare(listOf(Leaf("a", 0, log)))
        assertEquals(listOf("a attach"), log.events)

        // Two unequal elements of one key, which disallows redeclaration: the owner's call is refused.
        assertFailsWith<IllegalStateException> { node.declare(listOf(Leaf("k", 1, log), Leaf("k", 2, log))) }

        // An unrelated modifier changes: the refused list is not declared again, so nothing throws.
        outer = 1
        awaitIdle()
        assertEquals(listOf("a attach", "a detach"), log.events)

        node.declare(listOf(Leaf("valid", 0, log)))
        assertEquals(listOf("a attach", "a detach", "valid attach"), log.events)
    }

    @Test
    fun aRefusedConflictDetachesTheUnmatchedDelegate() = runComposeSwingTest {
        val log = Log()
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then ConflictingDeclarationElement(log))
        }
        val node = checkNotNull(log.node)
        node.declare(listOf(Leaf("a", 0, log)))
        assertEquals(listOf("a attach"), log.events)

        assertFailsWith<IllegalStateException> { node.declare(listOf(Leaf("k", 1, log), Leaf("k", 2, log))) }

        // An unmatched node detaches first and stays gone if the new declaration throws.
        assertEquals(listOf("a attach", "a detach"), log.events)
    }

    private class Log {
        val events = mutableListOf<String>()
        var node: DeclarerNode? = null
    }

    private class ConflictingDeclarationElement(
        private val log: Log,
    ) : SwingModifier.NodeElement<JLabel, DeclarerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): DeclarerNode = DeclarerNode().also { log.node = it }

        override fun update(node: DeclarerNode) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    private class DeclarerNode : DelegatingNode<JLabel>() {
        fun declare(elements: List<SwingModifier.NodeElement<*, *>>) = declareElements(elements)
    }

    private data class Outer(
        val value: Int,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "outer"

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }

    private data class Leaf(
        val tag: String,
        val value: Int,
        val log: Log,
    ) : SwingModifier.NodeElement<JLabel, LeafNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val key: Any get() = tag
        override val allowsRedeclaration: Boolean get() = false
        override val name: String get() = "leaf"

        override fun create(): LeafNode = LeafNode(tag, log)

        override fun update(node: LeafNode) = Unit
    }

    private class LeafNode(
        private val tag: String,
        private val log: Log,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() {
            log.events += "$tag attach"
        }

        override fun onDetach() {
            log.events += "$tag detach"
        }
    }
}
