// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import java.awt.Component
import java.awt.Container
import java.awt.Dimension

/**
 * Sizes this component to [size] and lays its whole subtree out synchronously, so every descendant
 * carries real bounds without anything being realized or shown.
 *
 * A menu's items are laid out too, in the popup that holds them - which is not in any container's
 * component array, and is therefore sized here to the size it takes when it is shown.
 *
 * [java.awt.Container.validate] cannot do this off-screen: it short-circuits on a container with no
 * native peer and assigns no child bounds, and the pass a `revalidate()` schedules is left to the
 * repaint manager, which may never run it. Each container is therefore laid out top-down - sized by
 * its parent's layout before it lays out its own children.
 *
 * Must be called on the Event Dispatch Thread.
 *
 * @param size the size this component is laid out at.
 */
internal fun Component.layoutOffscreen(size: Dimension) {
    this.size = size
    layoutSubtree(this)
}

/**
 * Lays out the parts of this tree that no container lays out: a menu's popup, which [childComponents]
 * reaches and which Swing sizes only when the menu is shown. Everything a parent does place keeps the
 * bounds that layout gave it.
 *
 * A tree standing in a real window is laid out by that window, and a window never reaches a popup. That
 * leaves such a tree comparable against a reference that [layoutOffscreen] laid out, which sizes a
 * popup itself.
 *
 * Must be called on the Event Dispatch Thread.
 */
internal fun Component.layoutUnplacedSubtrees() {
    for (child in childComponents()) {
        if (child.parent !== this) {
            child.size = child.preferredSize
            layoutSubtree(child)
        } else {
            child.layoutUnplacedSubtrees()
        }
    }
}

/**
 * Lays [component] out, then each of its children, so a child is sized before it lays out its own.
 *
 * A menu's items are reached the way the tree walk reaches them, through [childComponents]. The popup
 * holding them is not in any container's component array, so no parent's layout ever sizes it: it is
 * given its own preferred size here, which is the size it takes when it is shown.
 */
@Suppress("SynchronousRecursiveValidation") // an undisplayable test tree has no peer, so validate() cannot lay it out
private fun layoutSubtree(component: Component) {
    if (component !is Container) return
    component.doLayout()
    for (child in component.childComponents()) {
        if (child.parent !== component) child.size = child.preferredSize
        layoutSubtree(child)
    }
}

/**
 * Suspends until everything already queued on the event dispatch thread has been dispatched.
 *
 * Sizing a component tells its listeners through an event the toolkit posts, so a tree just laid out
 * carries its new bounds while nothing on it has been told of them yet. A component that places a child
 * of its own from that announcement rather than from a layout manager - the Aqua internal frame's
 * resize box, placed against its layered pane - is otherwise left where its previous size put it.
 *
 * [ComposeSwingTest.awaitEventsDelivered] is what delivers those announcements: it counts a queued
 * bounds notification as work still pending and dispatches the queue until none is left, so the
 * listeners run and the runnables they schedule are drained with them.
 */
internal suspend fun ComposeSwingTest.deliverQueuedEvents(): Unit = awaitEventsDelivered()
