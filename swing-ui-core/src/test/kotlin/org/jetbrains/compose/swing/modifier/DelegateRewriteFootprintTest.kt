// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Declare
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Name
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.ToolTipText
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

private val Foreground =
    ComponentPropertyDescriptor<JLabel, Color?>("foreground", { it.foreground }) { c, v -> c.foreground = v }

class DelegateRewriteFootprintTest {
    @Test
    fun aRewriteOnEventKeepsAnExternalValueOnADelegateOutsideItsFootprint() = runComposeSwingTest {
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = LabelNameElement then Standing,
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        awaitIdle()
        assertEquals("early", label.name)

        label.toolTipText = "external"
        label.name = "changed"

        assertEquals("early", label.name)
        assertEquals("external", label.toolTipText)
    }

    @Test
    fun aRewriteOnEventKeepsAnExternalOwnValueOutsideItsFootprint() = runComposeSwingTest {
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = LabelNameElement then Standing,
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        awaitIdle()

        label.foreground = Color.BLUE
        label.name = "changed"

        assertEquals("early", label.name)
        assertEquals(Color.BLUE, label.foreground)
    }

    @Test
    fun aRewriteOnEventKeepsAnExternalValueOfALaterSiblingOutsideItsFootprint() = runComposeSwingTest {
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    LabelNameElement then Standing then
                        SwingModifier.property(ToolTipText, "later"),
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        awaitIdle()

        label.toolTipText = "external"
        label.name = "changed"

        assertEquals("early", label.name)
        assertEquals("external", label.toolTipText)
    }

    private object LabelNameElement : SwingModifier.NodeElement<JLabel, EarlyNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "name"
        override val rewriteOn: List<String> get() = listOf("name")
        override val declaredValues get() = mapOf("name" to "early")

        override fun create(): EarlyNode = EarlyNode()

        override fun update(node: EarlyNode) {
            node.component.name = "early"
        }

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = name.hashCode()
    }

    private class EarlyNode : SwingModifier.ComponentNode<JLabel>() {
        private var original: String? = null

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }
    }

    private object Standing : SwingModifier.NodeElement<JLabel, StandingNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "standing"
        override val heldProperties: Set<String> get() = setOf("opaque")

        override fun create(): StandingNode = StandingNode()

        override fun update(node: StandingNode) = node.write()

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = name.hashCode()
    }

    private class StandingNode : DelegatingNode<JLabel>() {
        private var delegatesAdded = false

        fun write() {
            declareProperties(listOf(ComponentProperty(Foreground, Color.RED)))
            if (delegatesAdded) return
            delegatesAdded = true
            delegate(Declare(listOf(ComponentProperty(Name, "early"))))
            delegate(Declare(listOf(ComponentProperty(ToolTipText, "declared"))))
        }
    }
}
