// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import org.jetbrains.compose.swing.components.menu.Menu
import org.jetbrains.compose.swing.composeMenu
import org.jetbrains.compose.swing.menuItemTexts
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.awt.Component
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** What a subtree leaves attached, and what it releases, once the compositions it moved between are disposed. */
class MovedSubtreeDisposalTest {
    @TestFactory
    fun aFailedMoveDetachesEveryNodeOnDisposal(): List<DynamicTest> = listOf(
        "listener onDetached" to false,
        "listener onDetached" to true,
        "listener onAttached" to false,
        "modifier cancellation" to false,
    ).map { (failureAt, underNode) ->
        DynamicTest.dynamicTest("failure at $failureAt, under node = $underNode") {
            val top = Lifecycle()
            val child = Lifecycle()
            runComposeSwingTest {
                if (failureAt == "modifier cancellation") top.cancellationFailure = "top"
                val move =
                    movingIntoANestedComposition(
                        under = { moved ->
                            if (underNode) {
                                SwingNode(factory = { JPanel() }) { moved() }
                            } else {
                                moved()
                            }
                        },
                    ) { ListeningNode(top) { ListeningNode(child) } }

                when (failureAt) {
                    "listener onDetached" -> top.detachFailure = "top"
                    "listener onAttached" -> top.attachFailure = "top"
                }
                move.run()
                assertFailsWith(
                    if (failureAt == "modifier cancellation") {
                        RuntimeException::class
                    } else {
                        IllegalStateException::class
                    },
                    "the failure at $failureAt is reported",
                ) { awaitIdle() }
                top.detachFailure = null
                top.attachFailure = null
                move.nested.dispose()

                assertDetachedOncePerAttach(top, child)
                if (failureAt != "modifier cancellation") assertReleasedOnce(top, child)
            }
        }
    }

    @ParameterizedTest
    @EnumSource(FailurePoint::class)
    fun aFailedAttachmentPreservesItsFailureAndCancelsEveryMarkedPeer(point: FailurePoint) = runComposeSwingTest {
        val failure = IllegalStateException("first modifier callback failed")
        val cancellations =
            listOf(
                IllegalArgumentException("first cancellation failed"),
                IllegalArgumentException("second cancellation failed"),
            )
        val peers = listOf(Peer(), Peer())
        val jobs = mutableListOf<Job>()
        val visiblePeers = mutableListOf<Peer>()
        var armed = false
        val fail: Peer.() -> Unit = {
            if (armed) {
                visitDeclaredNodes { node ->
                    val index = peers.indexOf(node as? Peer)
                    if (index >= 0) {
                        visiblePeers += peers[index]
                        jobs += peers[index].failWhenCancelled(cancellations[index])
                    }
                }
                throw failure
            }
        }
        val first = Peer(onAttachment = { if (point.onAttach) fail() })
        val modifier =
            SwingModifier
                .then(PeerElement(first) { if (!point.onAttach) first.fail() })
                .then(PeerElement(peers[0]))
                .then(PeerElement(peers[1]))

        val move =
            if (point.move) {
                movingIntoANestedComposition { SwingNode(factory = { JPanel() }, modifier = modifier) }
            } else {
                null
            }
        var showing by mutableStateOf(false)
        if (move == null) {
            setContent { SwingNode(factory = { JPanel() }, modifier = if (showing) modifier else SwingModifier) }
        }

        armed = true
        if (move == null) showing = true else move.run()
        try {
            val thrown = assertFailsWith<RuntimeException> { awaitIdle() }
            val primary = generateSequence<Throwable>(thrown) { it.cause }.last()
            val reported = if (point.move && primary !== failure) primary.reportedMoveFailure(failure) else primary
            assertSame(failure, reported)
            assertEquals(cancellations, failure.suppressed.map { it.cause })
            assertEquals(peers, visiblePeers, "both peers are visible from the first callback")
            assertEquals(listOf(true, true), jobs.map { it.isCancelled })
            assertEquals(listOf(false, false), peers.map { it.isAttached })
            assertEquals(point.peerAttachments, peers.map { it.attachments })
        } finally {
            move?.nested?.dispose()
        }
    }

    enum class FailurePoint(
        val move: Boolean,
        val onAttach: Boolean,
        val peerAttachments: List<Int>,
    ) {
        DirectAttach(false, true, listOf(0, 0)),
        ReattachAttach(true, true, listOf(1, 1)),
        ReattachUpdate(true, false, listOf(1, 1)),
    }

