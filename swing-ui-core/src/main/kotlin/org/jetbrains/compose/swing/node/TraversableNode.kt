// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.NodeRecords
import org.jetbrains.compose.swing.modifier.SwingModifier

/** A modifier node that later nodes on its component and descendants in the same composition can find by key. */
public interface TraversableNode {
    /** The key other nodes use to find this node, which stays constant while the node is attached. */
    public val traverseKey: Any
}

/**
 * Looks up the first match in [traverseAncestors] order.
 *
 * To observe a snapshot-backed property of the returned node, read it inside [observeReads].
 *
 * @param key the key to match. A null key matches no node.
 * @return the nearest matching node, or null.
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
 * The walk is available during attach and detach callbacks. It follows the composition tree through virtual groups.
 * Inside [observeReads], snapshot reads in the visitor are observed.
 *
 * @param key the key to match. A null key matches no node.
 * @param block receives each matching node. Return false to stop.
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
        if (own >= 0 && !records.visitBefore(own, key, NodeRecord<*, *>::isAttachedAncestor, block)) return
    }
    holder.visitAncestorNodes(key, NodeRecord<*, *>::isAttachedAncestor, block)
}

internal inline fun SwingNodeHolder<*>.visitAncestorNodes(
    key: Any,
    block: (TraversableNode) -> Boolean,
): Unit = visitAncestorNodes(key, NodeRecord<*, *>::isStandingAncestor, block)

private inline fun SwingNodeHolder<*>.visitAncestorNodes(
    key: Any,
    visitable: (NodeRecord<*, *>) -> Boolean,
    block: (TraversableNode) -> Boolean,
) {
    val owner = owner
    var ancestor = parent
    while (ancestor != null && ancestor.owner === owner) {
        if (ancestor is SwingNodeHolder<*>) {
            val records = ancestor.modifierState?.records
            if (records != null && !records.visitBefore(records.size, key, visitable, block)) return
        }
        ancestor = ancestor.parent
    }
}

private inline fun NodeRecords.visitBefore(
    end: Int,
    key: Any,
    visitable: (NodeRecord<*, *>) -> Boolean,
    block: (TraversableNode) -> Boolean,
): Boolean {
    for (index in end - 1 downTo 0) {
        if (index < size && !get(index).visitIfMatching(key, visitable, block)) return false
    }
    return true
}

private inline fun NodeRecord<*, *>.visitIfMatching(
    key: Any,
    visitable: (NodeRecord<*, *>) -> Boolean,
    block: (TraversableNode) -> Boolean,
): Boolean {
    if (visitable(this)) {
        val node = node
        if (node is TraversableNode && node.traverseKey == key) return block(node)
    }
    return true
}

/** Whether this record's node is attached, standing or not. */
internal fun NodeRecord<*, *>.isAttachedAncestor(): Boolean = isAttached

/** Whether this record's node is attached and standing. */
internal fun NodeRecord<*, *>.isStandingAncestor(): Boolean = isAttached && isStanding
