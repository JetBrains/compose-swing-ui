// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.ReusableComposeNode
import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.menu.MenuItem
import org.jetbrains.compose.swing.composeMenu
import org.jetbrains.compose.swing.modifier.Layout
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.applyModifier
import org.jetbrains.compose.swing.modifier.key
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.awt.Component
import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A [SwingModifier.ComponentNode] is attached to the composition its component stands in: its
 * `coroutineScope` runs on that composition's clock, and [observeReads] reports changes for as long as the
 * node stays attached.
 */
class ModifierNodeTest {
    @Test
    fun aComponentNodeCoroutineScopeIsDrivenByTheHarnessClockAndCancelledOnDetach() = runComposeSwingTest {
        mainClock.autoAdvance = false
        var frames = 0
        var present by mutableStateOf(true)
        setContent {
            Panel(
                modifier = if (present) SwingModifier then FrameCountingElement { frames++ } else SwingModifier,
            ) {}
        }

        assertEquals(0, frames, "a coroutine waiting for a frame must not run before one is sent")
        mainClock.advanceTimeByFrame()
        assertEquals(1, frames)
        mainClock.advanceTimeByFrame()
        assertEquals(2, frames)

        present = false
        awaitIdle()
        // A coroutine parked in withFrameNanos may be resumed with the cancellation on a later frame.
        mainClock.advanceTimeByFrame()
        val framesAtDetach = frames
        mainClock.advanceTimeByFrame()

        assertEquals(framesAtDetach, frames, "detaching the node must cancel what its coroutine scope was running")
    }

    @Test
    fun aDetachedNodeHearsNoChangeToWhatItObserved() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        var changes = 0
        var present by mutableStateOf(true)
        val observing = SwingModifier then ObservingElement(watched::intValue) { changes++ }
        setContent {
            Panel(modifier = if (present) observing else SwingModifier) {}
        }

        watched.intValue = 1
        awaitIdle()
        assertEquals(1, changes, "an attached node hears a change to what it read")

