// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.NodeAttachScope
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.isCollected
import org.jetbrains.compose.swing.node.traverseAncestors
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.tooling.composedNode
import org.jetbrains.compose.swing.tooling.isDebugInspectorInfoEnabled
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.event.ActionListener
import java.lang.ref.WeakReference
import javax.swing.JButton
import javax.swing.JPanel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NodeDemandTest {
    @AfterTest
    fun turnInspectionOff() = runSwingTest { isDebugInspectorInfoEnabled = false }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aDeclarationWithoutANodeStartsNoneAndLosingDemandDetachesItsNode(delegated: Boolean) = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        val events = DemandEvents()
        val kept = SwingModifier.name("button")
        var needed by mutableStateOf(false)
        var value by mutableStateOf("initial")
        setContent {
            SwingNode(
                factory = ::JButton,
                modifier = kept then DemandListener(needed, value, events, delegated = delegated),
            )
        }
        val button = onNodeOfType<JButton>()
        button.assertProperty(kept) { composedNode()?.modifier }
        assertTrue(events.nodes.isEmpty())
        button.assertProperty(0) { actionListeners.size }

        needed = true
        awaitIdle()
        val listener = events.nodes.single()
        button.assertProperty(1) { actionListeners.size }
        needed = false
        awaitIdle()
        assertFalse(listener.isAttached)
        assertEquals(listOf("initial"), listener.updates)
        button.assertProperty(0) { actionListeners.size }
        button.assertProperty(kept) { composedNode()?.modifier }

        value = "while it needs no node"
        awaitIdle()
        assertEquals(listOf("initial"), listener.updates)
        button.assertProperty(kept) { composedNode()?.modifier }

        needed = true
        awaitIdle()
        val returned = events.nodes.last()
        assertEquals(2, events.nodes.size)
        assertTrue(returned.isAttached)
        assertEquals(listOf("while it needs no node"), returned.updates)
        val swingButton = returned.component
        needed = false
        awaitIdle()
        assertFalse(returned.isAttached)
        swingButton.text = "after detach"
        swingButton.doClick(0)
        button.assertProperty("after detach") { text }
    }

    @Test
    fun removingTheDeclarationDetachesWithoutAnExitUpdate() = runComposeSwingTest {
        val events = DemandEvents()
        var present by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = ::JButton,
                modifier = if (present) DemandListener(true, "live", events) else SwingModifier,
            )
        }
        val listener = events.nodes.single()
        present = false
        awaitIdle()

        assertFalse(listener.isAttached)
        assertEquals(listOf("live"), listener.updates)
        onNodeOfType<JButton>().assertProperty(0) { actionListeners.size }
    }

    @Test
    fun demandDeparturesDetachTogetherInReverseOrder() = runComposeSwingTest {
        val detached = mutableListOf<String>()
        lateinit var events: DemandEvents
        events =
            DemandEvents { node ->
                assertTrue(events.nodes.all { it.isAttached })
                assertTrue(events.nodes.all { it.updates.size == 1 })
                detached += node.updates.last()
            }
        var needed by mutableStateOf(true)
        setContent {
            val first = DemandListener(needed, "first", events)
            val second = DemandListener(needed, "second", events)
            SwingNode(factory = ::JButton, modifier = first then second)
        }

        needed = false
        awaitIdle()

        assertEquals(listOf("second", "first"), detached)
        assertTrue(events.nodes.none { it.isAttached })
    }

    @ParameterizedTest(name = "removed declaration is outer: {0}")
    @ValueSource(booleans = [true, false])
    fun removedAndWithoutANodeDeclarationsDetachInReverseOrder(removedIsOuter: Boolean) = runComposeSwingTest {
        val detached = mutableListOf<Pair<String, List<Boolean>>>()
        val visited = mutableListOf<TraversableNode>()
        lateinit var events: DemandEvents
        events =
            DemandEvents { node ->
                val value = node.updates.last()
                detached += value to events.nodes.map { it.isAttached }
                if (value == "removed") {
                    node.traverseAncestors(node.traverseKey) {
                        visited += it
                        true
                    }
                }
            }
        var active by mutableStateOf(true)
        setContent {
            val removed = if (active) AlwaysNeededListener("removed", events) else SwingModifier
            val retained = DemandListener(active, "retained", events)
            val modifier = if (removedIsOuter) removed then retained else retained then removed
            SwingNode(factory = ::JButton, modifier = modifier)
        }
        val removed = events.nodes.single { it.updates.single() == "removed" }
        val retained = events.nodes.single { it.updates.single() == "retained" }

        active = false
        awaitIdle()

        val expectedOrder = if (removedIsOuter) listOf("retained", "removed") else listOf("removed", "retained")
        assertEquals(expectedOrder.map { it to listOf(true, true) }, detached)
        assertEquals(if (removedIsOuter) emptyList() else listOf(retained), visited)
        assertEquals(listOf("removed"), removed.updates)
        assertEquals(listOf("retained"), retained.updates)
        assertFalse(removed.isAttached)
        assertFalse(retained.isAttached)
    }

    @Test
    fun stylePropertyDemandAndDetachmentBelongToEachStyle() = runComposeSwingTest {
        val firstNodes = mutableListOf<StyleDemand.Node>()
        val secondNodes = mutableListOf<StyleDemand.Node>()
        val property = stylePropertyOf<StyleDemand> { it }
        var firstNeeded by mutableStateOf(false)
        var firstValue by mutableStateOf("first")
        setContent {
            SwingNode(
                factory = ::JButton,
                modifier =
                    SwingModifier
                        .styleable { property.provide(StyleDemand(firstNeeded, firstValue, firstNodes)) }
                        .styleable { property.provide(StyleDemand(true, "second", secondNodes)) },
            )
        }
        assertTrue(firstNodes.isEmpty())
        val second = secondNodes.single()

        firstNeeded = true
        awaitIdle()
        val first = firstNodes.single()
        firstNeeded = false
        awaitIdle()
        assertFalse(first.isAttached)
        firstValue = "changed while it needs no node"
        awaitIdle()
        assertEquals(listOf("first"), first.updates)

        firstNeeded = true
        awaitIdle()
        val returned = firstNodes.last()
        assertEquals(2, firstNodes.size)
        assertEquals(listOf("changed while it needs no node"), returned.updates)
        firstNeeded = false
        awaitIdle()
        assertFalse(returned.isAttached)
        assertFalse(first.isAttached)
        assertTrue(second.isAttached)
        assertSame(second, secondNodes.single())
        assertEquals(listOf("second"), second.updates)
    }

    @Test
    fun anEmptyStyleReleasesTheCaptureOfAnElementNeedingNoNode() = runComposeSwingTest {
        val property = stylePropertyOf<StyleDemand> { it }
        var present by mutableStateOf(true)
        lateinit var capture: WeakReference<MutableList<StyleDemand.Node>>
        setContent {
            SwingNode(
                factory = ::JButton,
                modifier =
                    SwingModifier.styleable {
                        if (present) {
                            val nodes = mutableListOf<StyleDemand.Node>()
                            capture = WeakReference(nodes)
                            property.provide(StyleDemand(false, "without a node", nodes))
                        }
                    },
            )
        }
        awaitIdle()
        assertTrue(checkNotNull(capture.get()).isEmpty())

        present = false
        awaitIdle()

        assertTrue(isCollected(capture), "the empty style releases the capture of the element needing no node")
    }

    @Test
    fun aPositionNeedingNoNodeDoesNotTakeTheNodeFromAnEqualDeclarationAfterIt() = runComposeSwingTest {
        val events = DemandEvents()
        var firstNeeded by mutableStateOf(false)
        var lastPresent by mutableStateOf(true)
        var middle by mutableStateOf("equal")
        setContent {
            val first = DemandListener(firstNeeded, "first", events)
            val second = DemandListener(true, middle, events)
            val third = if (lastPresent) DemandListener(true, "equal", events) else SwingModifier
            SwingNode(factory = ::JButton, modifier = first then second then third)
        }
        val (second, third) = events.nodes
        firstNeeded = true
        awaitIdle()
        val first = events.nodes.last()
        firstNeeded = false
        middle = "updated"
        awaitIdle()
        assertFalse(first.isAttached)
        assertEquals(listOf("first"), first.updates)
        assertEquals(listOf("equal", "updated"), second.updates)
        assertEquals(listOf("equal"), third.updates)

        middle = "equal"
        awaitIdle()
        lastPresent = false
        awaitIdle()
        assertTrue(second.isAttached)
        assertFalse(third.isAttached)
        assertEquals(listOf("equal", "updated", "equal"), second.updates)
        assertEquals(listOf("equal"), third.updates)
    }

    @Test
    fun aDeclarationNeedingNoNodeStillChecksItsTargetAndTheReplacedListenerDetaches() = runComposeSwingTest {
        val events = DemandEvents()
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = ::JButton,
                modifier = if (replace) PanelWithoutANode else DemandListener(true, "live", events),
            )
        }
        val listener = events.nodes.single()
        replace = true
        val failure = assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals(
            "Modifier element PanelWithoutANode requires a javax.swing.JPanel target, " +
                "but the component is a javax.swing.JButton",
            failure.message,
        )
        assertFalse(listener.isAttached)
        assertEquals(listOf("live"), listener.updates)
    }

    @Test
    fun aDeclarationWithoutANodeOnTheWrongComponentFailsWithTheTargetTypeMessage() = runComposeSwingTest {
        val failure =
            assertFailsWith<IllegalStateException> {
                setContent { SwingNode(factory = ::JButton, modifier = PanelWithoutANode) }
                awaitIdle()
            }

        assertEquals(
            "Modifier element PanelWithoutANode requires a javax.swing.JPanel target, " +
                "but the component is a javax.swing.JButton",
            failure.message,
        )
    }

    @Test
    fun aMoveAsksForDemandAgainAndKeepsTheNodeWhileItIsStillNeeded() = runComposeSwingTest {
        var first by mutableStateOf(true)
        val checks = mutableListOf<Int>()
        val events = DemandEvents()
        val element = DemandListener(true, "moved", events, probe = { checks += 1 })
        val moved = movableContentOf { SwingNode(factory = ::JButton, modifier = element) }
        setContent {
            SwingNode(factory = ::JPanel) { if (first) moved() }
            SwingNode(factory = ::JPanel) { if (!first) moved() }
        }
        val node = events.nodes.single()
        assertEquals(1, checks.size)
        first = false
        awaitIdle()
        assertEquals(2, checks.size)
        assertSame(node, events.nodes.single())
        assertEquals(listOf("moved"), node.updates)
    }

    @Test
    fun aMoveToAnAncestorThatProvidesTheAskedKeyAttachesTheDeclarationWithoutANode() = runComposeSwingTest {
        var inside by mutableStateOf(false)
        val attached = mutableListOf<AncestorDemand.Node>()
        val moved = movableContentOf { SwingNode(factory = ::JButton, modifier = AncestorDemand("ctx", attached)) }
        setContent {
            SwingNode(factory = ::JPanel) { if (!inside) moved() }
            SwingNode(factory = ::JPanel, modifier = KeyProvider("ctx")) { if (inside) moved() }
        }
        assertTrue(attached.isEmpty())

        inside = true
        awaitIdle()

        assertTrue(attached.single().isAttached)
    }

    @Test
    fun aMoveKeepsADemandlessNodeDetachedBeforeALaterDeclarationWithoutANode() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        val events = DemandEvents()
        var first by mutableStateOf(true)
        var needed by mutableStateOf(true)
        val kept = DemandListener(true, "kept", events)
        val moved =
            movableContentOf {
                SwingNode(
                    factory = ::JButton,
                    modifier =
                        kept then DemandListener(needed, "leaving", events) then
                            DemandListener(false, "without a node", events),
                )
            }
        setContent {
            val context = rememberCompositionContext()
            SwingNode(factory = ::JPanel) { if (first) moved() }
            NestedContentHost(parent = context) { if (!first) moved() }
        }
        val button = onNodeOfType<JButton>()
        val leaving = events.nodes.last()
        needed = false
        awaitIdle()
        assertFalse(leaving.isAttached)

        first = false
        awaitIdle()

        assertFalse(leaving.isAttached)
        button.assertProperty(1) { actionListeners.size }
        button.assertProperty(kept) { composedNode()?.modifier }
    }
}

