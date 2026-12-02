// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.modifier.SwingModifier

/** A [SwingModifier.Node] notified through [onObservedReadsChanged] when a value read in [observeReads] changes. */
public interface ObserverModifierNode {
    /**
     * Runs on the Event Dispatch Thread when a value read in [observeReads] changes.
     * Call [observeReads] again to keep observing.
     */
    public fun onObservedReadsChanged()
}

/**
 * Runs [block], recording its reads under this node; after one of them changes, calls
 * [ObserverModifierNode.onObservedReadsChanged] once, while the node is attached.
 *
 * @throws IllegalStateException if this node is not attached or the call is off the Event Dispatch Thread.
 */
public fun <T> T.observeReads(block: () -> Unit): Unit where T : SwingModifier.Node, T : ObserverModifierNode =
    observeReads(OnObservedReadsChanged, block)

/**
 * Runs [block] and calls [onChanged] with this node when a recorded read changes while the node is attached.
 *
 * Reads are snapshot state and [composition locals][currentValueOf]. A [traverseAncestors] or [findNearestAncestor]
 * call records only the snapshot reads its walk makes; a node appearing, leaving or moving among the ancestors
 * does not invalidate the observation.
 * During an apply, callbacks run from ancestors to descendants once the new group and local inputs are readable.
 * Where a group changed, its host receives the merged layout declarations after these callbacks and their refreshes.
 * A callback can be scheduled again once it starts. A callback failure is reported after pending callbacks run.
 * Invalidations queued during failure reporting are delivered afterward.
 * A frame settlement requested by an observation callback waits until all pending observation callbacks finish.
 *
 * Reads recorded with the same [onChanged] instance on one node form one observation, and a later call with that
 * instance replaces the reads it recorded before. Pass a stable [onChanged] instance for each independent set of
 * reads, and a different instance for each set that must be observed separately.
 *
 * @throws IllegalStateException if this node is not attached or the call is off the Event Dispatch Thread.
 */
public fun <T : SwingModifier.Node> T.observeReads(
    onChanged: (T) -> Unit,
    block: () -> Unit,
) {
    checkEventDispatchThread()
    requireOwner().snapshotObserver.observeReads(this, onChanged, block)
}

private val OnObservedReadsChanged: (ObserverModifierNode) -> Unit = { it.onObservedReadsChanged() }
