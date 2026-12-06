// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.layout

import org.jetbrains.compose.swing.annotations.InternalSwingUiApi
import org.jetbrains.compose.swing.modifier.SwingModifier
import java.awt.Component

/**
 * A [ParentLayoutElement] backed by a stateful [ParentLayoutNode] rather than a plain value, mirroring
 * `androidx.compose.ui.node.ModifierNodeElement`.
 *
 * [create] runs once, the first time this declaration's slot is filled. [update] runs whenever a later
 * declaration replaces one this element's own [equals] finds unequal, with the node already attached.
 */
public abstract class ParentLayoutNodeElement<N : ParentLayoutNode> : ParentLayoutElement {
    /** Builds the node this declaration's slot holds for as long as an element of this type fills it. */
    public abstract fun create(): N

    /** Brings [node] up to date with this declaration. */
    public abstract fun update(node: N)

    abstract override fun equals(other: Any?): Boolean

    abstract override fun hashCode(): Int
}

/**
 * The stateful side of a [ParentLayoutNodeElement]: kept for as long as an element of its slot's type
 * stands, carrying state a plain declaration cannot.
 *
 * Implements [ParentLayoutElement] itself, because a diffed slot's node - not the throwaway element that
 * last updated it - is what a measuring parent reads from then on. A concrete subclass declares its
 * [parentProtocol] and [inheritable], the same ones its element declares; creating or updating the node fails
 * otherwise.
 */
public abstract class ParentLayoutNode :
    SwingModifier.Node(),
    ParentLayoutElement {
    /** The component whose modifier declares this node. Reading it while the node is not attached fails. */
    public val component: Component get() = checkNotNull(holder) { "Node is not attached" }.component

    internal var departureListeners: LayoutNodeDepartureListener? = null

    final override val affectsLayout: Boolean get() = true

    final override fun markDeparture() {
        var listener = departureListeners
        while (listener != null) {
            listener.markPending()
            listener = listener.next
        }
    }
}

/** Marks a retained measuring declaration when a node it still holds departs. */
@InternalSwingUiApi
public abstract class LayoutNodeDepartureListener {
    internal var next: LayoutNodeDepartureListener? = null

    /** Marks the declaration pending without running layout or user code. */
    protected abstract fun onDeparture()

    internal fun markPending(): Unit = onDeparture()

    /** Watches [node] for as long as this listener's declaration retains it. */
    public fun watch(node: ParentLayoutNode) {
        next = node.departureListeners
        node.departureListeners = this
    }

    /** Stops watching [node] when this listener's declaration gives it up. */
    public fun unwatch(node: ParentLayoutNode) {
        var previous: LayoutNodeDepartureListener? = null
        var current = node.departureListeners
        while (current != null) {
            if (current === this) {
                if (previous == null) node.departureListeners = next else previous.next = next
                next = null
                return
            }
            previous = current
            current = current.next
        }
    }
}