        present = false
        awaitIdle()
        watched.intValue = 2
        awaitIdle()
        assertEquals(1, changes, "a detached node must not hear a change to what it read")
    }

    @Test
    fun aDetachedNodesCallbackIsNotHeldByTheComposition() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        var present by mutableStateOf(true)
        var probe: ProbeNode? = null
        setContent {
            if (present) Panel(modifier = SwingModifier then ProbeElement { probe = it }) {}
        }
        val callback = observeUnderAFreshCallback(checkNotNull(probe), watched)
        probe = null

        present = false
        awaitIdle()

        assertTrue(isCollected(callback), "a detached node's callback must not stay reachable from the composition")
    }

    @Test
    fun aRemovedModifierNodesCallbackObservedOnScopeCancellationIsNotHeldByTheComposition() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        var present by mutableStateOf(true)
        var probe: ProbeNode? = null
        setContent {
            if (present) Panel(modifier = SwingModifier then ProbeElement { probe = it }) {}
        }
        val callback = observeOnScopeCancellationUnderAFreshCallback(checkNotNull(probe), watched)
        probe = null

        present = false
        awaitIdle()

        assertTrue(isCollected(callback), "a read made as the node's scope cancels must not outlive the node")
    }

    @Test
    fun aDeactivatedNodesCallbackIsNotHeldByTheComposition() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        var active by mutableStateOf(true)
        var probe: ProbeNode? = null
        setContent {
            ReusableContentHost(active) {
                Panel(modifier = SwingModifier then ProbeElement { probe = it }) {}
            }
        }
        val callback = observeUnderAFreshCallback(checkNotNull(probe), watched)
        probe = null

        active = false
        awaitIdle()

        assertTrue(isCollected(callback), "a deactivated node's callback must not stay reachable from the composition")
    }

    @Test
    fun aNodeWhoseDeferredActionRanIsNotHeldByItsCompositionOnceItDetaches() = runComposeSwingTest {
        var present by mutableStateOf(true)
        var probe: ProbeNode? = null
        setContent {
            if (present) Panel(modifier = SwingModifier then ProbeElement { probe = it }) {}
        }
        val node = requestDeferredAction(checkNotNull(probe))
        probe = null
        awaitIdle()

        present = false
        awaitIdle()

        assertTrue(isCollected(node), "a detached node must not stay reachable from the composition")
    }

    @Test
    fun aRemovedModifierRequestingDeferredActionsOnScopeCancellationIsNotHeldByTheComposition() = runComposeSwingTest {
        var present by mutableStateOf(true)
        var probe: ProbeNode? = null
        var completions = 0
        var calls = 0
        setContent {
            Panel(
                modifier = if (present) SwingModifier then ProbeElement { probe = it } else SwingModifier,
            ) {}
        }
        val node = requestDeferredActionsOnScopeCancellation(checkNotNull(probe), { completions++ }, { calls++ })
        probe = null

        present = false
        awaitIdle()

        assertEquals(1, completions, "removing the modifier must cancel its scope")
        assertEquals(0, calls, "actions requested during cancellation must not run after detachment")
        assertTrue(isCollected(node), "a removed modifier must not stay reachable from the live composition")
    }

    @Test
    fun aRemovedComponentModifierRequestingDeferredActionsOnScopeCancellationIsNotHeldByTheComposition() =
        runComposeSwingTest {
            var present by mutableStateOf(true)
            var probe: ProbeNode? = null
            var completions = 0
            var calls = 0
            setContent {
                if (present) {
                    Panel(modifier = SwingModifier then ProbeElement { probe = it }) {}
                }
            }
            val node = requestDeferredActionsOnScopeCancellation(checkNotNull(probe), { completions++ }, { calls++ })
            probe = null

            present = false
            awaitIdle()

            assertEquals(1, completions, "removing the component must cancel its modifier's scope")
            assertEquals(0, calls, "actions requested during cancellation must not run after detachment")
            assertTrue(
                isCollected(node),
                "a removed component's modifier must not stay reachable from the live composition",
            )
        }

    @Test
    fun aComponentNodeWhoseDeferredActionRanIsNotHeldByItsCompositionOnceItIsRemoved() = runComposeSwingTest {
        var present by mutableStateOf(true)
        var attached: SwingComponentNode<*>? = null
        setContent { if (present) SwingNode(factory = { NodeCapturingPanel { attached = it } }) }
        val node = requestDeferredAction(checkNotNull(attached))
        attached = null
        awaitIdle()

        present = false
        awaitIdle()

        assertTrue(isCollected(node), "a removed component node must not stay reachable from the composition")
    }

    @Test
    fun aMovedComponentNodesCallbackIsNotHeldByTheCompositionItLeft() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        val present = mutableStateOf(true)
        var node: SwingComponentNode<*>? = null
        val nested =
            composeInNestedComposition {
                if (present.value) SwingNode(factory = { NodeCapturingPanel { node = it } })
            }
        val callback = observeUnderAFreshCallback(checkNotNull(node), watched)
        node = null

        nested.moveContentOut()
        awaitIdle()
        present.value = false
        awaitIdle()

        assertTrue(isCollected(callback), "a component node that left a composition leaves no read behind in it")
        nested.dispose()
    }

    /**
     * A change applied on another thread is reported by a task posted to the event dispatch thread. A node
     * that detaches before that task runs must not hear it, even while another node keeps observing.
     */
    @Test
    fun aNodeDetachedBeforeAPostedChangeReportIsNotToldOfIt() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        var changes = 0
        var present by mutableStateOf(true)
        val observing =
            SwingModifier then
                ObservingElement(watched::intValue, onDetach = {
                    CompletableFuture.runAsync { Snapshot.withMutableSnapshot { watched.intValue = 1 } }.join()
                }) { changes++ }
        val other = mutableIntStateOf(0)
        setContent {
            Panel(modifier = if (present) observing else SwingModifier) {}
            Panel(modifier = SwingModifier then ObservingElement(other::intValue) {}) {}
        }

        present = false
        awaitIdle()

        assertEquals(1, watched.intValue, "the background write was applied")
        assertEquals(0, changes, "a change reported after the node detached must not reach it")
    }

    @Test
    fun aNodeInAMenuObservesItsReads() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        var changes = 0
        composeMenu {
            MenuItem(
                text = "Open",
                onClick = {},
                modifier = SwingModifier then ObservingElement(watched::intValue) { changes++ },
            )
        }

        watched.intValue = 1
        awaitIdle()

        assertEquals(1, changes, "a node in a menu composition hears a change to what it read")
    }

    @Test
    fun aChangeAppliedOffTheEventDispatchThreadIsReportedOnIt() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        val reportedOnEdt = mutableListOf<Boolean>()
        setContent {
            Panel(
                modifier =
                    SwingModifier then
                        ObservingElement(watched::intValue) { reportedOnEdt += SwingUtilities.isEventDispatchThread() },
            ) {}
        }

        CompletableFuture.runAsync { Snapshot.withMutableSnapshot { watched.intValue = 1 } }.join()
        awaitIdle()

        assertEquals(listOf(true), reportedOnEdt, "a change applied on another thread must be reported on the EDT")
    }

    @Test
    fun aComponentNodeIsResetThenDetachedWhenItsHolderIsReused() = runComposeSwingTest {
        val events = mutableListOf<String>()
        var item by mutableIntStateOf(0)
        val modifier = SwingModifier then RecordingElement(events)
        setContent {
            ReusableContent(item) {
                ReusableComposeNode<SwingNodeHolder<JPanel>, SwingApplier>(
                    factory = { CreatedNodeHolder(JPanel()) },
                    update = { SwingNodeUpdater(this).applyModifier(modifier) },
                )
            }
        }
        assertEquals(listOf("onAttach"), events)

        item = 1
        awaitIdle()

        assertEquals(
            listOf("onAttach", "onReset", "onDetach", "onAttach"),
            events,
            "reuse must reset a node before detaching it, and the reused holder attaches its chain again",
        )
    }

    @Test
    fun aComponentNodeIsResetThenDetachedWhenItsReusableContentHostDeactivates() = runComposeSwingTest {
        val events = mutableListOf<String>()
        var active by mutableStateOf(true)
        setContent {
            ReusableContentHost(active) {
                Panel(modifier = SwingModifier then RecordingElement(events)) {}
            }
        }
        events.clear()

        active = false
        awaitIdle()

        assertEquals(listOf("onReset", "onDetach"), events, "deactivation resets a node before detaching it")
    }

    @Test
    fun aFreshComponentAttachesItsNeededNodesInOrderAndCreatesNoNodeForAnUnneededOne() = runComposeSwingTest {
        val nodes = mutableListOf<ChainNode>()
        val sightings = mutableListOf<String>()
        val layout = RecordingMeasurementLayout()
        val parentLayout = Layout("parent")
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JPanel() },
                    modifier =
                        LifecycleElement("first", nodes, sightings) then
                            parentLayout then
                            LifecycleElement("absent", nodes, sightings, needed = false) then
                            LifecycleElement("last", nodes, sightings),
                )
            }
        }

        assertEquals(listOf("onAttach first: 2 of 2", "onAttach last: 2 of 2"), sightings)
        assertEquals(2, nodes.size)
        assertEquals(1, parentLayout.created.single().attaches)
        val child = layout.declarations.single().component
        assertEquals(1, layout.elementsOf(child).size)
    }

    @Test
    fun everyNodeOfAChainIsAttachedWhileAnyOfItsNodesAttachesOrDetaches() = runComposeSwingTest {
        val nodes = mutableListOf<ChainNode>()
        val sightings = mutableListOf<String>()
        var generation by mutableIntStateOf(0)
        var installed by mutableStateOf(true)
        var shown by mutableStateOf(true)
        setContent {
            if (shown) {
                Panel(
                    modifier =
                        if (installed) {
                            SwingModifier.key(generation) then
                                LifecycleElement("first", nodes, sightings) then
                                LifecycleElement("second", nodes, sightings) then
                                LifecycleElement("third", nodes, sightings)
                        } else {
                            SwingModifier
                        },
                ) {}
            }
        }
        assertEquals(
            listOf("onAttach first: 3 of 3", "onAttach second: 3 of 3", "onAttach third: 3 of 3"),
            sightings,
            "every node of the chain must be attached before the first onAttach runs",
        )
        sightings.clear()

        generation = 1
        awaitIdle()

        assertEquals(
            listOf(
                "onDetach third: 3 of 3",
                "onDetach second: 3 of 3",
                "onDetach first: 3 of 3",
                "onAttach first: 3 of 3",
                "onAttach second: 3 of 3",
                "onAttach third: 3 of 3",
            ),
            sightings,
            "a key change must run every onDetach before any node detaches, then attach the new chain whole",
        )

        val detachedInReverse =
            listOf("onDetach third: 3 of 3", "onDetach second: 3 of 3", "onDetach first: 3 of 3")
        sightings.clear()
        installed = false
        awaitIdle()

        assertEquals(detachedInReverse, sightings, "dropping the modifier detaches its nodes in reverse")

        installed = true
        awaitIdle()
        sightings.clear()
        shown = false
        awaitIdle()

        assertEquals(detachedInReverse, sightings, "leaving the composition detaches the nodes in reverse")
    }

    @Test
    fun nodesEnteringAnAttachedModifierAreMarkedBeforeCallbacks() = runComposeSwingTest {
        val nodes = mutableListOf<ChainNode>()
        val sightings = mutableListOf<String>()
        var grown by mutableStateOf(false)
        setContent {
            Panel(
                modifier =
                    if (grown) {
                        SwingModifier then
                            LifecycleElement("first", nodes, sightings) then
                            LifecycleElement("second", nodes, sightings)
                    } else {
                        SwingModifier
                    },
            ) {}
        }

        grown = true
        awaitIdle()

        assertEquals(
            listOf("onAttach first: 2 of 2", "onAttach second: 2 of 2"),
            sightings,
            "both nodes are marked attached before the first callback",
        )
    }

    @Test
    fun twoReadSetsOfOneNodeUnderTwoCallbacksAreObservedApart() = runComposeSwingTest {
        val first = mutableIntStateOf(0)
        val second = mutableIntStateOf(0)
        val unrelated = mutableIntStateOf(0)
        val heard = mutableListOf<String>()
        val byFirst: (ProbeNode) -> Unit = { heard += "first" }
        val bySecond: (ProbeNode) -> Unit = { heard += "second" }
        val node = composeProbe()
        node.observeReads(byFirst) { first.intValue }
        node.observeReads(bySecond) { second.intValue }

        // Moves the global snapshot forward, so the next observeReads replaces reads recorded under an earlier
        // snapshot even when nothing else applied one in between.
        unrelated.intValue = 1
        awaitIdle()
        node.observeReads(byFirst) { first.intValue }
        second.intValue = 1
        awaitIdle()

        assertEquals(listOf("second"), heard, "observing under one callback must keep the other callback's reads")
    }

    @Test
    fun observingAgainUnderACallbackReplacesOnlyTheReadsRecordedUnderIt() = runComposeSwingTest {
        val dropped = mutableIntStateOf(0)
        val kept = mutableIntStateOf(0)
        val unrelated = mutableIntStateOf(0)
        val heard = mutableListOf<String>()
        val onChanged: (ProbeNode) -> Unit = { heard += "changed" }
        val node = composeProbe()
        node.observeReads(onChanged) { dropped.intValue }

        unrelated.intValue = 1
        awaitIdle()
        node.observeReads(onChanged) { kept.intValue }
        dropped.intValue = 1
        awaitIdle()
        assertEquals(emptyList(), heard, "a read the latest call did not make must no longer be observed")

        kept.intValue = 1
        awaitIdle()
        assertEquals(listOf("changed"), heard, "the latest call's read must be observed")
    }

    @Test
    fun aNodeMovedToAnotherCompositionDetachesAndAttachesAgainAndObservesThere() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        val events = mutableListOf<String>()
        var changes = 0
        val modifier =
            SwingModifier then RecordingElement(events) then ObservingElement(watched::intValue) { changes++ }
        val nested = composeInNestedComposition { Panel(modifier = modifier) {} }

        nested.moveContentOut()
        awaitIdle()
        var disposed = false
        nested.dispose { disposed = true }
        awaitIdle()
        assertTrue(disposed, "the composition the node left is disposed before the change")
        watched.intValue = 1
        awaitIdle()

        assertEquals(1, changes, "a moved node hears a change once the composition it left is disposed")
        assertEquals(
            listOf("onAttach", "onDetach", "onAttach"),
            events,
            "moving a node to another composition detaches it from one and attaches it to the other",
        )
    }

    /**
     * A change applied on another thread is reported by a task posted to the event dispatch thread. A node that
     * moves to another composition before that task runs still hears it once, as the node is attached again by
     * then, and afterwards only from the composition it joined, even while another node keeps observing in the one
     * it left.
     */
    @Test
    fun aNodeMovedBeforeAPostedChangeReportHearsItOnceAndThenOnlyFromTheCompositionItJoined() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        var movedChanges = 0
        var keptChanges = 0
        val nested =
            composeInNestedComposition(
                onMovingOut = {
                    thread {
                        watched.intValue = 1
                        Snapshot.sendApplyNotifications()
                    }.join()
                },
                staying = {
                    Panel(
                        modifier = SwingModifier then ObservingElement(watched::intValue) { keptChanges++ },
                    ) {}
                },
            ) {
                Panel(
                    modifier = SwingModifier then ObservingElement(watched::intValue) { movedChanges++ },
                ) {}
            }

        nested.moveContentOut()
        awaitIdle()

        assertEquals(1, keptChanges, "the node staying in its composition hears the change")
        assertEquals(1, movedChanges, "a change queued before the move reaches the moved node once")
        watched.intValue = 2
        awaitIdle()

        assertEquals(2, keptChanges, "the node staying in its composition hears the next change")
        assertEquals(
            2,
            movedChanges,
            "the moved node hears the next change once, only from the composition it joined",
        )
        nested.dispose()
    }

    @Test
    fun aNodeUnderAMovedNodeIsMovedToTheOtherCompositionWithIt() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        val events = mutableListOf<String>()
        var changes = 0
        var probe: ProbeNode? = null
        val modifier =
            SwingModifier then
                RecordingElement(events) then
                ObservingElement(watched::intValue) { changes++ } then
                ProbeElement { probe = it }
        var calls = 0
        val action: (ProbeNode) -> Unit = { calls++ }
        val nested =
            composeInNestedComposition(
                // Queued while the pass composes, so the move it applies comes before the queue drains.
                onMovingOut = {
                    val node = checkNotNull(probe)
                    synchronized(node.component.treeLock) { node.requestAfterValidation(action) }
                },
            ) {
                Panel { Panel(modifier = modifier) {} }
            }
        val node = checkNotNull(probe)

        nested.moveContentOut()
        awaitIdle()

        assertEquals(0, calls, "a request pending as its node detaches from the composition it leaves never runs")

        var disposed = false
        nested.dispose {
            disposed = true
            synchronized(node.component.treeLock) { node.requestAfterValidation(action) }
        }
        awaitIdle()
        assertTrue(disposed, "the composition the node left is disposed before the change")
        watched.intValue = 1
        awaitIdle()

        assertEquals(1, calls, "a request made once the composition it left is disposed runs")
        assertEquals(1, changes, "the node hears a change once the composition it left is disposed")
        assertEquals(
            listOf("onAttach", "onDetach", "onAttach"),
            events,
            "a node under a moved node detaches from one composition and attaches to the other",
        )
    }

    @Test
    fun aNodeMovedToAnotherCompositionKeepsWhatItsModifierDeclaresAndWhatItCaptured() = runComposeSwingTest {
        val movedTag = "moved"
        val original = JPanel().background
        var declared by mutableStateOf(true)
        val nested =
            composeInNestedComposition {
                Panel(
                    modifier =
                        if (declared) {
                            SwingModifier.testTag(movedTag).styleable { background(Color.RED) }
                        } else {
                            SwingModifier.testTag(movedTag)
                        },
                ) {}
            }

        nested.moveContentOut()
        awaitIdle()

        onNodeWithTag(movedTag)
            .assertIsOfType<JPanel>()
            .assertProperty(Color.RED, "a moved node keeps the value its modifier declares") { background }

        declared = false
        awaitIdle()

        onNodeWithTag(movedTag)
            .assertIsOfType<JPanel>()
            .assertProperty(original, "a moved node puts back the value it stood at before the modifier") { background }
        nested.dispose()
    }

    @Test
    fun aComponentNodeIsDetachedWithoutResettingWhenItsHolderIsReleased() = runComposeSwingTest {
        val events = mutableListOf<String>()
        var present by mutableStateOf(true)
        setContent {
            if (present) Panel(modifier = SwingModifier then RecordingElement(events)) {}
        }
        events.clear()

        present = false
        awaitIdle()

        assertEquals(listOf("onDetach"), events, "a released node is detached, not reset")
    }
}

