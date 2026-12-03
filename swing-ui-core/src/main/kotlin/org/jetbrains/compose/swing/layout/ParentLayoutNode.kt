// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.layout

import org.jetbrains.compose.swing.core.checkEventDispatchThread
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

    /**
     * The declaration contributed while this node is attached as a delegate.
     * Defaults to this node, which is retained by position. A delegate that
     * publishes a plain element returns that element with its own key and
     * additivity. The node's parent protocol and inheritability agree with it.
     */
    public open val parentLayoutElement: ParentLayoutElement get() = this
}

/**
 * Makes the measuring parent read this node again, where it reads it. Does nothing while this node is not attached.
 */
public fun ParentLayoutNode.invalidateParentLayout() {
    checkEventDispatchThread()
    holder?.declaration?.delegated?.updated(this)
}