    @Test
    fun aNodeWhoseListenerModifierAndReleaseCallbackAllThrowRunsEveryStepOnce() = runComposeSwingTest {
        val lifecycle = Lifecycle()
        var mounted by mutableStateOf(true)
        setContent {
            MountingHost(mounted, rememberCompositionContext()) { ListeningNode(lifecycle) }
        }
        awaitIdle()

        lifecycle.detachFailure = "listener"
        lifecycle.modifierDetachFailure = "modifier"
        lifecycle.releaseFailure = "release"
        mounted = false
        val thrown = assertFailsWith<IllegalStateException>("the first failure is reported") { awaitIdle() }
        lifecycle.detachFailure = null
        lifecycle.modifierDetachFailure = null
        lifecycle.releaseFailure = null

        assertEquals("listener", thrown.message, "the first failure is the one the gate throws")
        assertEquals(
            listOf("modifier", "release"),
            thrown.suppressed.map { it.message },
            "each later failure is suppressed on it, in the order the steps run",
        )
        assertEquals(listOf("attached", "detached"), lifecycle.listenerEvents, "the listener is told once")
        assertEquals(listOf("onAttach", "onDetach"), lifecycle.modifierEvents, "the modifier node detaches once")
        assertReleasedOnce(lifecycle)
    }

    @Test
    fun anItemMovedToAnotherMenuStandsOnlyUnderTheMenuItJoined() = runComposeSwingTest {
        var inSecond by mutableStateOf(false)
        val popup =
            composeMenu {
                val item = remember { movableContentOf { MenuNode(factory = { JMenuItem("Moved") }) } }
                Menu("First") { if (!inSecond) item() }
                Menu("Second") { if (inSecond) item() }
            }
        assertEquals(listOf("First", "Second"), popup.menuItemTexts(), "both menus are composed before the move")

        inSecond = true
        awaitIdle()

        onNodeWithText("Second")
            .assertIsOfType<JMenu>()
            .assertProperty(listOf<String?>("Moved"), "the item is in the second menu") { menuItemTexts() }
        onNodeWithText("First")
            .assertIsOfType<JMenu>()
            .assertProperty(emptyList<String?>(), "the item left the first menu") { menuItemTexts() }
    }

    /** The harness can report its interrupted insertion check before the callback failure. */
    private fun Throwable.reportedMoveFailure(expected: Throwable): Throwable? {
        val reports = suppressed.asSequence().flatMap { generateSequence(it) { cause -> cause.cause } }
        return reports.firstOrNull { it === expected }
    }

    private fun assertDetachedOncePerAttach(vararg lifecycles: Lifecycle) {
        lifecycles.forEach { lifecycle ->
            val node = checkNotNull(lifecycle.node) { "the component was attached" }
            assertFailsWith<IllegalStateException>("a detached node cannot observe in a composition") {
                node.observeReads({}) {}
            }
            assertEquals(
                lifecycle.listenerEvents.count { it == "attached" },
                lifecycle.listenerEvents.count { it == "detached" },
                "the listener is told one detach for each attach: ${lifecycle.listenerEvents}",
            )
            assertEquals(
                lifecycle.modifierEvents.count { it == "onAttach" },
                lifecycle.modifierEvents.count { it == "onDetach" },
                "the modifier node detaches once for each attach: ${lifecycle.modifierEvents}",
            )
        }
    }

    private fun assertReleasedOnce(vararg lifecycles: Lifecycle) {
        lifecycles.forEach { lifecycle ->
            assertEquals(1, lifecycle.releases, "the node's own release callback runs once")
        }
    }

    /** Content composed in the test's own composition, which [run] moves into [nested]. */
    private class Move(
        val run: () -> Unit,
        val nested: DisposableHandle,
    )

    /** Composes [content] in the test's own composition, to move into a nested one, composed [under] a node there. */
    private suspend fun ComposeSwingTest.movingIntoANestedComposition(
        under: @Composable (moved: @Composable () -> Unit) -> Unit = { it() },
        content: @Composable () -> Unit,
    ): Move {
        var inNested by mutableStateOf(false)
        setContent {
            val movable = remember { movableContentOf(content) }
            MountingHost(true, rememberCompositionContext()) { if (inNested) under(movable) }
            if (!inNested) movable()
        }
        awaitIdle()
        // Fetched while the composition is healthy: its recomposer may be dead by the time
        // the test disposes the nested one.
        val nested = onNodeOfType<MountingPanel>().fetch()
        return Move({ inNested = true }, nested)
    }

