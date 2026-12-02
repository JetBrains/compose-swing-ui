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
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

private val LocalPendingName = compositionLocalOf { "default" }

class PendingDelegatorLocalRefreshWritersTest {
    @Test
    fun aLaterWriterKeepsItsValueWhenALocalChangeLeavesAnEarlierDelegatorDeclarationsPending() = runComposeSwingTest {
        var name by mutableStateOf("first")
        setContent {
            CompositionLocalProvider(LocalPendingName provides name) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then PendingNameDeclarer() then
                            SwingModifier.property(ComponentPropertyFixtures.Name, "after"),
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals("after", label.name)

        name = "second"
        awaitIdle()

        assertEquals("after", label.name)
    }

    @Test
    fun aRetainedDelegateWriterReplaysAfterItsDelegatorWritesDuringLocalRefresh() = runComposeSwingTest {
        var name by mutableStateOf("first")
        val writer = ComponentPropertyFixtures.ManualName("after")
        setContent {
            CompositionLocalProvider(LocalPendingName provides name) {
                SwingNode(factory = { JLabel() }, modifier = PendingNameDeclarer(writer))
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals("after", label.name)

        name = "second"
        awaitIdle()

        assertEquals("after", label.name)
    }

    @Test
    fun aLaterUnchangedNodeReplaysItsDeclaredPropertiesAfterLocalRefresh() = runComposeSwingTest {
        var name by mutableStateOf("early1")
        val later =
            ComponentPropertyFixtures.Declare(
                listOf(ComponentProperty(ComponentPropertyFixtures.Name, "delegate")),
            )
        setContent {
            CompositionLocalProvider(LocalPendingName provides name) {
                SwingNode(factory = { JLabel() }, modifier = PendingNameDeclarer() then later)
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals("delegate", label.name)

        name = "early2"
        awaitIdle()

        assertEquals("delegate", label.name)
    }

    private data class PendingNameDeclarer(
        val writer: ComponentPropertyFixtures.ManualName? = null,
    ) : SwingModifier.NodeElement<JLabel, PendingNameDeclarerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = setOf("name")
        override val name: String get() = "pendingNameDeclarer"

        override fun create(): PendingNameDeclarerNode = PendingNameDeclarerNode()

        override fun update(node: PendingNameDeclarerNode) = node.declare(writer)
    }

    private class PendingNameDeclarerNode :
        DelegatingNode<JLabel>(),
        CompositionLocalConsumerModifierNode {
        private var original: String? = null

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }

        fun declare(writer: ComponentPropertyFixtures.ManualName?) {
            val value = currentValueOf(LocalPendingName)
            component.name = value
            val marker = Marker(value)
            declareElements(if (writer == null) listOf(marker) else listOf(marker, writer))
        }
    }

    private data class Marker(
        val value: String,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val additive: Boolean get() = true
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "marker"

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }
}
