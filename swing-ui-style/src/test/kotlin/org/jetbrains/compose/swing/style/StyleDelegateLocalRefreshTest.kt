// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import kotlin.test.Test

class StyleDelegateLocalRefreshTest {
    @Test
    fun aDelegateReadingTheLocalOnAttachUpdatesWhenTheLocalMapChanges() = runComposeSwingTest {
        val updates = mutableListOf<Int>()
        assertLocalMapRefreshUpdatesDelegate(updates, stylePropertyOf<Unit> { CountingElement(updates) })
    }

    @Test
    fun aGrandchildReadingTheLocalOnAttachUpdatesThroughAnEqualIntermediateDelegator() = runComposeSwingTest {
        val updates = mutableListOf<Int>()
        assertLocalMapRefreshUpdatesDelegate(updates, stylePropertyOf<Unit> { IntermediateElement(updates) })
    }

    // The style is one instance and the delegates stay equal across resolves, so the only pass that can update the
    // delegate is the refresh the changed local map queues; the style reads the local, so its own node refreshes.
    private suspend fun ComposeSwingTest.assertLocalMapRefreshUpdatesDelegate(
        updates: List<Int>,
        property: SwingStyleProperty<Unit>,
    ) {
        var value by mutableStateOf("first")
        val style =
            SwingStyle<ProbeScope> {
                ProbeFirst.provide(if (LocalTone.currentValue.isNotEmpty()) "tone" else "none")
                property.provide(Unit)
            }
        setContent {
            CompositionLocalProvider(LocalTone provides value) {
                SwingNode(factory = { StyleProbe("probe") }, modifier = SwingModifier.styleable(PlainProbe, style))
            }
        }
        onProbe("probe").assertProperty("tone") { first }
        val mounted = updates.size

        value = "second"
        awaitIdle()

        onProbe("probe").assertProperty(mounted + 1, "the delegate that read the local on attach updated once") {
            updates.size
        }
    }
}

private val LocalTone = staticCompositionLocalOf { "default" }

private class CountingElement(
    private val updates: MutableList<Int>,
) : SwingModifier.NodeElement<Component, CountingElement.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val name: String get() = "counting"

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node()

    override fun update(node: Node) {
        updates += updates.size
    }

    // Every resolve builds an equal element, so a reapply is the local refresh's doing.
    override fun equals(other: Any?): Boolean = other is CountingElement && other.updates === updates

    override fun hashCode(): Int = System.identityHashCode(updates)

    class Node :
        SwingModifier.ComponentNode<Component>(),
        CompositionLocalConsumerModifierNode {
        override fun onAttach() {
            currentValueOf(LocalTone)
        }
    }
}

private class IntermediateElement(
    private val updates: MutableList<Int>,
) : SwingModifier.NodeElement<Component, IntermediateElement.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val name: String get() = "intermediate"

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node()

    override fun update(node: Node) = node.write(updates)

    override fun equals(other: Any?): Boolean = other is IntermediateElement && other.updates === updates

    override fun hashCode(): Int = System.identityHashCode(updates)

    // Reads no local and writes nothing: only its grandchild does.
    class Node : DelegatingNode<Component>() {
        private var inner: CountingElement.Node? = null

        fun write(updates: MutableList<Int>) {
            val element = CountingElement(updates)
            val node = inner
            if (node == null) inner = delegate(element) else updateDelegate(node, element)
        }
    }
}