/** Content composed in a composition nested under the test's own, which [moveContentOut] moves into the test's own. */
internal class NestedComposition(
    private val movedOut: MutableState<Boolean>,
    private val hosted: MutableState<Boolean>,
    private val afterDisposal: MutableState<() -> Unit>,
) {
    /** Moves the content into the test's own composition on the next pass. */
    fun moveContentOut() {
        movedOut.value = true
    }

    /**
     * Disposes the nested composition on the next pass by removing its host. [then] runs in that pass, once the
     * nested composition is disposed.
     */
    fun dispose(then: () -> Unit = {}) {
        afterDisposal.value = then
        hosted.value = false
    }
}

/**
 * Composes [content] as movable content in a composition nested under the test's own, beside [staying], which
 * stays there. [onMovingOut] runs in the test's own composition on the pass that moves [content] into it.
 */
internal suspend fun ComposeSwingTest.composeInNestedComposition(
    onMovingOut: () -> Unit = {},
    staying: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
): NestedComposition {
    val movedOut = mutableStateOf(false)
    val hosted = mutableStateOf(true)
    val afterDisposal = mutableStateOf({})
    setContent {
        val context = rememberCompositionContext()
        val movable = remember { movableContentOf(content) }
        if (hosted.value) {
            NestedContentHost(parent = context) {
                if (!movedOut.value) movable()
                staying()
            }
        }
        if (!hosted.value) SideEffect(afterDisposal.value)
        if (movedOut.value) {
            // Runs once while the pass that moves the content composes; an effect would run after the move is applied.
            @Suppress("RememberReturnType")
            remember { onMovingOut() }
            movable()
        }
    }
    awaitIdle()
    return NestedComposition(movedOut, hosted, afterDisposal)
}

