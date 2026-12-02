// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

private val LocalComplete = compositionLocalOf { false }

class DelegateUpdateFromCompletionTest {
    @Test
    fun nestedCompletionRunsBeforeItsOwnersCompletion() = runComposeSwingTest {
        val events = mutableListOf<String>()
        val inner = Completion { events += "inner" }
        val outer = Completion(inner) { events += "outer" }

        setContent { SwingNode(factory = ::JLabel, modifier = outer) }
        awaitIdle()

        assertEquals(listOf("inner", "outer"), events)
    }

    @Test
    fun aThrowingCompletionDoesNotRunAgainOnAnUnrelatedWrite() = runComposeSwingTest {
        var shouldComplete by mutableStateOf(false)
        var name by mutableStateOf("initial")
        val complete = mockk<() -> Unit>()
        every { complete() } throws IllegalStateException("completion failed") andThen Unit
        val provided = LocalComplete providesComputed { shouldComplete }
        val delegator = ObservedCompletion(complete)
        setContent {
            CompositionLocalProvider(provided) {
                SwingNode(factory = ::JLabel, modifier = delegator.name(name))
            }
        }

        shouldComplete = true
        assertEquals("completion failed", assertFailsWith<IllegalStateException> { awaitIdle() }.message)

        name = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("changed") { this.name }
        verify(exactly = 1) { complete() }
    }

    @Test
    fun aThrowingCompletionDuringRecompositionLeavesTheCompositionActive() = runComposeSwingTest {
        var modifier by mutableStateOf<SwingModifier>(SwingModifier)
        var name by mutableStateOf("initial")
        val failure = IllegalStateException("completion failed")
        val complete = mockk<() -> Unit>()
        every { complete() } throws failure
        setContent { SwingNode(factory = ::JLabel, modifier = modifier.name(name)) }
        awaitIdle()

        modifier = Completion(complete = complete)
        val reported = assertFailsWith<IllegalStateException> { awaitIdle() }

        name = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("changed") { this.name }
        assertSame(failure, reported)
        verify(exactly = 1) { complete() }
    }

    private data class ObservedCompletion(
        val complete: () -> Unit,
    ) : SwingModifier.NodeElement<JLabel, ObservedCompletion.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val declaredValues: Map<String, Any?> get() = mapOf("complete" to complete)

        override fun create(): Node = Node()

        override fun update(node: Node) = node.stage(complete)

        class Node :
            DelegatingNode<JLabel>(),
            CompositionLocalConsumerModifierNode {
            fun stage(complete: () -> Unit) {
                if (currentValueOf(LocalComplete)) afterDeclarationsApply(complete)
            }
        }
    }

    private data class Completion(
        val child: Completion? = null,
        val complete: () -> Unit,
    ) : SwingModifier.NodeElement<Component, Completion.Node>() {
        override val targetType: Class<Component> get() = Component::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override val name: String get() = "completion"

        override val declaredValues: Map<String, Any?> get() = mapOf(name to complete)

        override fun create(): Node = Node(this)

        override fun update(node: Node) = Unit

        class Node(
            private val element: Completion,
        ) : DelegatingNode<Component>() {
            override fun onAttach() {
                element.child?.let { delegate(it) }
                afterDeclarationsApply(element.complete)
            }
        }
    }
}
