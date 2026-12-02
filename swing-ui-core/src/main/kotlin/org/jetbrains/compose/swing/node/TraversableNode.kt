// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.SwingModifier

/** A modifier node that later nodes on its component and descendants in the same composition can find by key. */
public interface TraversableNode {
    /** The key other nodes use to find this node, which stays constant while the node is attached. */
    public val traverseKey: Any
}

/**
 * Returns the first node [traverseAncestors] visits for [key], or `null` if none matches.
 *
 * To observe a snapshot-backed property of the returned node, read it inside [observeReads].
 *
 * @throws IllegalStateException if this node is detached or the call is off the Event Dispatch Thread.
 */
public fun SwingModifier.Node.findNearestAncestor(key: Any?): TraversableNode? {
    var nearest: TraversableNode? = null
    traverseAncestors(key) {
        nearest = it
        false
    }
    return nearest
}

/**
 * Visits attached modifier nodes with [key] in reverse declaration order, starting immediately before this node on
 * the same component and then walking outward through ancestor components in the same composition.
 *
 * Within each component, visits attached declarations in reverse order, including during attach callbacks.
 * A delegator's component and layout delegates participate at their declared positions.
 * The walk follows the composition tree through virtual groups and ends at the composition root.
 * Return `false` from [block] to stop.
 * Inside [observeReads], only snapshot reads during the walk can invalidate the observation.
 *
 * @throws IllegalStateException if this node is detached or the call is off the Event Dispatch Thread.
 */
public fun SwingModifier.Node.traverseAncestors(
    key: Any?,
    block: (TraversableNode) -> Boolean,
) {
    checkEventDispatchThread()
    val holder = checkNotNull(holder) { "Node is not attached" }
    if (key == null) return
    val records = holder.modifierState?.records
    if (records != null) {
        val own = records.indexOfFirst { it.node === this }
        if (own >= 0 && !records.visitRecordsBefore(own) { it.visitIfMatching(key, block) }) return
    }
    holder.visitAncestorNodes(key, block)
}

internal inline fun SwingNodeHolder<*>.visitAncestorNodes(
    key: Any?,
    block: (TraversableNode) -> Boolean,
) {
    val owner = owner
    if (key == null || owner?.traversableNodeCount == 0) return
    var ancestor = parent
    while (ancestor != null && ancestor.owner === owner) {
        if (ancestor is SwingNodeHolder<*>) {
            val records = ancestor.modifierState?.records
            if (records != null && !records.visitTraversalCandidates { it.visitIfMatching(key, block) }) return
        }
        ancestor = ancestor.parent
    }
}

private inline fun NodeRecord<*, *>.visitIfMatching(
    key: Any,
    block: (TraversableNode) -> Boolean,
): Boolean {
    if (isStanding && isAttached) {
        val node = node
        if (node is TraversableNode && node.traverseKey == key) return block(node)
    }
    return true
}