/** Composes a panel carrying a [ProbeNode] and returns the attached node. */
private fun ComposeSwingTest.composeProbe(): ProbeNode {
    var probe: ProbeNode? = null
    setContent { Panel(modifier = SwingModifier then ProbeElement { probe = it }) {} }
    return checkNotNull(probe)
}

internal class ProbeElement(
    private val created: (ProbeNode) -> Unit,
) : SwingModifier.NodeElement<Component, ProbeNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ProbeNode = ProbeNode().also(created)

    override fun update(node: ProbeNode) = Unit

    override fun equals(other: Any?): Boolean = other is ProbeElement

    override fun hashCode(): Int = ProbeElement::class.hashCode()
}

internal class ProbeNode : SwingModifier.ComponentNode<Component>()

/** Observes [watched] on [node] under a callback no one else holds, returning a weak reference to it. */
internal fun observeUnderAFreshCallback(
    node: SwingModifier.Node,
    watched: MutableIntState,
): WeakReference<Any> {
    val onChanged: (SwingModifier.Node) -> Unit = { watched.intValue }
    node.observeReads(onChanged) { watched.intValue }
    return WeakReference(onChanged)
}

/**
 * Has [node]'s scope observe [watched] under a callback no one else holds as it cancels, returning a weak
 * reference to the callback.
 */
