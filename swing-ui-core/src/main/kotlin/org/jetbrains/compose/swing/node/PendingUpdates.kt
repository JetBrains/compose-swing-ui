// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.SwingFrameClock
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.modifier.NodeInfo
import org.jetbrains.compose.swing.modifier.PropertyInfo
import org.jetbrains.compose.swing.modifier.Slot
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.applyModifierDiff

/**
 * The component work an owner's nodes requested and the owner has not yet done: the holders whose properties or
 * demand are out of date, and whether the owner may do that work now.
 *
 * Nodes only record a request here. The owner flushes at its own points - the end of an apply batch, the end of the
 * outermost snapshot delivery, a property update that runs outside any of them - and at a request made while nothing
 * is in flight, which keeps a change made outside any of them applied inside the event that made it.
 */
internal class PendingUpdates(
    val snapshotObserver: OwnerSnapshotObserver,
    val updateBatch: ComponentUpdateBatch,
) : ComponentUpdateRequests {
    private val pending = LinkedHashSet<SwingNodeHolder<*>>()

    private var isResolving = false

    override val propertyInfos: MutableMap<Slot<*>, PropertyInfo> by lazy(LazyThreadSafetyMode.NONE) { HashMap() }

    override val nodeInfos: MutableMap<SwingModifier.Node, NodeInfo> by lazy(LazyThreadSafetyMode.NONE) { HashMap() }

    /** The settle a caller asked for while something was in flight, run at the end of the next flush. */
    private var settlement: (() -> Unit)? = null

    private val isInFlight: Boolean
        get() =
            snapshotObserver.isDelivering || updateBatch.isRunning || isResolving

    override fun onRequestPropertyUpdate(holder: SwingNodeHolder<*>) {
        if (isInFlight || holder.modifierState?.demandInvalidated == true) {
            request(holder)
        } else if (holder.owner?.updateBatch === updateBatch) {
            // Nothing is queued to drain, so no snapshot write unrelated to the request is delivered with it.
            runReportingUncaught { holder.resolveInvalidations() }
        }
    }

    override fun onRequestDemandUpdate(holder: SwingNodeHolder<*>) = request(holder)

    override fun answerPropertyRequest(holder: SwingNodeHolder<*>) {
        if (holder.modifierState?.demandInvalidated != true) pending.remove(holder)
    }

    override fun onEndApplyChanges() {
        if (snapshotObserver.isDelivering || isResolving) return
        // Inside the batch the requests are resolved without the settlement, which waits for the batch to close.
        if (updateBatch.isRunning) resolve() else flush()
    }

    override fun deliverSnapshotChanges(onChanged: () -> Unit) {
        runEveryStep({ snapshotObserver.deliver(onChanged) }) {
            if (!isInFlight) flush()
        }
    }

    /**
     * Delivers [onChanged] as the observer's notification: as [deliverSnapshotChanges], but flushing where the
     * outermost delivery ends even if the batch still looks running, since an apply that failed partway never ends
     * its batch and would park the requests for good.
     */
    fun deliverObserved(onChanged: () -> Unit) {
        runEveryStep({ snapshotObserver.deliver(onChanged) }) {
            if (!snapshotObserver.isDelivering && !isResolving) {
                flush()
                // State an observer created reports its next write; pending writes advance the snapshot when sent.
                if (!Snapshot.current.hasPendingChanges()) Snapshot.notifyObjectsInitialized()
            }
        }
    }

    /** Settles through [clock] now, or at the end of the next flush when something is in flight. */
    fun settleNow(clock: SwingFrameClock) {
        if (isInFlight) {
            if (settlement == null) settlement = clock::settleInPlace
        } else {
            clock.settleInPlace()
        }
    }

    /** Records that [holder]'s properties or demand are out of date, and flushes where nothing is in flight. */
    private fun request(holder: SwingNodeHolder<*>) {
        pending.add(holder)
        if (!isInFlight) flush()
    }

    private fun flush() {
        runEveryStep({ resolve() }) {
            val action = settlement
            settlement = null
            action?.invoke()
        }
    }

    /**
     * Resolves the pending holders in request order. A failure inside an apply batch stops here and leaves what is
     * still pending for the next flush. Outside one, the rest is resolved and the first failure thrown at the end.
     */
    private fun resolve() {
        if (isResolving || pending.isEmpty()) return
        val batch = updateBatch
        isResolving = true
        var failure: Throwable? = null
        try {
            while (pending.isNotEmpty()) {
                val holder = pending.first()
                pending.remove(holder)
                if (holder.owner?.updateBatch !== batch) continue
                if (batch.isRunning || holder.modifierState?.demandInvalidated == true) {
                    holder.resolveInvalidations()
                } else {
                    failure =
                        collectFailure(failure) {
                            runReportingUncaught { holder.resolveInvalidations() }
                        }
                }
                // What the resolves published reaches the descendants that read it before a setter's settle runs, and
                // state they created reports its next write, as after a recomposer's apply.
                if (pending.isEmpty()) {
                    failure = collectFailure(failure) { Snapshot.notifyObjectsInitialized() }
                }
            }
        } finally {
            isResolving = false
        }
        failure?.let { throw it }
    }

    /** Brings the modifier and its styles up to date after a provider or an observed input changes. */
    private fun SwingNodeHolder<*>.resolveInvalidations() {
        val state = modifierState?.takeUnless { deactivated || usedUp || compositionRoot.awaitingAttachment } ?: return
        if (state.demandInvalidated) {
            applyModifierDiff(state.declared)
        } else if (state.hasDirtyProperties) {
            state.updateProperties(this) {}
        }
    }
}

/**
 * Builds the [PendingUpdates] of one owner around [updateBatch] and an observer whose change notifications run through
 * [route]: it is given the delivery that flushes at its end, and the callback to deliver.
 */
internal fun pendingUpdatesFor(
    updateBatch: ComponentUpdateBatch,
    route: (deliver: (() -> Unit) -> Unit, onChanged: () -> Unit) -> Unit,
): PendingUpdates {
    lateinit var pending: PendingUpdates
    val deliver: (() -> Unit) -> Unit = { pending.deliverObserved(it) }
    pending = PendingUpdates(OwnerSnapshotObserver { onChanged -> route(deliver, onChanged) }, updateBatch)
    return pending
}
