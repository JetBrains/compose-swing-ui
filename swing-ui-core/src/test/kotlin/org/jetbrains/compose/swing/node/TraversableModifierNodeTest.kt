// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.runComposeSwingTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** Modifier node class and traverse key match independently. */
class TraversableModifierNodeTest {
    private val nodes = TraversalNodes()

    private fun ComposeSwingTest.setUpHierarchy() {
        setContent {
            with(nodes) {
                Panel(modifier = SwingModifier.node("Parent")) {
                    Panel(modifier = SwingModifier.node("ChildA")) {
                        Panel(modifier = SwingModifier.node("GrandchildA")) {}
                        Panel(modifier = SwingModifier.node("GrandchildB", nodeClass = ClassTwoNode::class.java)) {}
                        Panel(modifier = SwingModifier.node("GrandchildC", OTHER_KEY, ClassThreeNode::class.java)) {}
                    }
                    Panel(modifier = SwingModifier.node("ChildB", nodeClass = ClassTwoNode::class.java)) {
                        Panel(modifier = SwingModifier.node("GrandchildD")) {}
                        Panel(modifier = SwingModifier.node("GrandchildF", OTHER_KEY, ClassThreeNode::class.java)) {}
                    }
                    Panel(modifier = SwingModifier.node("ChildC", OTHER_KEY, ClassThreeNode::class.java)) {
                        Panel(modifier = SwingModifier.node("GrandchildG")) {}
                    }
                }
            }
        }
    }

    /** The nearest ancestor of class [T] among those with [key]. */
    private inline fun <reified T : TraversalNode> TraversalNode.nearest(key: String?): TraversableNode? {
        var nearest: TraversableNode? = null
        traverseAncestors(key) {
            if (it is T) nearest = it
            nearest == null
        }
        return nearest
    }

    @Test
    fun findNearestAncestor_ancestorsWithTheSameClass() = runComposeSwingTest {
        setUpHierarchy()

        assertSame(nodes["ChildA"], nodes["GrandchildA"].nearest<ClassOneNode>(SHARED_KEY))
        assertSame(nodes["Parent"], nodes["GrandchildD"].nearest<ClassOneNode>(SHARED_KEY))
        assertSame(nodes["Parent"], nodes["GrandchildG"].nearest<ClassOneNode>(SHARED_KEY))
    }

    @Test
    fun findNearestAncestor_ancestorsWithOutTheSameClass() = runComposeSwingTest {
        setUpHierarchy()

        assertNull(nodes["GrandchildB"].nearest<ClassTwoNode>(SHARED_KEY))
        assertNull(nodes["GrandchildC"].nearest<ClassThreeNode>(OTHER_KEY))
    }

    @Test
    fun findNearestAncestor_ancestorsWithTheSameKey() = runComposeSwingTest {
        setUpHierarchy()

        assertSame(nodes["ChildA"], nodes["GrandchildA"].findNearestAncestor(SHARED_KEY))
        assertSame(nodes["ChildB"], nodes["GrandchildD"].findNearestAncestor(SHARED_KEY))
        assertSame(nodes["Parent"], nodes["GrandchildG"].findNearestAncestor(SHARED_KEY))
        assertSame(nodes["ChildC"], nodes["GrandchildG"].findNearestAncestor(OTHER_KEY))
    }

    @Test
    fun findNearestAncestor_ancestorsWithoutTheSameKey() = runComposeSwingTest {
        setUpHierarchy()

        assertNull(nodes["GrandchildA"].findNearestAncestor(OTHER_KEY))
        assertNull(nodes["GrandchildB"].findNearestAncestor(OTHER_KEY))
        assertNull(nodes["GrandchildC"].findNearestAncestor(OTHER_KEY))
        assertNull(nodes["GrandchildF"].findNearestAncestor(OTHER_KEY))
    }

    @Test
    fun findNearestAncestor_nullKey() = runComposeSwingTest {
        setUpHierarchy()

        assertNull(nodes["GrandchildA"].findNearestAncestor(null))
        assertNull(nodes["GrandchildD"].findNearestAncestor(null))
        assertNull(nodes["GrandchildF"].findNearestAncestor(null))
    }

    @Test
    fun traverseAncestors_sameClass() = runComposeSwingTest {
        setUpHierarchy()

        fun visited(label: String) = nodes[label].ancestors(SHARED_KEY).count { it is ClassOneNode }

        assertEquals(2, visited("GrandchildA"))
        assertEquals(1, visited("GrandchildD"))
        assertEquals(1, visited("GrandchildG"))
    }

    @Test
    fun traverseAncestors_sameClassWithCancellation() = runComposeSwingTest {
        setUpHierarchy()
        var visits = 0

        nodes["GrandchildA"].traverseAncestors(SHARED_KEY) {
            visits++
            false
        }

        assertEquals(1, visits)
    }

    @Test
    fun traverseAncestors_sameKey() = runComposeSwingTest {
        setUpHierarchy()

        fun visited(
            label: String,
            key: String,
        ) = nodes[label].ancestors(key).map { it::class }

        assertEquals(listOf(ClassOneNode::class, ClassOneNode::class), visited("GrandchildA", SHARED_KEY))
        assertEquals(listOf(ClassTwoNode::class, ClassOneNode::class), visited("GrandchildD", SHARED_KEY))
        assertEquals(listOf(ClassOneNode::class), visited("GrandchildG", SHARED_KEY))
        assertEquals(listOf(ClassThreeNode::class), visited("GrandchildG", OTHER_KEY))
    }

    @Test
    fun traverseAncestors_differentKeyFromCallingNode() = runComposeSwingTest {
        setUpHierarchy()

        assertEquals(emptyList(), nodes["GrandchildA"].ancestors(OTHER_KEY))
        assertEquals(emptyList(), nodes["GrandchildD"].ancestors(OTHER_KEY))
    }

    @Test
    fun traverseAncestors_nullKey() = runComposeSwingTest {
        setUpHierarchy()
        listOf("GrandchildA", "GrandchildD", "GrandchildG").forEach { label ->
            assertEquals(emptyList(), nodes[label].ancestors(null))
        }
    }
}
