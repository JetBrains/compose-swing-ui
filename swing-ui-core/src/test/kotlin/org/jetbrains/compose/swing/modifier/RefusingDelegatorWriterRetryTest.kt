// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.core.OnDemandComposition
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JButton
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RefusingDelegatorWriterRetryTest {
    @Test
    fun anOuterPassRetriesEqualElementsAfterASettleRefusal() = runComposeSwingTest {
        lateinit var parent: CompositionContext
        setContent { parent = rememberCompositionContext() }
        var replace by mutableStateOf(false)
        var append by mutableStateOf(false)
        val declarers = mutableListOf<RefusingNode>()
        val composition =
            OnDemandComposition(parent) {
                val delegator = RefusingDelegatorElement(declarers, if (replace) listOf(ButtonOnly) else emptyList())
                val modifier = SwingModifier then delegator then NameWriter(if (replace) "new" else "old")
                SwingNode(factory = { JLabel() }, modifier = if (append) modifier then Marker else modifier)
            }
        try {
            val label = composition.recompose {} as JLabel
            val declarer = declarers.single()
            assertEquals("old", label.name)

            assertFailsWith<IllegalStateException> { composition.recompose { replace = true } }
            assertEquals("old", label.name)

            val updates = declarer.updates
            declarer.retryElements = emptyList()
            composition.recompose {
                replace = true
                append = true
            }

            assertEquals(updates + 1, declarer.updates)
            assertEquals("new", label.name)
        } finally {
            composition.dispose()
        }
    }

    @Test
    fun anUnrelatedOuterChangeRetriesEqualElementsAfterAStandaloneRefusal() = runComposeSwingTest {
        var append by mutableStateOf(false)
        val declarers = mutableListOf<RefusingNode>()
        setContent {
            val modifier = SwingModifier then RefusingDelegatorElement(declarers, emptyList()) then NameWriter("old")
            SwingNode(factory = { JLabel() }, modifier = if (append) modifier then Marker else modifier)
        }
        val label = onNodeOfType<JLabel>().fetch()
        val declarer = declarers.single()
        assertEquals("old", label.name)

        assertFailsWith<IllegalStateException> { declarer.declare(listOf(ButtonOnly)) }
        val updates = declarer.updates
        label.name = "manual"
        append = true
        awaitIdle()

        assertEquals(updates + 1, declarer.updates)
        assertEquals("old", label.name)
    }

    @Test
    fun aWriterBehindARefusingDelegatorIsUpdatedByTheNextValidDeclaration() = runComposeSwingTest {
        var refuse by mutableStateOf(false)
        val declarers = mutableListOf<RefusingNode>()
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        RefusingDelegatorElement(declarers, if (refuse) listOf(ButtonOnly) else emptyList()) then
                        NameWriter(if (refuse) "new" else "old"),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("old") { name }

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        declarers.single().declare(listOf(Marker))

        label.assertProperty("new") { name }
    }

    @Test
    fun aWriterBehindARefusingDelegatorIsUpdatedWhenTheNodeRepeatsItsLastValidDeclaration() = runComposeSwingTest {
        var refuse by mutableStateOf(false)
        val declarers = mutableListOf<RefusingNode>()
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        RefusingDelegatorElement(declarers, if (refuse) listOf(ButtonOnly) else emptyList()) then
                        NameWriter(if (refuse) "new" else "old"),
            )
        }
        val label = onNodeOfType<JLabel>().assertExists()

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        declarers.single().declare(emptyList())

        label.assertProperty("new") { name }
    }

    private data class RefusingDelegatorElement(
        val sink: MutableList<RefusingNode>,
        val elements: List<SwingModifier.NodeElement<*, *>>,
    ) : SwingModifier.NodeElement<JLabel, RefusingNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "delegator"

        override fun create(): RefusingNode = RefusingNode().also { sink += it }

        override fun update(node: RefusingNode) {
            node.updates++
            node.declare(node.retryElements ?: elements)
        }
    }

    private class RefusingNode : DelegatingNode<JLabel>() {
        var updates = 0
        var retryElements: List<SwingModifier.NodeElement<*, *>>? = null

        fun declare(elements: List<SwingModifier.NodeElement<*, *>>) = declareElements(elements)
    }

    private data class NameWriter(
        val value: String,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "nameWriter"
        override val heldProperties: Set<String> get() = setOf("name")
        override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>>
            get() = listOf(ComponentPropertyFixtures.Name)

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) {
            node.component.name = value
        }
    }

    private data object Marker : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "marker"

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }

    private object ButtonOnly : SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
        override val targetType: Class<JButton> get() = JButton::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "buttonOnly"

        override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }
}
