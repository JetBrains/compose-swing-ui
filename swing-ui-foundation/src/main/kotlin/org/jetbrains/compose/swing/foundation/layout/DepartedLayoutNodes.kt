// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Container

/**
 * Drops the nodes of this child's chain that have left since it was declared, and tells whether it held any. Core
 * declares a node's departure to its container once the modifier pass ends, and a node written before then can lay
 * the container out, which must not reach a node that has left.
 */
internal fun ChildMeasurable.withdrawDetachedNodes(): Boolean {
    var holdsDetached = false
    var measurable = chain
    while (measurable is LayoutModifierMeasurable) {
        if (measurable.hasLeft) holdsDetached = true
        measurable = measurable.measurable
    }
    if (!holdsDetached) return false
    val kept = ArrayList<LayoutModifierNode>()
    measurable = chain
    while (measurable is LayoutModifierMeasurable) {
        val node = measurable.modifier
        if (measurable.hasLeft) {
            if (node.child === this) node.child = null
        } else {
            kept.add(node)
        }
        measurable = measurable.measurable
    }
    chain = chainOf(kept, this)
    owner.owner.intrinsics.invalidate()
    owner.measured = null
    owner.owner.lastPlaced = null
    return true
}

/** The first entry in [nodes] is the outermost modifier. Every entry must be a [LayoutModifierNode]. */
internal fun chainOf(
    nodes: List<ParentLayoutElement>,
    child: ChildMeasurable,
): Measurable? {
    if (nodes.isEmpty()) return null
    var outer: Measurable = UnmodifiedChildMeasurable(child)
    nodes.fastForEachReversed { node ->
        check(node is LayoutModifierNode)
        outer = LayoutModifierMeasurable(node, outer, child)
    }
    return outer
}

/** Drops the departed nodes from the chain of every child of this container, and tells whether any child held one. */
internal fun ChildMeasurables.withdrawDetachedNodes(): Boolean {
    var withdrawn = false
    panel.stackingOrder.order.fastForEach { if (find(it)?.withdrawDetachedNodes() == true) withdrawn = true }
    return withdrawn
}

/** Whether a placement the container made may be replayed: no child it was made over has dropped a node since. */
internal fun ChildMeasurables.replaysPlacement(parent: Container): Boolean =
    !withdrawDetachedNodes() && isPlacingAgain && parent.isValid