private fun observeOnScopeCancellationUnderAFreshCallback(
    node: SwingModifier.Node,
    watched: MutableIntState,
): WeakReference<Any> {
    val onChanged: (SwingModifier.Node) -> Unit = { watched.intValue }
    node.coroutineScope.coroutineContext.job.invokeOnCompletion {
        node.observeReads(onChanged) { watched.intValue }
    }
    return WeakReference(onChanged)
}

/** Observes [watched] on [node] under a callback no one else holds, returning a weak reference to it. */
internal fun observeUnderAFreshCallback(
    node: SwingComponentNode<*>,
    watched: MutableIntState,
): WeakReference<Any> {
    val onChanged: (SwingComponentNode<*>) -> Unit = { watched.intValue }
    node.observeReads(onChanged) { watched.intValue }
    return WeakReference(onChanged)
}

/** Queues an action for [node] under its component's tree lock, returning a weak reference to the node. */
private fun requestDeferredAction(node: ProbeNode): WeakReference<Any> {
    synchronized(node.component.treeLock) { node.requestAfterValidation<ProbeNode> { } }
    return WeakReference(node)
}

/** Queues an action for [node] under its component's tree lock, returning a weak reference to the node. */
private fun requestDeferredAction(node: SwingComponentNode<*>): WeakReference<Any> {
    synchronized(node.component.treeLock) { node.requestAfterValidation<SwingComponentNode<*>> { } }
    return WeakReference(node)
}