private class DemandEvents(
    val onDetach: (DemandListener.Node) -> Unit = {},
) {
    val nodes = mutableListOf<DemandListener.Node>()
}

private data class AlwaysNeededListener(
    val value: String,
    val events: DemandEvents,
) : SwingModifier.NodeElement<JButton, DemandListener.Node>() {
    override val targetType: Class<JButton> get() = JButton::class.java

    override val declaredValues get() = mapOf("value" to value)

    override fun create(): DemandListener.Node =
        DemandListener.Node(delegated = false, detached = events.onDetach).also { events.nodes += it }

    override fun update(node: DemandListener.Node) {
        node.updates += value
    }
}

private data class DemandListener(
    val needed: Boolean,
    val value: String,
    val events: DemandEvents,
    val probe: (() -> Unit)? = null,
    val delegated: Boolean = false,
) : SwingModifier.NodeElement<JButton, DemandListener.Node>() {
    override val targetType: Class<JButton> get() = JButton::class.java

    override val declaredValues get() = mapOf("needed" to needed, "value" to value)

    override fun NodeAttachScope.needsNode(): Boolean {
        probe?.invoke()
        return needed
    }

    override fun create(): Node = Node(delegated, events.onDetach).also { events.nodes += it }

    override fun update(node: Node) {
        node.updates += value
    }

    class Node(
        private val delegated: Boolean,
        private val detached: (Node) -> Unit,
    ) : DelegatingNode<JButton>(),
        TraversableNode {
        val updates = mutableListOf<String>()
        private val listener = ActionListener { component.text = updates.last() }

        override val traverseKey: String get() = "demand-listener"

        init {
            if (delegated) {
                delegate(
                    object : SwingModifier.ComponentNode<JButton>() {
                        override fun onAttach() = component.addActionListener(listener)

                        override fun onDetach() = component.removeActionListener(listener)
                    },
                )
            }
        }

        override fun onAttach() {
            if (!delegated) component.addActionListener(listener)
        }

        override fun onDetach() {
            if (!delegated) component.removeActionListener(listener)
            detached(this)
        }
    }
}

