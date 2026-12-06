// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.core.SwingContentComposition
import org.jetbrains.compose.swing.node.CreatedNodeHolder
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.ListeningPanel
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.node.PanelProbeNode
import org.jetbrains.compose.swing.node.SwingApplier
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.invalidateBelow
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.awt.Component
import java.awt.event.MouseAdapter
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NodeDemandObservationTest {
    @Test
    fun aReplacementListenerReasksWhenItsProviderInvalidatesBelowOnDetach() = runComposeSwingTest {
        val log = ObservationLog()
        val initial = DemandListener("initial", log)
        val dependent = DemandListener("dependent", log) { it.findNearestAncestor(DemandProvider) != null }
        var element by mutableStateOf(initial)
        var provide by mutableStateOf(true)
        setContent {
            SwingNode(factory = ::JPanel, modifier = if (provide) DemandProvider else SwingModifier) {
                SwingNode(factory = { JLabel() }, modifier = element)
            }
        }
        val node = log.created.single()
        log.calls.clear()

        element = dependent
        awaitIdle()

        assertEquals(listOf("update dependent"), log.calls)
        assertSame(node, log.created.single())
        assertTrue(node.isAttached)
        log.calls.clear()

        provide = false
        awaitIdle()

        assertEquals(listOf("update dependent", "detach"), log.calls)
        assertSame(dependent, node.lastUpdate)
        assertFalse(node.isAttached)
    }

    @Test
    fun aRepeatedReplacementUsesItsOccurrenceToKeepOrRetireTheNode() = runComposeSwingTest {
        val log = ObservationLog()
        val firstAsks = mutableListOf<Int>()
        val first =
            DemandListener("first", log, additive = false) {
                firstAsks += it.occurrence
                true
            }
        val secondAsks = mutableListOf<Int>()
        val keepSecond =
            DemandListener("keep", log, additive = false) {
                secondAsks += it.occurrence
                it.occurrence == 1
            }
        val retireSecond = DemandListener("retire", log, additive = false) { it.occurrence == 0 }
        var second by mutableStateOf(DemandListener("second", log, additive = false))
        setContent { SwingNode(factory = { JLabel() }, modifier = first then second) }
        val (firstNode, secondNode) = log.created
        firstAsks.clear()
        log.calls.clear()

        second = keepSecond
        awaitIdle()

        assertTrue(firstAsks.isEmpty())
        assertEquals(listOf(1), secondAsks)
        assertEquals(listOf("update keep"), log.calls)
        assertTrue(secondNode.isAttached)
        log.calls.clear()

        second = retireSecond
        awaitIdle()

        assertEquals(listOf("update retire", "detach"), log.calls)
        assertEquals(listOf(firstNode, secondNode), log.created)
        assertTrue(firstNode.isAttached)
        assertFalse(secondNode.isAttached)
    }

    @Test
    fun aCallbackObservingTheComponentNodeStillHearsItsReadsWhileAnElementAsksDemand() = runComposeSwingTest {
        val demand = mutableIntStateOf(0)
        setContent { SwingNode(factory = { ListeningPanel() }, modifier = DemandingPanelProbe(demand)) }
        awaitIdle()
        val node =
            onNodeOfType<ListeningPanel>()
                .fetch()
                .events
                .single()
                .node
        val state = mutableIntStateOf(0)
        val heard = ArrayList<SwingComponentNode<*>>()
        node.observeReads({ heard += it }) { state.intValue }

        demand.intValue = 1
        awaitIdle()

        assertTrue(heard.isEmpty(), "the demand state does not wake a caller's observation")
        state.intValue = 1
        awaitIdle()

        assertEquals(listOf(node), heard, "the demand observation of the component leaves a caller's reads alone")

        demand.intValue = 2
        awaitIdle()

        assertEquals(listOf(node), heard, "a later demand change does not clear the caller's registration either")
    }

    @Test
    fun aFailingCreateKeepsTheLayoutOfANodeThatHasNotStartedItsExit() = runComposeSwingTest {
        val layout = InsetLayout()
        val updates = mutableListOf<LayoutExitNode>()
        val retained = LayoutDemand(needed = true) { updates += it }
        val retiring = retained.copy(needed = false)
        var fail by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(factory = { JLabel() }, modifier = if (fail) retiring then FailingCreate else retained)
            }
        }
        val child = onNodeOfType<JLabel>().fetch()
        val node = updates.single()
        val inset = layout.elementsOf(child).filterIsInstance<InsetNode>().single()
        updates.clear()
        layout.declarations.clear()

        fail = true
        assertEquals("create failed", assertFailsWith<IllegalStateException> { awaitIdle() }.message)

        assertTrue(node.isAttached)
        assertTrue(inset.isAttached)
        assertTrue(updates.isEmpty())
        assertEquals(listOf(inset), layout.elementsOf(child))
        assertTrue(layout.declarations.isEmpty())
    }

    @Test
    fun aStateFreeCustomFoldStartsNoOwnerObserver() = runComposeSwingTest {
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }

        val host = JPanel()
        val composition = SwingContentComposition.nested(parentContext, CreatedNodeHolder(host), host, ::SwingApplier)
        try {
            val modifier = FoldedListener(AttachDeclarer) { true }
            composition.setContent { SwingNode(factory = ::JLabel, modifier = modifier) }

            assertEquals(
                Color.RED,
                host.components
                    .filterIsInstance<JLabel>()
                    .single()
                    .foreground,
            )
            assertFalse(composition.snapshotObserver.isStarted)
        } finally {
            composition.dispose()
        }
    }
}

