// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.tooling.composedNode
import org.jetbrains.compose.swing.tooling.isDebugInspectorInfoEnabled
import org.jetbrains.compose.swing.util.fastForEach
import java.awt.Container
import java.beans.PropertyChangeListener
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DemandSweepTest {
    @Test
    fun anUnstyledTreeAllocatesDemandOrderOnlyWhenDemandAppears() = runComposeSwingTest {
        val inspecting = isDebugInspectorInfoEnabled
        isDebugInspectorInfoEnabled = true
        try {
            var useDemand by mutableStateOf(false)
            val demand = NeedsProvider()
            setContent {
                SwingNode(factory = ::JPanel) {
                    SwingNode(factory = ::JLabel, modifier = if (useDemand) demand else SwingModifier)
                }
            }
            val label = onNodeOfType<JLabel>()
            label.assertProperty(false, "plain content allocates no demand order") {
                val node = checkNotNull(composedNode())
                checkNotNull(node.owner).demandOrder != null
            }

            useDemand = true
            awaitIdle()

            label.assertProperty(true, "demand allocates an order without a provider") {
                val node = checkNotNull(composedNode())
                checkNotNull(node.owner).demandOrder != null
            }
        } finally {
            isDebugInspectorInfoEnabled = inspecting
        }
    }

    @Test
    fun aSweepChecksDemandInCompositionOrderAfterInsertRemoveAndMove() = runComposeSwingTest {
        var names by mutableStateOf(listOf("first", "last"))
        var middleHasDemand by mutableStateOf(true)
        val asked = mutableListOf<String>()
        val demand = DemandTrace { asked += it }
        setContent {
            SwingNode(factory = { JPanel().apply { name = "provider" } }, modifier = DemandProvider) {
                names.fastForEach { name ->
                    key(name) {
                        SwingNode(
                            factory = { JLabel(name).apply { this.name = name } },
                            modifier = if (name == "middle" && !middleHasDemand) SwingModifier else demand,
                        )
                    }
                }
            }
        }
        val provider = onNodeWithName("provider")

        suspend fun assertSweep(vararg expected: String) {
            asked.clear()
            val panel = provider.fetch<JPanel>()
            panel.isEnabled = !panel.isEnabled
            awaitIdle()
            assertEquals(expected.toList(), asked)
        }

        assertSweep("first", "last")

        names = listOf("first", "middle", "last")
        awaitIdle()
        assertSweep("first", "middle", "last")

        middleHasDemand = false
        awaitIdle()
        assertSweep("first", "last")

        middleHasDemand = true
        awaitIdle()
        assertSweep("first", "middle", "last")

        names = listOf("first", "middle")
        awaitIdle()
        assertSweep("first", "middle")

        names = listOf("middle", "first")
        awaitIdle()
        assertSweep("middle", "first")
    }

    @Test
    fun aSweepStillChecksFollowingDemandAfterAnEarlierDeclarationWithdraws() = runComposeSwingTest {
        val asked = mutableListOf<String>()
        lateinit var first: DemandOnDelegate.Node
        var withdrawOnMiddle = false
        val demand =
            DemandTrace { name ->
                asked += name
                if (name == "middle" && withdrawOnMiddle) {
                    withdrawOnMiddle = false
                    first.withdraw()
                }
            }
        val firstModifier = DemandOnDelegate(demand) { first = it }
        setContent {
            SwingNode(factory = { JPanel().apply { name = "provider" } }, modifier = DemandProvider) {
                SwingNode(factory = { JLabel().apply { name = "first" } }, modifier = firstModifier)
                SwingNode(factory = { JLabel().apply { name = "middle" } }, modifier = demand)
                SwingNode(factory = { JLabel().apply { name = "last" } }, modifier = demand)
            }
        }
        val panel = onNodeWithName("provider").fetch<JPanel>()

        asked.clear()
        withdrawOnMiddle = true
        panel.isEnabled = false
        awaitIdle()
        assertEquals(listOf("first", "middle", "last"), asked)

        asked.clear()
        panel.isEnabled = true
        awaitIdle()
        assertEquals(listOf("middle", "last"), asked)
    }

    @Test
    fun aThrowingDemandDoesNotSkipTheNextSibling() = runComposeSwingTest {
        var provide by mutableStateOf(false)
        var followingText by mutableStateOf("following")
        val failure = IllegalArgumentException("Invalid demand")
        var refuse by mutableStateOf(true)
        var recovered: NeedsProvider.Node? = null
        val throwing = NeedsProvider({ if (refuse) throw failure else true }) { recovered = it }
        var sibling: NeedsProvider.Node? = null
        val following = NeedsProvider { sibling = it }
        setContent {
            SwingNode(factory = ::JPanel, modifier = if (provide) DemandProvider else SwingModifier) {
                Label("throwing", modifier = throwing)
                Label(followingText, modifier = following)
            }
        }
        assertNull(sibling)

        val attachedAtReport = mutableListOf<Boolean>()
        val thread = Thread.currentThread()
        val previousHandler = thread.uncaughtExceptionHandler
        thread.setUncaughtExceptionHandler { source, raised ->
            if (raised === failure) attachedAtReport += sibling?.isAttached == true
            previousHandler.uncaughtException(source, raised)
        }
        try {
            provide = true
            assertSame(failure, assertFailsWith<IllegalArgumentException> { awaitIdle() })
        } finally {
            thread.uncaughtExceptionHandler = previousHandler
        }
        assertEquals(listOf(true), attachedAtReport)

        followingText = "recomposed"
        awaitIdle()
        assertEquals("recomposed", sibling?.component?.text)

        refuse = false
        awaitIdle()
        assertNull(recovered)

        assertNotNull(sibling).component.parent.isEnabled = false
        awaitIdle()
        assertTrue(assertNotNull(recovered).isAttached)
    }

    @Test
    fun aStandaloneListenerInvalidationRechecksDemand() = runComposeSwingTest {
        var updated: NeedsProvider.Node? = null
        val demand = NeedsProvider { updated = it }
        setContent {
            SwingNode(factory = ::JPanel, modifier = DemandProvider) {
                Label("child", modifier = demand)
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        val node = assertNotNull(updated)
        assertTrue(node.isAttached)

        label.parent.isEnabled = false
        awaitIdle()

        assertFalse(node.isAttached)
    }

    @Test
    fun invalidationRechecksDemandThatReadsACapturedProviderValue() = runComposeSwingTest {
        var provider: Container? = null
        var updated: SwingModifier.ComponentNode<JLabel>? = null
        val demand = CapturedDemand(needed = { provider?.isEnabled != false }, onUpdate = { updated = it })
        setContent {
            SwingNode(factory = ::JPanel, modifier = DemandProvider) {
                SwingNode(factory = ::JLabel, modifier = demand)
            }
        }
        val node = assertNotNull(updated)
        assertTrue(node.isAttached)

        val panel = onNodeOfType<JLabel>().fetch().parent
        provider = panel
        panel.isEnabled = false
        awaitIdle()

        assertFalse(node.isAttached)
    }

    @Test
    fun aRewriteAttachingAProviderImmediatelyRechecksDescendantDemand() = runComposeSwingTest {
        var updated: NeedsProvider.Node? = null
        val demand = NeedsProvider { updated = it }
        setContent {
            SwingNode(factory = ::JPanel, modifier = ProviderOnRewrite) {
                Label("child", modifier = demand)
            }
        }
        val panel = onNodeOfType<JLabel>().fetch().parent
        awaitIdle()
        assertNull(updated)

        panel.name = "active"

        assertTrue(assertNotNull(updated).isAttached)
    }

    @Test
    fun anAncestorSweepDoesNotRestartARetiringNode() = runComposeSwingTest {
        var needed by mutableStateOf(true)
        val log = ExitLog()
        setContent {
            SwingNode(factory = ::JPanel, modifier = DemandProvider) {
                SwingNode(factory = ::JLabel, modifier = ExitDemand(needed, log))
            }
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>().fetch()
        val node = log.created.single()
        log.calls.clear()

        needed = false
        awaitIdle()

        assertEquals(listOf("update"), log.calls)
        assertTrue(node.isAttached)

        label.parent.isEnabled = false
        awaitIdle()

        assertEquals(listOf("update"), log.calls, "An ancestor sweep must not restart the exit.")
        assertTrue(node.isAttached)

        node.finish()
        awaitIdle()

        assertEquals(listOf("update", "detach"), log.calls)
    }

    @Test
    fun movingIntoAnotherCompositionRechecksDemandUnderTheNewAncestor() = runComposeSwingTest {
        var inProvider by mutableStateOf(false)
        var updated: NeedsProvider.Node? = null
        val demand = NeedsProvider { updated = it }
        val moved = movableContentOf { Label("moving", modifier = demand) }
        setContent {
            val context = rememberCompositionContext()
            NestedContentHost(parent = context) {
                if (!inProvider) moved()
            }
            SwingNode(factory = ::JPanel, modifier = DemandProvider) {
                if (inProvider) moved()
            }
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>().fetch()
        assertNull(updated)

        inProvider = true
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(true) { this === label }
        assertTrue(assertNotNull(updated).isAttached)
    }
}

private data object ProviderOnRewrite : SwingModifier.NodeElement<JPanel, ProviderOnRewrite.Node>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override val rewriteOn: List<String> get() = listOf("name")

    override fun create(): Node = Node()

    override fun update(node: Node) = node.updateProvider()

    class Node : DelegatingNode<JPanel>() {
        fun updateProvider() {
            declareElements(if (component.name == "active") listOf(DemandProvider) else emptyList())
        }
    }
}

private data object DemandProvider : SwingModifier.NodeElement<JPanel, DemandProvider.Node>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node()

    override fun update(node: Node) = Unit

    class Node :
        SwingModifier.ComponentNode<JPanel>(),
        TraversableNode {
        override val traverseKey: DemandProvider get() = DemandProvider

        var provides: Boolean = false
            private set

        private val enabledListener =
            PropertyChangeListener {
                provides = component.isEnabled
                invalidateBelow()
            }

        override fun onAttach() {
            provides = component.isEnabled
            component.addPropertyChangeListener("enabled", enabledListener)
            invalidateBelow()
        }

        override fun onDetach() {
            component.removePropertyChangeListener("enabled", enabledListener)
        }
    }
}

private data class NeedsProvider(
    private val demand: (DemandProvider.Node) -> Boolean = { it.provides },
    private val onUpdate: (Node) -> Unit = {},
) : SwingModifier.NodeElement<JLabel, NeedsProvider.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("demand" to demand)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean {
        val provider = scope.findNearestAncestor(DemandProvider) as? DemandProvider.Node ?: return false
        return demand(provider)
    }

    override fun create(): Node = Node()

    override fun update(node: Node) = onUpdate(node)

    class Node : SwingModifier.ComponentNode<JLabel>()
}

private data class DemandTrace(
    private val onAsk: (String) -> Unit,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("onAsk" to onAsk)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun needsNode(scope: NodeDemandScope): Boolean {
        onAsk(scope.component.name)
        return false
    }

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}

/** Reads the provider's value directly, leaving the demand scope unread. */
private data class CapturedDemand(
    val needed: () -> Boolean,
    val onUpdate: (SwingModifier.ComponentNode<JLabel>) -> Unit,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("needed" to needed)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean = super.needsNode(scope) && needed()

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = onUpdate(node)
}

private data class DemandOnDelegate(
    private val demand: DemandTrace,
    private val onCreate: (Node) -> Unit,
) : SwingModifier.NodeElement<JLabel, DemandOnDelegate.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("demand" to demand, "onCreate" to onCreate)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): Node = Node(demand).also(onCreate)

    override fun update(node: Node) = Unit

    class Node(
        private val demand: DemandTrace,
    ) : DelegatingNode<JLabel>() {
        override fun onAttach() = declareElements(listOf(demand))

        fun withdraw() = declareElements(emptyList())
    }
}

private class ExitLog {
    val calls = mutableListOf<String>()
    val created = mutableListOf<ExitNode>()
}

private data class ExitDemand(
    val needed: Boolean,
    val log: ExitLog,
) : SwingModifier.NodeElement<JLabel, ExitNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("needed" to needed, "log" to log)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean = scope.component is JLabel && needed

    override fun create(): ExitNode = ExitNode(log).also { log.created += it }

    override fun update(node: ExitNode) {
        log.calls += "update"
    }
}

private class ExitNode(
    private val log: ExitLog,
) : SwingModifier.ComponentNode<JLabel>() {
    private var finished = false

    override val isIdle: Boolean get() = finished

    fun finish() {
        finished = true
        idle()
    }

    override fun onDetach() {
        log.calls += "detach"
    }
}
