// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.SwingFrameClock
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.style.StyleNode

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

    private val isInFlight: Boolean
        get() =
            snapshotObserver.isDelivering || updateBatch.isRunning || isResolving

    override fun onRequestPropertyUpdate(holder: SwingNodeHolder<*>) = request(holder)

    override fun onRequestDemandUpdate(holder: SwingNodeHolder<*>) = request(holder)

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
        runEveryStep({ resolve() }, { settle() })
    }

    private fun settle() {
        val action = settlement ?: return
        settlement = null
        action()
    }

    /**
     * Resolves the pending holders in request order. A failure ends the pass and leaves what is still pending for
     * the next flush.
     */
    private fun resolve() {
        if (isResolving || pending.isEmpty()) return
        val batch = updateBatch
        isResolving = true
        try {
            while (pending.isNotEmpty()) {
                val holder = pending.first()
                pending.remove(holder)
                if (holder.owner?.updateBatch === batch) holder.resolveInvalidations()
            }
        } finally {
            isResolving = false
        }
    }

    /** Brings the modifier and its styles up to date after a provider or an observed input changes. */
    private fun SwingNodeHolder<*>.resolveInvalidations() {
        val state = modifierState?.takeUnless { deactivated || usedUp || compositionRoot.awaitingAttachment } ?: return
        if (state.demandInvalidated) {
            applyModifierDiff(state.settledModifier)
        }
        if (!state.finished) return
        var first: StyleNode? = null
        state.forEachStyle(this) {
            if (first == null && it.isStale) first = it
        }
        first?.restyle()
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
