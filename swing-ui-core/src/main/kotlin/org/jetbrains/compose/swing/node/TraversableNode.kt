// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeType
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.util.fastForEach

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
 * A style's attached nodes take the style's position in that order.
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
    val records = holder.recordsInTraversalOrder()
    val own = records.indexOfFirst { it.node === this }
    if (own >= 0 && !records.visitBefore(own, key, block)) return
    holder.visitAncestorNodes(key, block)
}

internal fun SwingNodeHolder<*>.visitAncestorNodes(
    key: Any?,
    block: (TraversableNode) -> Boolean,
) {
    if (key == null) return
    val owner = owner
    var ancestor = if (owner?.traversalKeys?.hasNodes(key) == false) null else parent
    while (ancestor != null && ancestor.owner === owner) {
        if (ancestor is SwingNodeHolder<*>) {
            val records = ancestor.recordsInTraversalOrder()
            if (!records.visitBefore(records.size, key, block)) return
        }
        ancestor = ancestor.parent
    }
}

private fun SwingNodeHolder<*>.recordsInTraversalOrder(): List<NodeRecord<*, *>> {
    val state = modifierState
    val installed = state?.records ?: return emptyList()
    val batch = owner?.updateBatch
    val outer = batch?.takeIf { it.diffingState === state }?.diffingRecords ?: installed
    return if (state.firstStyle == null && outer === installed) {
        installed
    } else {
        buildList {
            outer.fastForEach { record ->
                if (record != null && record.declaringNode == null) {
                    add(record)
                    val style = record.node as? StyleNode
                    if (style != null) addStyleRecords(style, installed)
                }
            }
        }
    }
}

private fun MutableList<NodeRecord<*, *>>.addStyleRecords(
    style: StyleNode,
    installed: List<NodeRecord<*, *>>,
) {
    val applying = style.applyingComponentRecords
    (applying ?: installed).fastForEach { nested ->
        if (nested != null && nested.declaringNode === style) add(nested)
    }
    if (applying != null) {
        installed.fastForEach { nested ->
            if (nested.declaringNode === style && nested.nodeType === ParentLayoutNodeType) add(nested)
        }
    }
}

/** Visits the attached nodes with [key] before position [end], last first; returns `false` once stopped. */
private fun List<NodeRecord<*, *>>.visitBefore(
    end: Int,
    key: Any,
    block: (TraversableNode) -> Boolean,
): Boolean {
    repeat(end) { offset ->
        val record = get(end - 1 - offset)
        if (record.isAttached) {
            val node = record.node
            if (node is TraversableNode && node.traverseKey == key && !block(node)) return false
        }
    }
    return true
}

/** Counts attached nodes by key. */
internal class TraversalKeys {
    private val keys = mutableMapOf<Any, Count>()

    fun hasNodes(key: Any): Boolean = key in keys

    fun add(key: Any) {
        keys.getOrPut(key, ::Count).attached++
    }

    fun remove(key: Any) {
        val count = keys.getValue(key)
        count.attached--
        if (count.attached == 0) keys.remove(key)
    }

    private class Count {
        var attached = 0
    }
}