private fun requestDeferredActionsOnScopeCancellation(
    node: ProbeNode,
    onCompletion: () -> Unit,
    onAction: () -> Unit,
): WeakReference<Any> {
    val first: (ProbeNode) -> Unit = { onAction() }
    val second: (ProbeNode) -> Unit = { onAction() }
    node.coroutineScope.coroutineContext.job.invokeOnCompletion {
        onCompletion()
        synchronized(node.component.treeLock) {
            node.requestAfterValidation(first)
            node.requestAfterValidation(second)
        }
    }
    return WeakReference(node)
}

/** A panel that hands each node it is told attached to [onAttached]. */
internal class NodeCapturingPanel(
    private val onAttached: (SwingComponentNode<*>) -> Unit,
) : JPanel(),
    SwingComponentNodeListener {
    override fun onAttached(node: SwingComponentNode<*>) = onAttached.invoke(node)

    override fun onDetached(node: SwingComponentNode<*>) = Unit
}

/** Whether [reference] is cleared, asking for a collection several times, since one `System.gc()` is a hint. */
internal suspend fun ComposeSwingTest.isCollected(reference: WeakReference<*>): Boolean {
    repeat(20) {
        if (reference.get() == null) return true
        System.gc()
        awaitIdle()
    }
    return reference.get() == null
}

