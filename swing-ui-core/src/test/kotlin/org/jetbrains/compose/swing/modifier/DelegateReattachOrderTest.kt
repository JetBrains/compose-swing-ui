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
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestMeasurementParentProtocol
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.FlowLayout
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A component moved into another composition reattaches a delegator's delegates at the delegator's position, so a
 * later direct node sees them in `onAttach`.
 */
internal class DelegateReattachOrderTest {
    @Test
    fun aDirectNodeAfterADelegatorReadsTheDelegatesWriteInOnAttachAfterAMove() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        val reads = mutableListOf<String?>()
        val moved =
            movableContentOf {
                SwingNode(
                    factory = { JLabel() },
                    modifier = SwingModifier.chain(reads, mutableListOf()),
                )
            }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        assertEquals(listOf<String?>("child"), reads, "the first attach sees the delegate's write")
        reads.clear()

        inOuter = true
        awaitIdle()

        assertEquals(listOf<String?>("child"), reads, "the attach at the destination sees the delegate's write")
    }

    @Test
    fun aDirectNodeAfterADelegatorVisitsTheDelegateInOnAttachAfterAMove() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        val visits = mutableListOf<List<String>>()
        val moved =
            movableContentOf {
                SwingNode(
                    factory = { JLabel() },
                    modifier = SwingModifier.chain(mutableListOf(), visits),
                )
            }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        assertEquals(listOf(listOf("ProbeWriterNode", "ProbeReaderNode")), visits, "the first attach visits both")
        visits.clear()

        inOuter = true
        awaitIdle()

        assertEquals(
            listOf(listOf("ProbeWriterNode", "ProbeReaderNode")),
            visits,
            "the attach at the destination visits the delegate at its delegator's position",
        )
    }

    @Test
    fun aDirectNodeReadsTheRedeclaredLayoutValueInOnAttachAfterAMove() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        val reads = mutableListOf<String?>()
        val modifier = SwingModifier then LayoutDelegator then LayoutValueReader { reads += it }
        val moved = movableContentOf { SwingNode(factory = { JLabel("probe") }, modifier = modifier) }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        val label = onNodeWithText("probe").fetch()
        assertEquals(listOf<String?>("source"), reads)
        reads.clear()

        inOuter = true
        awaitIdle()

        onNodeWithText("probe").assertProperty(true) { this === label }
        assertEquals(listOf<String?>("destination"), reads)
    }

    private fun SwingModifier.chain(
        reads: MutableList<String?>,
        visits: MutableList<List<String>>,
    ): SwingModifier = this then ProbeDelegator then ProbeReader(reads, visits)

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

    private data object LayoutDelegator : SwingModifier.NodeElement<JLabel, LayoutDelegatorNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "layoutDelegator"

        override fun create(): LayoutDelegatorNode = LayoutDelegatorNode()

        override fun update(node: LayoutDelegatorNode) = Unit
    }

    private class LayoutDelegatorNode : DelegatingNode<JLabel>() {
        private var attachedOnce = false

        override fun onAttach() {
            val value = if (attachedOnce) "destination" else "source"
            attachedOnce = true
            declareLayoutElements(listOf(LayoutValue(value)))
        }
    }

    private data class LayoutValue(
        val value: String,
    ) : ParentLayoutNodeElement<LayoutValueNode>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("value" to value)
        override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol
        override val additive: Boolean get() = true

        override fun create(): LayoutValueNode = LayoutValueNode(value)

        override fun update(node: LayoutValueNode) {
            node.value = value
        }
    }

    private class LayoutValueNode(
        var value: String,
    ) : ParentLayoutNode() {
        override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol
    }

    private data class LayoutValueReader(
        val read: (String?) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, LayoutValueReaderNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "reader"
        override val additive: Boolean get() = true

        override fun create(): LayoutValueReaderNode = LayoutValueReaderNode(read)

        override fun update(node: LayoutValueReaderNode) = Unit
    }

    private class LayoutValueReaderNode(
        private val read: (String?) -> Unit,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() {
            var value: String? = null
            visitDeclaredNodes { if (it is LayoutValueNode) value = it.value }
            read(value)
        }
    }

    private data object ProbeDelegator : SwingModifier.NodeElement<JLabel, ProbeDelegatorNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "probeDelegator"

        override fun create(): ProbeDelegatorNode = ProbeDelegatorNode()

        override fun update(node: ProbeDelegatorNode) = node.declare()
    }

    private class ProbeDelegatorNode : DelegatingNode<JLabel>() {
        private var declaredOnce = false

        fun declare() {
            if (declaredOnce) return
            declaredOnce = true
            delegate(ProbeWriter)
        }
    }

    private data object ProbeWriter : SwingModifier.NodeElement<JLabel, ProbeWriterNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "probeWriter"
        override val additive: Boolean get() = true

        override fun create(): ProbeWriterNode = ProbeWriterNode()

        override fun update(node: ProbeWriterNode) {
            node.component.name = "child"
        }
    }

    private class ProbeWriterNode : SwingModifier.ComponentNode<JLabel>() {
        private var original: String? = null

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }
    }

    private class ProbeReader(
        private val reads: MutableList<String?>,
        private val visits: MutableList<List<String>>,
    ) : SwingModifier.NodeElement<JLabel, ProbeReaderNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "probeReader"
        override val additive: Boolean get() = true

        override fun create(): ProbeReaderNode = ProbeReaderNode(reads, visits)

        override fun update(node: ProbeReaderNode) = Unit

        override fun equals(other: Any?): Boolean = other is ProbeReader

        override fun hashCode(): Int = ProbeReader::class.hashCode()
    }

    private class ProbeReaderNode(
        private val reads: MutableList<String?>,
        private val visits: MutableList<List<String>>,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() {
            reads += component.name
            val seen = mutableListOf<String>()
            visitDeclaredNodes { seen += it.javaClass.simpleName }
            visits += seen
        }
    }
}
