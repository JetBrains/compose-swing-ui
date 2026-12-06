// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

class IncompatibleDeclaredElementAppliesNothingTest {
    @Test
    fun anIncompatibleDeclaredElementLeavesTheSameUpdatesDeclaredPropertyForTheNextValidUpdate() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        created = null
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        LabelDeclarationElement(
                            staged = if (phase == 0) null else "declared",
                            elements = if (phase == 1) listOf(ButtonOnlyElement) else emptyList(),
                        ),
            )
        }
        val label = onNodeOfType<JLabel>()
        val names = mutableListOf<Any?>()
        label.fetch().addPropertyChangeListener("name") { names.add(it.newValue) }

        phase = 1
        assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals(emptyList(), names)
        label.assertProperty(null) { this.name }

        // A throw out of an update block ends recomposition, so the next valid update is the node's own call.
        checkNotNull(created).declare("declared", emptyList())
        awaitIdle()

        assertEquals(listOf<Any?>("declared"), names)
        label.assertProperty("declared") { this.name }
    }

    private companion object {
        var created: DeclarerNode? = null
    }

    private data class LabelDeclarationElement(
        val staged: String?,
        val elements: List<SwingModifier.NodeElement<*, *>>,
    ) : SwingModifier.NodeElement<JLabel, DeclarerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): DeclarerNode = DeclarerNode().also { created = it }

        override fun update(node: DeclarerNode) = node.declare(staged, elements)
    }

    private class DeclarerNode : DelegatingNode<JLabel>() {
        fun declare(
            staged: String?,
            elements: List<SwingModifier.NodeElement<*, *>>,
        ) {
            declareProperties(
                if (staged == null) emptyList() else listOf(ComponentProperty(ComponentPropertyFixtures.Name, staged)),
            )
            declareElements(elements)
        }
    }

    private object ButtonOnlyElement : SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
        override val targetType: Class<JButton> get() = JButton::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "buttonOnly"

        override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }
}