    /**
     * A panel that owns a nested composition of [content] under [parent] while [mounted], and disposes it
     * on release.
     */
    @Composable
    private fun MountingHost(
        mounted: Boolean,
        parent: CompositionContext,
        content: @Composable () -> Unit,
    ) {
        val current = rememberUpdatedState(content)
        SwingNode(
            factory = { MountingPanel() },
            update = { set(mounted) { if (it) mount(parent, current) else dispose() } },
            onRelease = { dispose() },
        )
    }

    private class MountingPanel :
        JPanel(),
        DisposableHandle {
        private var content: DisposableHandle? = null

        fun mount(
            parent: CompositionContext,
            composable: State<@Composable () -> Unit>,
        ) {
            dispose()
            content = setContent(parent = parent) { composable.value() }
        }

        override fun dispose() {
            content?.dispose()
            content = null
        }
    }

    @Composable
    private fun ListeningNode(
        lifecycle: Lifecycle,
        content: @Composable () -> Unit = {},
    ) {
        val currentLifecycle = rememberUpdatedState(lifecycle)
        SwingNode(
            factory = { ListeningPanel { currentLifecycle.value } },
            modifier = SwingModifier then LifecycleElement(lifecycle),
            onRelease = {
                lifecycle.releases++
                lifecycle.releaseFailure?.let { error(it) }
            },
            content = content,
        )
    }

    /** What one component's listener and modifier node were told, and the failures they are to throw. */
    private class Lifecycle {
        val listenerEvents = ArrayList<String>()
        val modifierEvents = ArrayList<String>()
        var node: SwingComponentNode<*>? = null
        var releases = 0
        var detachFailure: String? = null
        var attachFailure: String? = null
        var modifierDetachFailure: String? = null
        var cancellationFailure: String? = null
        var releaseFailure: String? = null

        fun attached(node: SwingComponentNode<*>) {
            listenerEvents += "attached"
            if (this.node == null) this.node = node
            attachFailure?.let { error(it) }
        }

        fun detached() {
            listenerEvents += "detached"
            detachFailure?.let { error(it) }
        }
    }

    private class ListeningPanel(
        private val lifecycle: () -> Lifecycle,
    ) : JPanel(),
        SwingComponentNodeListener {
        override fun onAttached(node: SwingComponentNode<*>) = lifecycle().attached(node)

        override fun onDetached(node: SwingComponentNode<*>) = lifecycle().detached()
    }

    private class LifecycleElement(
        private val lifecycle: Lifecycle,
    ) : SwingModifier.NodeElement<Component, LifecycleNode>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("lifecycle" to lifecycle)

        override val targetType: Class<Component> get() = Component::class.java

        override fun create(): LifecycleNode = LifecycleNode(lifecycle)

        override fun update(node: LifecycleNode) = Unit

        override fun equals(other: Any?): Boolean = other is LifecycleElement && lifecycle === other.lifecycle

        override fun hashCode(): Int = System.identityHashCode(lifecycle)
    }

    private class LifecycleNode(
        private val lifecycle: Lifecycle,
    ) : SwingModifier.ComponentNode<Component>() {
        override fun onAttach() {
            lifecycle.modifierEvents += "onAttach"
            lifecycle.cancellationFailure?.let { failure ->
                coroutineScope.coroutineContext.job.invokeOnCompletion { error(failure) }
            }
        }

        override fun onDetach() {
            lifecycle.modifierEvents += "onDetach"
            lifecycle.modifierDetachFailure?.let { error(it) }
        }
    }

    private class Peer(
        private val onAttachment: Peer.() -> Unit = {},
    ) : SwingModifier.ComponentNode<Component>() {
        var attachments = 0
            private set

        override fun onAttach() {
            attachments++
            onAttachment()
        }

        /** Makes the next cancellation of this node's scope throw [failure]. */
        fun failWhenCancelled(failure: Throwable): Job = coroutineScope.coroutineContext.job.also { job ->
            job.invokeOnCompletion { throw failure }
        }
    }

    private class PeerElement(
        private val peer: Peer,
        private val onUpdate: () -> Unit = {},
    ) : SwingModifier.NodeElement<Component, Peer>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("peer" to peer)

        override val targetType: Class<Component> get() = Component::class.java

        override fun create(): Peer = peer

        override fun update(node: Peer) = onUpdate()

        override fun equals(other: Any?): Boolean = this === other

        override fun hashCode(): Int = System.identityHashCode(this)
    }
}
