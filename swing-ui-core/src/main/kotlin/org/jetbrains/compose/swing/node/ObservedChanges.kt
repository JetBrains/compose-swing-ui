// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.util.DeferredAction
import org.jetbrains.compose.swing.util.fastForEach
import java.util.IdentityHashMap
import java.util.TreeMap

/** Pending invalidations for one composition, deduplicated until each callback runs. */
internal class ObservedChanges {
    private val pending = LinkedHashSet<ObservedChange>()
    private var ordered: TreeMap<Int, LinkedHashSet<ObservedChange>>? = null

    private var deliveryTurn: DeferredAction? = null
    private var isDraining = false
    private val settles = LinkedHashSet<() -> Unit>()
    private var componentRefreshes: IdentityHashMap<SwingNodeHolder<*>, LocalConsumerRefresh>? = null

    val hasPending: Boolean get() = pending.isNotEmpty()

    /** The batch drains after publishing its inputs. This turn also covers an apply that leaves no Swing work. */
    fun awaitApply(owner: SwingCompositionOwner) {
        val turn =
            deliveryTurn ?: DeferredAction {
                val applying = owner.hasPendingChanges || owner.updateBatch.holdsObservedChanges
                if (!owner.isReleased && !applying && hasPending) drain()?.let(::reportUncaught)
            }.also { deliveryTurn = it }
        turn.schedule()
    }

    fun enqueue(change: ObservedChange) {
        if (isDraining) {
            enqueueOrdered(change)
        } else {
            pending.add(change)
        }
    }

    fun refreshComponent(
        holder: SwingNodeHolder<*>,
        refreshLocalMap: Boolean = false,
    ) {
        val owner = holder.owner ?: return
        if (!holder.isAttached) return
        val refreshes =
            componentRefreshes ?: IdentityHashMap<SwingNodeHolder<*>, LocalConsumerRefresh>().also {
                componentRefreshes = it
            }
        val pending = refreshes[holder]
        if (pending == null) {
            val refresh = LocalConsumerRefresh(holder, owner, refreshLocalMap)
            refreshes[holder] = refresh
            enqueue(refresh)
        } else if (refreshLocalMap) {
            pending.refreshLocalMap = true
        }
    }

    fun drain(
        previousFailure: Throwable? = null,
        settle: ((refreshBeforeSettle: () -> Unit) -> Unit)? = null,
    ): Throwable? {
        if (isDraining) return if (settle == null) previousFailure else drainChanges(previousFailure, settle)
        val outer = activeDrain.get()
        if (outer == null) activeDrain.set(this)
        isDraining = true
        var failure = previousFailure
        try {
            if (pending.isNotEmpty()) {
                pending.forEach(::enqueueOrdered)
                pending.clear()
            }
            failure = collectFailure(failure) { Snapshot.sendApplyNotifications() }
            failure = drainChanges(failure, settle)
        } finally {
            isDraining = false
            if (outer == null) {
                activeDrain.set(null)
                if (settles.isNotEmpty()) {
                    val deferred = settles.toList()
                    settles.clear()
                    deferred.fastForEach { failure = collectFailure(failure, it) }
                }
            }
        }
        return failure
    }

    private fun drainChanges(
        previousFailure: Throwable?,
        settle: ((refreshBeforeSettle: () -> Unit) -> Unit)?,
    ): Throwable? {
        var failure = runPendingChanges(previousFailure)
        if (settle != null) {
            settle { failure = runPendingChanges(failure) }
            failure = runPendingChanges(failure)
        }
        return failure
    }

    private fun runPendingChanges(previousFailure: Throwable?): Throwable? {
        var failure = previousFailure
        while (true) {
            val change = pollNext()
            if (change == null) {
                failure = collectFailure(failure) { Snapshot.sendApplyNotifications() }
                if (ordered?.isEmpty() != false) return failure
            } else {
                failure = collectFailure(failure, change::run)
            }
        }
    }

    private fun pollNext(): ObservedChange? {
        val queue = ordered
        val next = queue?.firstEntry() ?: return null
        val callbacks = next.value.iterator()
        val change = callbacks.next()
        callbacks.remove()
        if (next.value.isEmpty()) queue.pollFirstEntry()
        forgetRefresh(change)
        return change
    }

    private fun enqueueOrdered(change: ObservedChange) {
        // At this depth the notifications mark all stale records before the component starts writing.
        var order = if (change is LocalConsumerRefresh) 1 else 0
        var node: NodeHolder? = change.holder
        while (node != null) {
            if (node.isGone()) {
                forgetRefresh(change)
                return
            }
            order += 2
            node = node.parent
        }
        val queue = ordered ?: TreeMap<Int, LinkedHashSet<ObservedChange>>().also { ordered = it }
        queue.getOrPut(order) { LinkedHashSet() }.add(change)
    }

    private fun NodeHolder.isGone(): Boolean {
        if (owner == null || deactivated) return true
        return awaitingAttachment && parent == null
    }

    private fun forgetRefresh(change: ObservedChange) {
        if (change is LocalConsumerRefresh) componentRefreshes?.remove(change.holder)
    }

    companion object {
        /** Nested owners may share a frame clock, so a settle waits for the outermost drain on the EDT. */
        private val activeDrain = ThreadLocal<ObservedChanges>()

        fun settle(action: () -> Unit) {
            val drain = activeDrain.get()
            if (drain == null) {
                action()
            } else {
                drain.settles.add(action)
            }
        }
    }
}

/** An invalidation records the callback and its attachment, even if the node detaches before delivery. */
internal interface ObservedChange {
    val holder: NodeHolder?

    val order: Int get() = 0

    fun run()
}
