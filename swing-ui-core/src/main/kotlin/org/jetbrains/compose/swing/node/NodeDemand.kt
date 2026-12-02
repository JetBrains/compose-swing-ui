// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

@file:JvmName("NodeKt")
@file:JvmMultifileClass

package org.jetbrains.compose.swing.node

import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.StyleElement
import org.jetbrains.compose.swing.style.hasStylePublisher
import org.jetbrains.compose.swing.util.fastForEach
import java.awt.Component

/**
 * What a [SwingModifier.NodeElement] reads to decide whether a node is attached for it at this position. Core asks
 * before attach and again after [invalidateBelow]. Snapshot reads are not observed.
 */
public sealed interface NodeAttachScope {
    /**
     * Returns the nearest node with [key] on an ancestor component, or `null` if none matches. The search
     * starts at the parent of the component the element is asked about, in the composition tree.
     *
     * @throws IllegalStateException if the call is off the Event Dispatch Thread.
     */
    public fun findNearestAncestor(key: Any?): TraversableNode?

    /**
     * Visits the nodes with [key] on ancestor components as [traverseAncestors] does, starting at the nearest ancestor
     * component and skipping the nodes of the component the element is asked about. Return `false` from [block] to
     * stop.
     *
     * @throws IllegalStateException if the call is off the Event Dispatch Thread.
     */
    public fun traverseAncestors(
        key: Any?,
        block: (TraversableNode) -> Boolean,
    )
}

/**
 * Asks again whether the elements on components below this node are attached. Call when a provider appears, leaves,
 * or changes a value that [SwingModifier.NodeElement.needsNode] reads. Rechecks run when pending updates finish, or
 * immediately when no update is in progress. The first failure of such a check stops the drain, and the rechecks
 * not yet run stay pending for the next flush. Call on the Event Dispatch Thread while attached.
 *
 * @throws IllegalStateException if this node is detached or the call is off the Event Dispatch Thread.
 */
public fun SwingModifier.Node.invalidateBelow() {
    checkEventDispatchThread()
    val holder = checkNotNull(holder) { "Node is not attached" }
    holder.invalidateDemandBelow()
}

/** Asks a holder's elements whether they need a node, without observing snapshot reads. */
internal class DemandScope(
    val holder: SwingNodeHolder<*>,
) : NodeAttachScope {
    val component: Component get() = holder.component

    // A style element needs no node of its own where nothing above provides it styles to pass on, and what a
    // publisher above provides is the holder's to say.
    fun ask(element: SwingModifier.NodeElement<*, *>): Boolean =
        Snapshot.withoutReadObservation {
            with(element) { needsNode() } || (element is StyleElement<*, *> && holder.hasStylePublisher())
        }

    override fun findNearestAncestor(key: Any?): TraversableNode? {
        var nearest: TraversableNode? = null
        traverseAncestors(key) {
            nearest = it
            false
        }
        return nearest
    }

    override fun traverseAncestors(
        key: Any?,
        block: (TraversableNode) -> Boolean,
    ) {
        checkEventDispatchThread()
        if (key == null) return
        holder.visitAncestorNodes(key, block)
    }
}

internal fun SwingNodeHolder<*>.invalidateDemandBelow() {
    val owner = owner?.takeUnless { it.isReleased || deactivated } ?: return
    owner.deliverSnapshotChanges { children.fastForEach { it.invalidateDemandSubtree(owner.updateBatch) } }
}

internal fun NodeHolder.invalidateDemandSubtree(batch: ComponentUpdateBatch) {
    if (deactivated || owner?.updateBatch !== batch) return
    if (this is SwingNodeHolder<*>) requestDemandUpdate()
    children.fastForEach { it.invalidateDemandSubtree(batch) }
}

internal fun SwingNodeHolder<*>.requestDemandUpdate() {
    val state = modifierState ?: return
    state.demandInvalidated = true
    state.forEachStyle(this) { it.markDirty() }
    owner?.onRequestDemandUpdate(this)
}
