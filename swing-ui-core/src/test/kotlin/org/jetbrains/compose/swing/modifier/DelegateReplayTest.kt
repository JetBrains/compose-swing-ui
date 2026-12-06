// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

private val LocalDeclared = compositionLocalOf { "default" }

class DelegateReplayTest {
    @Test
    fun changingAWriterAndRemovingALaterListenerDelegateInOnePassDoesNotThrow() = runComposeSwingTest {
        var pass by mutableStateOf(1)
        setContent {
            SwingNode(
                factory = { ListeningLabel() },
                modifier =
                    SwingModifier then
                        Outer(
                            first = "w$pass",
                            second = ListenerElement,
                            updateSecond = false,
                            dropSecond = pass > 1,
                        ),
            )
        }
        val label = onNodeOfType<ListeningLabel>().fetch()
        assertEquals("w1", label.name)

        pass = 2
        awaitIdle()

        assertEquals("w2", label.name)
    }

    @Test
    fun aDelegateAppendedAfterAnOmittedWriterWritesLast() = runComposeSwingTest {
        var first by mutableStateOf("a")
        var appended by mutableStateOf<String?>(null)
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        Outer(first = first, second = NameWriter("b"), updateSecond = false, third = appended),
            )
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals("b", label.name)

        first = "a2"
        appended = "c"
        awaitIdle()

        assertEquals("c", label.name)
    }

    @Test
    fun aChangedNestedDelegatorKeepsItsRetainedWriterAfterAnEarlierWriterChanges() = runComposeSwingTest {
        var first by mutableStateOf("a")
        var tag by mutableStateOf(1)
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then Outer(first = first, second = NestedWriter("b", tag)),
            )
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals("b", label.name)

        first = "a2"
        tag = 2
        awaitIdle()

        assertEquals("b", label.name)
    }

    @Test
    fun aLaterWriterKeepsItsValueWhenADelegatingNodeRedeclaresTheProperty() = runComposeSwingTest {
        var declared by mutableStateOf("")
        setContent {
            CompositionLocalProvider(LocalDeclared provides declared) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then PropertyDeclarer then
                            SwingModifier.property(ComponentPropertyFixtures.Name, "later"),
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals("later", label.name)

        declared = "b"
        awaitIdle()

        assertEquals("later", label.name)
    }

    @Test
    fun aLaterForegroundWriterWinsOnFirstMountAndRemovalRestoresTheOriginal() = runComposeSwingTest {
        val colors = mutableListOf<Color>()
        val descriptor = ComponentProperties.foreground
        val listener = SwingModifier.propertyChangeListener("foreground") { colors += it.newValue as Color }
        val chain = listener then AttachDeclarer then SwingModifier.property(descriptor, Color.BLUE)
        var modifier by mutableStateOf<SwingModifier>(chain)
        setContent {
            SwingNode(
                factory = {
                    JLabel().apply { foreground = Color.BLACK }
                },
                modifier = modifier,
            )
        }

        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { foreground }
        assertEquals(listOf(Color.RED, Color.BLUE), colors)

        modifier = listener
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.BLACK) { foreground }
    }

    private class ListeningLabel :
        JLabel(),
        DeclaredNodesListener {
        override fun onDeclaredNodesChanged(
            componentNode: SwingComponentNode<*>,
            nodes: List<SwingModifier.Node>,
        ) = Unit
    }

    private data class Outer<N : SwingModifier.ComponentNode<JLabel>>(
        val first: String,
        val second: SwingModifier.NodeElement<JLabel, N>,
        val updateSecond: Boolean = true,
        val dropSecond: Boolean = false,
        val third: String? = null,
    ) : SwingModifier.NodeElement<JLabel, OuterNode<N>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "outer"

        override fun create(): OuterNode<N> = OuterNode()

        override fun update(node: OuterNode<N>) = node.write(this)
    }

    private class OuterNode<N : SwingModifier.ComponentNode<JLabel>> : DelegatingNode<JLabel>() {
        private var firstNode: NameWriterNode? = null
        private var secondNode: N? = null
        private var thirdNode: NameWriterNode? = null

        fun write(element: Outer<N>) {
            val earlier = firstNode
            val later = secondNode
            if (earlier == null || later == null) {
                firstNode = delegate(NameWriter(element.first))
                secondNode = delegate(element.second)
                return
            }
            updateDelegate(earlier, NameWriter(element.first))
            if (element.dropSecond) {
                undelegate(later)
            } else if (element.updateSecond) {
                updateDelegate(later, element.second)
            }
            val appended = element.third
            if (appended != null && thirdNode == null) thirdNode = delegate(NameWriter(appended))
        }
    }

    private data class NameWriter(
        val value: String,
    ) : SwingModifier.NodeElement<JLabel, NameWriterNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "nameWriter"
        override val additive: Boolean get() = true
        override val heldProperties: Set<String> get() = setOf("name")

        override fun create(): NameWriterNode = NameWriterNode()

        override fun update(node: NameWriterNode) {
            node.component.name = value
        }
    }

    private class NameWriterNode : SwingModifier.ComponentNode<JLabel>() {
        private var original: String? = null

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }
    }

    private data object PropertyDeclarer :
        SwingModifier.NodeElement<JLabel, PropertyDeclarerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "propertyDeclarer"

        override fun create(): PropertyDeclarerNode = PropertyDeclarerNode()

        override fun update(node: PropertyDeclarerNode) = node.declare()
    }

    private class PropertyDeclarerNode :
        DelegatingNode<JLabel>(),
        CompositionLocalConsumerModifierNode {
        fun declare() {
            val value = currentValueOf(LocalDeclared)
            declareProperties(
                if (value.isEmpty()) emptyList() else listOf(ComponentProperty(ComponentPropertyFixtures.Name, value)),
            )
        }
    }

    private data class NestedWriter(
        val value: String,
        val tag: Int,
    ) : SwingModifier.NodeElement<JLabel, NestedWriterNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "nestedWriter"

        override fun create(): NestedWriterNode = NestedWriterNode()

        override fun update(node: NestedWriterNode) = node.install(value)
    }

    private class NestedWriterNode : DelegatingNode<JLabel>() {
        private var writer: NameWriterNode? = null

        fun install(value: String) {
            if (writer == null) writer = delegate(NameWriter(value))
        }
    }

    private data object ListenerElement :
        SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val additive: Boolean get() = true
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "listener"

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }
}
