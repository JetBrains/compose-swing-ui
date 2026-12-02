// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.SwingModifierState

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
    val state = holder.modifierState
    if (state != null && !state.visitAncestorsOf(this, { it.traverseKey == key }, block)) return
    holder.visitAncestorNodes(key, block)
}

internal fun SwingNodeHolder<*>.visitAncestorNodes(
    key: Any,
    block: (TraversableNode) -> Boolean,
) {
    val owner = owner
    var ancestor = parent
    while (ancestor != null && ancestor.owner === owner) {
        if (ancestor is SwingNodeHolder<*>) {
            val ancestorState = ancestor.modifierState
            if (ancestorState != null && !ancestorState.visitAncestorsOf(null, { it.traverseKey == key }, block)) return
        }
        ancestor = ancestor.parent
    }
}

private fun SwingModifierState.visitAncestorsOf(
    caller: SwingModifier.Node?,
    matches: (TraversableNode) -> Boolean,
    block: (TraversableNode) -> Boolean,
): Boolean {
    var root = caller
    while (root?.parent != null) root = root.parent
    val visit = AncestorVisit(caller, matches, block)
    val start = if (root == null) current.size - 1 else current.indexOf(root)
    repeat(start + 1) { step ->
        val node = current.nodeAt(start - step)
        if (node != null && node.isAttached && !node.visitInReverse(visit::visit)) return false
    }
    return true
}

/** Hands the matching nodes to [block] once the walk has passed [caller], or from the start without one. */
private class AncestorVisit(
    private val caller: SwingModifier.Node?,
    private val matches: (TraversableNode) -> Boolean,
    private val block: (TraversableNode) -> Boolean,
) {
    private var beforeCaller = caller == null

    fun visit(node: SwingModifier.Node): Boolean {
        if (beforeCaller && stopsAt(node)) return false
        if (node === caller) beforeCaller = true
        return true
    }

    private fun stopsAt(node: SwingModifier.Node): Boolean = node is TraversableNode && matches(node) && !block(node)
}

/** Visits attached delegates deepest and latest first, then the node. */
internal fun SwingModifier.Node.visitInReverse(block: (SwingModifier.Node) -> Boolean): Boolean {
    if (!isAttached) return true
    val delegatesCompleted =
        this !is DelegatingNode<*> ||
            buildList { forEachImmediateDelegate { add(it) } }.asReversed().all { it.visitInReverse(block) }
    return delegatesCompleted && block(this)
}