private data class StyleDemand(
    val needed: Boolean,
    val value: String,
    val nodes: MutableList<Node>,
) : SwingModifier.NodeElement<JButton, StyleDemand.Node>() {
    override val declaredValues get() = mapOf("needed" to needed, "value" to value)

    override val targetType: Class<JButton> get() = JButton::class.java

    override fun NodeAttachScope.needsNode(): Boolean = needed

    override fun create(): Node = Node().also { nodes += it }

    override fun update(node: Node) {
        node.updates += value
    }

    class Node : SwingModifier.ComponentNode<JButton>() {
        val updates = mutableListOf<String>()
    }
}

private data object PanelWithoutANode : SwingModifier.NodeElement<JPanel, SwingModifier.ComponentNode<JPanel>>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java

    override fun NodeAttachScope.needsNode(): Boolean = false

    override fun create(): SwingModifier.ComponentNode<JPanel> = error("A declaration without a node creates none")

    override fun update(node: SwingModifier.ComponentNode<JPanel>) = Unit
}

private data class KeyProvider(
    val ancestorKey: String,
) : SwingModifier.NodeElement<JPanel, KeyProvider.Node>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java

    override val declaredValues get() = mapOf("ancestorKey" to ancestorKey)

    override fun NodeAttachScope.needsNode(): Boolean = true

    override fun create(): Node = Node(ancestorKey)

    override fun update(node: Node) = Unit

    class Node(
        override val traverseKey: String,
    ) : SwingModifier.ComponentNode<JPanel>(),
        TraversableNode
}

private data class AncestorDemand(
    val ancestorKey: String,
    val nodes: MutableList<Node>,
) : SwingModifier.NodeElement<JButton, AncestorDemand.Node>() {
    override val targetType: Class<JButton> get() = JButton::class.java

    override val declaredValues get() = mapOf("ancestorKey" to ancestorKey)

    override fun NodeAttachScope.needsNode(): Boolean = findNearestAncestor(ancestorKey) != null

    override fun create(): Node = Node().also { nodes += it }

    override fun update(node: Node) = Unit

    class Node : SwingModifier.ComponentNode<JButton>()
}
