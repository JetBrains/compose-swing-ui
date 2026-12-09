// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.SwingFrameClock
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.modifier.applyModifierDiff

/**
 * The component work an owner's nodes requested and the owner has not yet done: the holders whose properties or
 * demand are out of date, and whether the owner may do that work now.
 *
 * Nodes only record a request here. The owner flushes at its own points - the end of an apply batch, the end of the
 * outermost snapshot delivery, a property update that runs outside any of them - and at a request made while nothing
 * is in flight, which keeps a change made outside any of them settled inside the event that made it.
 */
internal class PendingUpdates(
    val snapshotObserver: OwnerSnapshotObserver,
    val updateBatch: ComponentUpdateBatch,
) : ComponentUpdateRequests {
    private val pending = LinkedHashSet<SwingNodeHolder<*>>()

    private var isResolving = false

    /** The settle a caller asked for while something was in flight, run at the end of the next flush. */
    private var settlement: (() -> Unit)? = null

    /** Whether a style provider published a different value since the last flush. */
    private var stylePublicationChanged: Boolean = false

    private val isInFlight: Boolean
        get() =
            snapshotObserver.isDelivering || updateBatch.isRunning || isResolving

    override fun onRequestPropertyUpdate(holder: SwingNodeHolder<*>) = request(holder)

    override fun onRequestDemandUpdate(holder: SwingNodeHolder<*>) = request(holder)

    override fun onStylePublicationChanged() {
        stylePublicationChanged = true
    }

    override fun onEndApplyChanges() {
        if (snapshotObserver.isDelivering || isResolving) return
        // Inside the batch the requests are resolved without the settlement, which waits for the batch to close.
        if (updateBatch.isRunning) resolve(publishStyleChanges = false) else flush(publishStyleChanges = false)
    }

    override fun deliverSnapshotChanges(onChanged: () -> Unit) {
        runEveryStep({ snapshotObserver.deliver(onChanged) }) {
            if (!isInFlight) flush(publishStyleChanges = true)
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
        if (!isInFlight) flush(publishStyleChanges = false)
    }

    private fun flush(publishStyleChanges: Boolean) {
        runEveryStep({ resolve(publishStyleChanges) }, { settle() })
    }

    private fun settle() {
        val action = settlement ?: return
        settlement = null
        action()
    }

    /**
     * Resolves the pending holders in request order. A failure inside an apply batch stops here and leaves what is
     * still pending for the next flush. Outside one, the rest is resolved and the first failure thrown at the end.
     */
    private fun resolve(publishStyleChanges: Boolean) {
        if (isResolving || pending.isEmpty()) return
        val batch = updateBatch
        isResolving = true
        stylePublicationChanged = false
        var failure: Throwable? = null
        try {
            while (pending.isNotEmpty() || (publishStyleChanges && stylePublicationChanged)) {
                if (pending.isEmpty()) {
                    // A provider can publish while resolving an input change. Let its observers enqueue
                    // the affected descendants before allowing a setter to settle the composition.
                    stylePublicationChanged = false
                    failure = collectFailure(failure) { Snapshot.sendApplyNotifications() }
                } else {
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
            applyModifierDiff(state.settledModifier)
        } else if (state.hasDirtyOutputs(this)) {
            state.updateProperties(this) {}
        }
    }
}

/**
 * Builds the [PendingUpdates] of one owner around [updateBatch] and an observer whose change notifications run through
 * [route]: it is handed the delivery that flushes at its end, and the callback to deliver.
 */
internal fun pendingUpdatesFor(
    updateBatch: ComponentUpdateBatch,
    route: (deliver: (() -> Unit) -> Unit, onChanged: () -> Unit) -> Unit,
): PendingUpdates {
    lateinit var pending: PendingUpdates
    val deliver: (() -> Unit) -> Unit = { pending.deliverSnapshotChanges(it) }
    pending = PendingUpdates(OwnerSnapshotObserver { onChanged -> route(deliver, onChanged) }, updateBatch)
    return pending
}
