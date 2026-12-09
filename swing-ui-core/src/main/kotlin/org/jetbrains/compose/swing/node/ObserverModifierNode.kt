// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.modifier.SwingModifier

/** A [SwingModifier.Node] notified through [onObservedReadsChanged] when a value read in [observeReads] changes. */
public interface ObserverModifierNode {
    /**
     * Runs on the event dispatch thread when the committed snapshot change is delivered. A discrete settlement
     * requested during delivery runs after the callbacks finish. Call [observeReads] again to keep observing.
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
 * Runs [block], recording its reads under this node and [onChanged]; after one of them changes, calls
 * [onChanged] with this node once. A change made before the node detached can still reach [onChanged] after it, so
 * an [onChanged] that acts only on an attached node checks [SwingModifier.Node.isAttached]. [onChanged] must not
 * throw: a throw stops the change from reaching the callbacks after it. Detaching drops the node's reads, including
 * those of a change delivered while it detaches and attaches again.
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

private val OnObservedReadsChanged: (SwingModifier.Node) -> Unit = { node ->
    if (node.isAttached && node is ObserverModifierNode) runReportingUncaught { node.onObservedReadsChanged() }
}
