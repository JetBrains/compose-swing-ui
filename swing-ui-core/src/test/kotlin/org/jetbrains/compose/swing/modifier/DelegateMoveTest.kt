// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestMeasurementParentProtocol
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.FlowLayout
import java.beans.PropertyChangeListener
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class DelegateMoveTest {
    @Test
    fun aLayoutNodeLeftOutOfAReplacementDeclaredOnDestinationAttachDoesNotAttachAtTheDestination() =
        runComposeSwingTest {
            var inOuter by mutableStateOf(false)
            val log = mutableListOf<String>()
            val modifier =
                SwingModifier then
                    MoveDelegator(
                        layout = listOf(MoveLayout("x", log), MoveLayout("y", log)),
                        replacement = listOf(MoveLayout("y", log)),
                    )
            val moved = movableContentOf { SwingNode(factory = { JLabel() }, modifier = modifier) }
            nestedContent({ inOuter }, moved)
            awaitIdle()
            log.clear()

            inOuter = true
            awaitIdle()

            assertEquals(listOf("attach y"), log.filter { it.startsWith("attach") }.map { it.substringBeforeLast(' ') })
        }

    @Test
    fun aLayoutNodeAfterAWriterDelegateReadsTheWrittenValueWhenItAttachesAtTheDestination() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        val log = mutableListOf<String>()
        val modifier =
            SwingModifier then
                MoveDelegator(writer = MoveNameWriter("written"), layout = listOf(MoveLayout("probe", log)))
        val moved = movableContentOf { SwingNode(factory = { JLabel() }, modifier = modifier) }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        log.clear()

        inOuter = true
        awaitIdle()

        assertEquals(listOf("attach probe written"), log.filter { it.startsWith("attach") })
    }

    @Test
    fun anUnchangedLayoutNodeThatRecomputesItsValueOnAttachHandsTheListenerTheNewValueAfterAMove() =
        runComposeSwingTest {
            var inOuter by mutableStateOf(false)
            val modifier = SwingModifier then MoveLayout("probe", mutableListOf())
            val moved = movableContentOf { SwingNode(factory = { MoveListeningLabel() }, modifier = modifier) }
            nestedContent({ inOuter }, moved)
            awaitIdle()
            onNodeOfType<MoveListeningLabel>().assertProperty(
                listOf(listOf("probe")),
                "the first attach hands its value",
            ) { handoffs.last() }

            inOuter = true
            awaitIdle()

            onNodeOfType<MoveListeningLabel>().assertProperty(
                listOf(listOf("probe", "probe")),
                "the attach at the destination hands the recomputed value",
            ) { handoffs.last() }
        }

    @Test
    fun aMoveWhoseDestinationAttachFailsDetachesTheNodesThatDidNotAttachAndReportsTheFailure() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        val log = mutableListOf<String>()
        val nodes = mutableListOf<AttachProbeNode>()
        val modifier =
            SwingModifier then
                AttachProbe("first", log, nodes) then
                AttachProbe("second", log, nodes, failsOnMove = true) then
                AttachProbe("third", log, nodes)
        val moved = movableContentOf { SwingNode(factory = { JLabel() }, modifier = modifier) }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        log.clear()

        inOuter = true
        val thrown = assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals("second refuses the destination", thrown.message)
        assertEquals(
            listOf(
                "detach third",
                "detach second",
                "detach first",
                "attach first",
                "attach second",
                "detach second",
            ),
            log,
            "the node whose attach failed is detached again",
        )
        assertTrue(nodes[0].isAttached, "a node that attached before the failure stays attached")
        assertFalse(nodes[1].isAttached, "the node whose attach failed is not left attached")
        assertFalse(nodes[2].isAttached, "a node the failure kept from attaching is not left attached")
    }

    @Test
    fun aFailedDestinationDelegatorAttachDoesNotDetachAnUnstartedDelegate() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        val events = mutableListOf<String>()
        val refusal = IllegalStateException("delegator refused destination attachment")
        val modifier = RefusingDelegator(ListenerElement { events += it }, refusal)
        val moved = movableContentOf { SwingNode(factory = ::JLabel, modifier = modifier) }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        assertEquals(listOf("attach"), events, "the listener attaches once in the nested composition")

        inOuter = true
        assertEquals(refusal.message, assertFailsWith<IllegalStateException> { awaitIdle() }.message)

        assertEquals(listOf("attach", "detach"), events, "only the source attachment has a listener to detach")
    }

    private fun ComposeSwingTest.nestedContent(
        inOuter: () -> Boolean,
        moved: @Composable () -> Unit,
    ) {
        setContent {
            val context = rememberCompositionContext()
            NestedContentHost(layout = RecordingMeasurementLayout(FlowLayout()), parent = context) {
                if (!inOuter()) moved()
            }
            SwingNode(factory = { JPanel(RecordingMeasurementLayout(FlowLayout())) }) {
                if (inOuter()) moved()
            }
        }
    }

    private class MoveLayout(
        private val label: String,
        private val log: MutableList<String>,
    ) : ParentLayoutNodeElement<MoveLayoutNode>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("label" to label)

        override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol
        override val additive: Boolean get() = true

        override fun create(): MoveLayoutNode = MoveLayoutNode(label, log)

        override fun update(node: MoveLayoutNode) {
            node.label = label
        }

        override fun equals(other: Any?): Boolean = other is MoveLayout && other.label == label

        override fun hashCode(): Int = label.hashCode()
    }

    private class MoveLayoutNode(
        var label: String,
        private val log: MutableList<String>,
    ) : ParentLayoutNode() {
        var labelsAtAttach = emptyList<String>()
            private set

        override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol
        override val shouldAutoInvalidate: Boolean get() = true

        override fun onAttach() {
            labelsAtAttach += label
            log += "attach $label ${component.name}"
        }

        override fun onDetach() {
            log += "detach $label"
        }
    }

    private data class MoveDelegator(
        val writer: MoveNameWriter? = null,
        val layout: List<ParentLayoutElement>,
        val replacement: List<ParentLayoutElement>? = null,
    ) : SwingModifier.NodeElement<JLabel, MoveDelegatorNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "moveDelegator"

        override fun create(): MoveDelegatorNode = MoveDelegatorNode()

        override fun update(node: MoveDelegatorNode) = node.declare(this)
    }

    private class MoveDelegatorNode : DelegatingNode<JLabel>() {
        private var lastElement: MoveDelegator? = null
        private var attaches = 0

        fun declare(element: MoveDelegator) {
            if (lastElement != null) return
            lastElement = element
            element.writer?.let { delegate(it) }
            declareLayoutElements(element.layout)
        }

        override fun onAttach() {
            attaches++
            if (attaches > 1) lastElement?.replacement?.let { declareLayoutElements(it) }
        }
    }

    private data class MoveNameWriter(
        val value: String,
    ) : SwingModifier.NodeElement<JLabel, MoveNameWriterNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "name"
        override val additive: Boolean get() = true

        override fun create(): MoveNameWriterNode = MoveNameWriterNode()

        override fun update(node: MoveNameWriterNode) {
            node.component.name = value
        }
    }

    private class MoveNameWriterNode : SwingModifier.ComponentNode<JLabel>() {
        private var original: String? = null

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }
    }

    private class MoveListeningLabel :
        JLabel(),
        DeclaredNodesListener {
        val handoffs = mutableListOf<List<List<String>>>()

        override fun onDeclaredNodesChanged(
            componentNode: SwingComponentNode<*>,
            nodes: List<SwingModifier.Node>,
        ) {
            handoffs += nodes.map { (it as MoveLayoutNode).labelsAtAttach }
        }
    }

    private data class RefusingDelegator(
        val listener: ListenerElement,
        val refusal: IllegalStateException,
    ) : SwingModifier.NodeElement<JLabel, RefusingDelegator.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "refusingDelegator"

        override fun create(): Node = Node(listener, refusal)

        override fun update(node: Node) = Unit

        class Node(
            private val listener: ListenerElement,
            private val refusal: IllegalStateException,
        ) : DelegatingNode<JLabel>() {
            private var attachedOnce = false

            override fun onAttach() {
                if (attachedOnce) throw refusal
                attachedOnce = true
                declareElements(listOf(listener))
            }
        }
    }

    private data class ListenerElement(
        val record: (String) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, ListenerElement.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node(record)

        override fun update(node: Node) = Unit

        class Node(
            private val record: (String) -> Unit,
        ) : SwingModifier.ComponentNode<JLabel>() {
            private val listener = PropertyChangeListener { record("text changed") }

            override fun onAttach() {
                component.addPropertyChangeListener("text", listener)
                record("attach")
            }

            override fun onDetach() {
                component.removePropertyChangeListener("text", listener)
                record("detach")
            }
        }
    }

    private data class AttachProbe(
        val label: String,
        val log: MutableList<String>,
        val nodes: MutableList<AttachProbeNode>,
        val failsOnMove: Boolean = false,
    ) : SwingModifier.NodeElement<JLabel, AttachProbeNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "attachProbe"
        override val key: Any get() = label

        override fun create(): AttachProbeNode = AttachProbeNode(label, log, failsOnMove).also { nodes += it }

        override fun update(node: AttachProbeNode) = Unit
    }

    private class AttachProbeNode(
        private val label: String,
        private val log: MutableList<String>,
        private val failsOnMove: Boolean,
    ) : SwingModifier.ComponentNode<JLabel>() {
        private var attaches = 0

        override fun onAttach() {
            attaches++
            log += "attach $label"
            if (failsOnMove && attaches > 1) error("$label refuses the destination")
        }

        override fun onDetach() {
            log += "detach $label"
        }
    }
}