private class ObservationLog {
    val calls = mutableListOf<String>()
    val created = mutableListOf<DemandListenerNode>()
}

private data class DemandListener(
    val tag: String,
    val log: ObservationLog,
    override val additive: Boolean = true,
    val waitsForIdle: Boolean = false,
    val target: () -> Class<JLabel> = { JLabel::class.java },
    override val repeats: Boolean = !additive,
    val needs: (NodeDemandScope) -> Boolean = { true },
) : SwingModifier.NodeElement<JLabel, DemandListenerNode>() {
    override val declaredValues: Map<String, Any?>
        get() = mapOf("tag" to tag, "additive" to additive, "waitsForIdle" to waitsForIdle)

    override val targetType: Class<JLabel> get() = target()

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean = needs(scope)

    override fun create(): DemandListenerNode = DemandListenerNode(log, waitsForIdle).also { log.created += it }

    override fun update(node: DemandListenerNode) {
        node.lastUpdate = this
        log.calls += "update $tag"
    }
}

private class DemandListenerNode(
    private val log: ObservationLog,
    waitsForIdle: Boolean,
) : SwingModifier.ComponentNode<JLabel>() {
    val listener = object : MouseAdapter() {}
    var lastUpdate: DemandListener? = null
    private var finished = !waitsForIdle

    override val isIdle: Boolean get() = finished

    fun finish() {
        finished = true
        idle()
    }

    override fun onAttach() {
        component.addMouseListener(listener)
    }

    override fun onDetach() {
        component.removeMouseListener(listener)
        log.calls += "detach"
    }
}

/** Keeps its node only while the state it reads is not negative, so the component node holds a demand registration. */
private class DemandingPanelProbe(
    private val demand: State<Int>,
) : SwingModifier.NodeElement<ListeningPanel, PanelProbeNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("demand" to demand)

    override val targetType: Class<ListeningPanel> get() = ListeningPanel::class.java

    override fun needsNode(scope: NodeDemandScope): Boolean = demand.value >= 0

    override fun create(): PanelProbeNode = PanelProbeNode()

    override fun update(node: PanelProbeNode) = Unit

    override fun equals(other: Any?): Boolean = other is DemandingPanelProbe

    override fun hashCode(): Int = DemandingPanelProbe::class.hashCode()
}

private data object DemandProvider : SwingModifier.NodeElement<Component, DemandProvider.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node()

    override fun update(node: Node) = Unit

    class Node :
        SwingModifier.ComponentNode<Component>(),
        TraversableNode {
        override val traverseKey: DemandProvider get() = DemandProvider

        override fun onDetach() {
            invalidateBelow()
        }
    }
}

private data class LayoutDemand(
    val needed: Boolean,
    val onUpdate: (LayoutExitNode) -> Unit,
) : SwingModifier.NodeElement<JLabel, LayoutExitNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("needed" to needed)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean = needed

    override fun create(): LayoutExitNode = LayoutExitNode()

    override fun update(node: LayoutExitNode) {
        node.declare()
        onUpdate(node)
    }
}

private class LayoutExitNode : DelegatingNode<JLabel>() {
    override val isIdle: Boolean get() = false

    fun declare() = declareLayoutElements(listOf(Inset(1)))
}

private data object FailingCreate : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): SwingModifier.ComponentNode<JLabel> = error("create failed")

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}

internal data object AttachDeclarer : SwingModifier.NodeElement<JLabel, AttachDeclarer.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node()

    override fun update(node: Node) = Unit

    internal class Node : DelegatingNode<JLabel>() {
        override fun onAttach() {
            declareProperties(listOf(ComponentProperty(ComponentProperties.foreground, Color.RED)))
            declareLayoutElements(emptyList())
        }
    }
}

private data class FoldedListener(
    val listener: SwingModifier.Element,
    val include: () -> Boolean,
) : SwingModifier {
    override fun <R> foldIn(
        initial: R,
        operation: (R, SwingModifier.Element) -> R,
    ): R = if (include()) operation(initial, listener) else initial
}