/** A chain member recording, as it attaches and detaches, how many nodes of its own chain are attached. */
private class LifecycleElement(
    private val label: String,
    private val chain: MutableList<ChainNode>,
    private val sightings: MutableList<String>,
    private val needed: Boolean = true,
) : SwingModifier.NodeElement<Component, ChainNode>() {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "label" to label,
            "chain" to chain,
            "sightings" to sightings,
            "needed" to needed,
        )

    override fun NodeAttachScope.needsNode(): Boolean = needed

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ChainNode {
        // A node of the chain this one replaces has detached by the time a new chain is created.
        chain.removeAll { !it.isAttached }
        return ChainNode(label, chain, sightings).also { chain += it }
    }

    override fun update(node: ChainNode) = Unit

    override fun equals(other: Any?): Boolean = other is LifecycleElement && other.label == label

    override fun hashCode(): Int = label.hashCode()
}

private class ChainNode(
    private val label: String,
    private val chain: List<ChainNode>,
    private val sightings: MutableList<String>,
) : SwingModifier.ComponentNode<Component>() {
    override fun onAttach() {
        sightings += "onAttach $label: ${chain.count { it.isAttached }} of ${chain.size}"
    }

    override fun onDetach() {
        sightings += "onDetach $label: ${chain.count { it.isAttached }} of ${chain.size}"
    }
}

private class RecordingElement(
    private val events: MutableList<String>,
) : SwingModifier.NodeElement<Component, RecordingNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("events" to events)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): RecordingNode = RecordingNode(events)

    override fun update(node: RecordingNode) = Unit

    override fun equals(other: Any?): Boolean = other is RecordingElement

    override fun hashCode(): Int = RecordingElement::class.hashCode()
}

private class RecordingNode(
    private val events: MutableList<String>,
) : SwingModifier.ComponentNode<Component>() {
    override fun onAttach() {
        events += "onAttach"
    }

    override fun onReset() {
        events += "onReset"
    }

    override fun onDetach() {
        events += "onDetach"
    }
}

private class FrameCountingElement(
    private val onFrame: () -> Unit,
) : SwingModifier.NodeElement<Component, FrameCountingNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): FrameCountingNode = FrameCountingNode(onFrame)

    override fun update(node: FrameCountingNode) = Unit

    override fun equals(other: Any?): Boolean = other is FrameCountingElement

    override fun hashCode(): Int = FrameCountingElement::class.hashCode()
}

private class FrameCountingNode(
    private val onFrame: () -> Unit,
) : SwingModifier.ComponentNode<Component>() {
    override fun onAttach() {
        coroutineScope.launch {
            while (true) withFrameNanos { onFrame() }
        }
    }
}

/** Reads [read] under observation when attached, and observes again each time it hears a change. */
private class ObservingElement(
    private val read: () -> Int,
    private val onDetach: () -> Unit = {},
    private val onChange: () -> Unit,
) : SwingModifier.NodeElement<Component, ObservingNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ObservingNode = ObservingNode(read, onDetach, onChange)

    override fun update(node: ObservingNode) = Unit

    override fun equals(other: Any?): Boolean = other is ObservingElement

    override fun hashCode(): Int = ObservingElement::class.hashCode()
}

private class ObservingNode(
    private val read: () -> Int,
    private val onDetach: () -> Unit,
    private val onChange: () -> Unit,
) : SwingModifier.ComponentNode<Component>(),
    ObserverModifierNode {
    override fun onAttach() = observe()

    override fun onDetach() = onDetach.invoke()

    override fun onObservedReadsChanged() {
        onChange()
        observe()
    }

    private fun observe() = observeReads { read() }
}
