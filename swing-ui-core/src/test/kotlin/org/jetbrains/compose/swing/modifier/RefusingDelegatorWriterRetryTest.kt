// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import javax.swing.JButton
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private val LocalRefuseDelegate = compositionLocalOf { false }

class RefusingDelegatorWriterRetryTest {
    @ParameterizedTest(name = "writes a direct property: {0}")
    @ValueSource(booleans = [false, true])
    fun aTrailingWriterUpdateDoesNotRetryARefusedDelegate(writesDirectProperty: Boolean) = runComposeSwingTest {
        var refuse by mutableStateOf(false)
        var name by mutableStateOf("old")
        val providedRefusal = LocalRefuseDelegate providesComputed { refuse }
        val delegator = LocalDelegator(writesDirectProperty)
        setContent {
            CompositionLocalProvider(providedRefusal) {
                SwingNode(factory = ::JLabel, modifier = SwingModifier then delegator then NameWriter(name))
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("old") { this.name }
        label.assertProperty(!writesDirectProperty) { isEnabled }

        refuse = true
        val failure = assertFailsWith<IllegalStateException> { awaitIdle() }
        assertTrue(failure.message.orEmpty().contains("buttonOnly"))

        name = "new"
        awaitIdle()
        label.assertProperty("new") { this.name }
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

    private data class LocalDelegator(
        val writesDirectProperty: Boolean,
    ) : SwingModifier.NodeElement<JLabel, LocalDelegator.RefusingLocalNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String>
            get() = if (writesDirectProperty) setOf("enabled") else emptySet()
        override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>>
            get() = if (writesDirectProperty) listOf(ComponentProperties.enabled) else emptyList()
        override val declaredValues: Map<String, Any?> get() = mapOf("writesDirectProperty" to writesDirectProperty)

        override fun create(): RefusingLocalNode = RefusingLocalNode()

        override fun update(node: RefusingLocalNode) {
            if (writesDirectProperty) node.component.isEnabled = false
            node.updateDelegate()
        }

        class RefusingLocalNode :
            DelegatingNode<JLabel>(),
            CompositionLocalConsumerModifierNode {
            fun updateDelegate() {
                declareElements(if (currentValueOf(LocalRefuseDelegate)) listOf(ButtonOnly) else emptyList())
            }
        }
    }

    private data class RefusingDelegatorElement(
        val sink: MutableList<RefusingNode>,
        val elements: List<SwingModifier.NodeElement<*, *>>,
    ) : SwingModifier.NodeElement<JLabel, RefusingNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "delegator"

        override fun create(): RefusingNode = RefusingNode().also { sink += it }

        override fun update(node: RefusingNode) = node.declare(elements)
    }

    private class RefusingNode : DelegatingNode<JLabel>() {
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
