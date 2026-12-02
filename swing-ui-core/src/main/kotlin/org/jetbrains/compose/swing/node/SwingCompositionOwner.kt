// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.StyleCollector
import kotlin.coroutines.CoroutineContext

/**
 * What one composition owns and every node under it shares.
 *
 * A node takes it from its parent as it is inserted, so it travels the node tree rather than being
 * handed out by the applier - which has no stake in it, and reads what it needs off its own root like
 * any other node. Only the root is attached from outside, by the composition that owns it.
 *
 * A node is attached on the top-down insert pass. That is earlier than the tree it stands in strictly
 * requires, and deliberately so: a node's update block runs between the top-down and bottom-up passes
 * and reads what is here - it is where a snapshot-observing component such as `Canvas` adopts the
 * observer - so an attach left to the bottom-up pass would reach a component already attached and
 * painted, leaving it observing nothing.
 *
 * One owner stands for the whole life of the composition behind it, so what a node reads through it on
 * its first pass is what it reads on every later one, until the node moves to another composition.
 */
internal interface SwingCompositionOwner {
    /** Whether this owner's composition has been released, so none of its nodes is in a composition any more. */
    val isReleased: Boolean

    /** Whether Compose has changes ready to apply to this owner. */
    val hasPendingChanges: Boolean get() = false

    /**
     * The observer every attached node's [observeReads] records with, under a scope of its own: a modifier
     * node, or a [SwingComponentNode].
     */
    val snapshotObserver: OwnerSnapshotObserver

    /** The counts of attached traversable nodes in this composition. */
    val traversalKeys: TraversalKeys

    /**
     * The collector every style node of this composition collects its style with, one collect at a time. Created on
     * first access.
     */
    val styleCollector: StyleCollector

    /**
     * Runs [action] immediately on the Event Dispatch Thread, or after the component tree lock is released.
     * Deferred requests coalesce by node and callback identity and end when the node detaches.
     * The node must be attached to this composition.
     */
    fun <N : SwingModifier.Node> requestAfterValidation(
        node: N,
        action: (N) -> Unit,
    )

    /** Cancels this node's pending callbacks. */
    fun cancelAfterValidation(node: SwingModifier.Node)

    /**
     * Runs [action] as [requestAfterValidation] does for a modifier node. Deferred requests end when the node detaches,
     * with [cancelAfterValidation]. The component node must be attached to this composition.
     */
    fun <N : SwingComponentNode<*>> requestAfterValidation(
        node: N,
        action: (N) -> Unit,
    )

    /**
     * Revalidates [node]'s component on the Event Dispatch Thread. Under the tree lock, invalidates immediately
     * and defers revalidation. The request survives modifier removal and ends on component reset or release.
     */
    fun invalidateLayout(node: SwingComponentNode<*>)

    /** Cancels this component node's pending after-validation actions, its revalidation included. */
    fun cancelAfterValidation(node: SwingComponentNode<*>)

    /**
     * Runs the frame this composition's pending writes are owed inside the event being dispatched,
     * rather than from an event of its own - which is what puts a declaration back onto a widget before
     * the user sees the change it answers. See [MirrorState.report].
     *
     * A request made from an observed-read callback waits until the pending callbacks have run. A running
     * frame settles the changes it already owns. Runs on the event dispatch thread.
     */
    fun settleNow()

    /**
     * The batch of component updates in flight, which is how a settle that cannot run until the batch
     * has attached a node's children is handed over - see [SwingNodeHolder.childSettle].
     */
    val updateBatch: ComponentUpdateBatch

    /**
     * The debug-only checks this composition is held to, or `null` where nothing installed any. See
     * [SwingCompositionDiagnostics].
     */
    val diagnostics: SwingCompositionDiagnostics?

    /**
     * The parent [CompositionContext][androidx.compose.runtime.CompositionContext]'s effect context,
     * which is what a [SwingModifier.Node][org.jetbrains.compose.swing.modifier.SwingModifier.Node]'s
     * `coroutineScope` runs on - its `withFrameNanos` therefore resolves to the window's frame clock, and
     * harness frame control reaches it the same way it reaches `LaunchedEffect`.
     */
    val coroutineContext: CoroutineContext
}

/**
 * The composition this node stands in. Fails on a node that stands in none. A root stands in its composition from
 * before the applier is built over it until the composition is disposed.
 */
internal fun SwingComponentNode<*>.requireOwner(): SwingCompositionOwner =
    checkNotNull(owner) { "The node holding $component has not been attached to a composition" }

/** Queues snapshot invalidations until the inputs of any outstanding apply are readable. */
internal fun SwingCompositionOwner.deliverSnapshotChanges(onChanged: () -> Unit) {
    if (isReleased) return
    val changes = updateBatch.observedChanges
    runEveryStep(
        { snapshotObserver.deliver(changes, onChanged) },
        {
            if (!snapshotObserver.isDelivering && !updateBatch.holdsObservedChanges && changes.hasPending) {
                if (hasPendingChanges) changes.awaitApply(this) else changes.drain()?.let(::reportUncaught)
            }
        },
    )
}
