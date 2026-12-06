// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import org.jetbrains.compose.swing.layout.LayoutNodeDepartureListener
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Dimension

/**
 * Drops the nodes of this child's chain that have left since it was declared, and tells whether it held any. Core
 * declares a node's departure to its container once the modifier pass ends, and a node written before then can lay
 * the container out, which must not reach a node that has left.
 */
internal fun ChildMeasurable.withdrawDetachedNodes(): Boolean {
    if (departure == null) return false
    var holdsDetached = false
    var measurable = chain
    while (measurable is LayoutModifierMeasurable) {
        if (measurable.hasLeft) holdsDetached = true
        measurable = measurable.measurable
    }
    return if (holdsDetached) {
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
        releaseDepartureListeners()
        chain = chainOf(kept, this)
        owner.owner.intrinsics.invalidate()
        owner.measured = null
        owner.owner.lastPlaced = null
        true
    } else {
        false
    }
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

/** The chain being discarded must still be this child's current chain when the listeners are released. */
internal fun ChildMeasurable.releaseDepartureListeners() {
    var measurable = chain
    while (measurable is LayoutModifierMeasurable) {
        measurable.unwatch(measurable.modifier)
        measurable = measurable.measurable
    }
}

/** Drops the departed nodes from the chain of every child of this container, and tells whether any child held one. */
internal fun ChildMeasurables.withdrawDepartedLayoutNodes(): Boolean {
    var withdrawn = false
    panel.stackingOrder.order.fastForEach { if (find(it)?.withdrawDetachedNodes() == true) withdrawn = true }
    return withdrawn
}

/** Runs [action] on each layout modifier node this child is measured through, outermost first. */
internal inline fun ChildMeasurable.forEachLayoutNode(action: (LayoutModifierNode) -> Unit) {
    var measurable = outerMeasurable
    while (measurable is LayoutModifierMeasurable) {
        action(measurable.modifier)
        measurable = measurable.measurable
    }
}

/** Tracks subsequent departure notifications while the first departure is pending. */
internal class PendingDeparture {
    internal var version = 0
}

/** One layout modifier of a child, measuring through [measurable]. */
internal class LayoutModifierMeasurable(
    val modifier: LayoutModifierNode,
    val measurable: Measurable,
    private val placement: ChildMeasurable,
) : LayoutNodeDepartureListener(),
    PreferencesMeasurable {
    private val attachedWhenDeclared = modifier.isAttached

    init {
        if (attachedWhenDeclared) watch(modifier)
    }

    override fun onDeparture() {
        val pending = placement.departure
        if (pending == null) {
            placement.departure = PendingDeparture()
        } else {
            pending.version++
        }
    }

    /** Whether [modifier] was attached when this child declared it, and is not now. */
    val hasLeft: Boolean get() = attachedWhenDeclared && !modifier.isAttached

    override val parentData: Any? get() = measurable.parentData

    override fun measure(constraints: Constraints): Placeable =
        LayoutModifierPlaceable(
            modifier,
            with(PolicyMeasureScope) { with(modifier) { measure(measurable, constraints) } },
            constraints,
            placement.owner.panel.componentOrientation.isLeftToRight,
            placement,
        )

    override fun measureWithStockChildSizing(
        constraints: Constraints,
        maySizeStockChildren: Boolean,
    ): Placeable =
        LayoutModifierPlaceable(
            modifier,
            with(PolicyMeasureScope) {
                with(modifier) { measure(OfferedMinWidthMeasurable(measurable, maySizeStockChildren), constraints) }
            },
            constraints,
            placement.owner.panel.componentOrientation.isLeftToRight,
            placement,
        )

    override fun intrinsicHeightUnder(
        intrinsicSize: IntrinsicSize,
        minWidth: Int,
        maxWidth: Int,
        maySizeStockChildren: Boolean,
    ): Int {
        val offered = OfferedMinWidthMeasurable(measurable, maySizeStockChildren, minWidth.coerceAtMost(maxWidth))
        return with(widthOfferScope(minWidth.coerceAtMost(maxWidth))) {
            with(modifier) {
                if (intrinsicSize == IntrinsicSize.Min) {
                    minIntrinsicHeight(offered, maxWidth)
                } else {
                    maxIntrinsicHeight(offered, maxWidth)
                }
            }
        }
    }

    override fun intrinsicPlaceable(
        width: Int,
        height: Int,
        maySizeStockChildren: Boolean,
    ): Placeable? =
        with(PolicyMeasureScope) {
            with(modifier) {
                intrinsicPlaceable(OfferedMinWidthMeasurable(measurable, maySizeStockChildren), width, height)
            }
        }

    override fun minIntrinsicWidth(height: Int): Int =
        with(PolicyMeasureScope) { with(modifier) { minIntrinsicWidth(measurable, height) } }

    override fun maxIntrinsicWidth(height: Int): Int =
        with(PolicyMeasureScope) { with(modifier) { maxIntrinsicWidth(measurable, height) } }

    override fun minIntrinsicHeight(width: Int): Int =
        with(PolicyMeasureScope) { with(modifier) { minIntrinsicHeight(measurable, width) } }

    override fun maxIntrinsicHeight(width: Int): Int =
        with(PolicyMeasureScope) { with(modifier) { maxIntrinsicHeight(measurable, width) } }

    override fun intrinsicPlaceable(
        width: Int,
        height: Int,
    ): Placeable? = with(PolicyMeasureScope) { with(modifier) { intrinsicPlaceable(measurable, width, height) } }

    override fun maximumSize(): Dimension? = measurable.maximumSize()
}
