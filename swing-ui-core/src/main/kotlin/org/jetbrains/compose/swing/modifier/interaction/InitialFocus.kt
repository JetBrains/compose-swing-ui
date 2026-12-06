// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("InteractionModifierKt")

package org.jetbrains.compose.swing.modifier.interaction

import org.jetbrains.compose.swing.modifier.SwingModifier
import java.awt.Component
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener

/**
 * Declares that this component takes keyboard focus when its window first shows it - the field a form
 * or a dialog opens on.
 *
 * Focus is taken once, as soon as the component is on screen, and never again: a later re-show does not
 * pull the keyboard back from wherever the user has moved it. Where [focusTraversalIndex] and
 * [orderedFocusTraversal] decide the order Tab walks, this decides only where that walk starts.
 *
 * Declaring it on two components of one window is a contradiction the modifier does not resolve: the
 * one realized last takes the focus.
 *
 * @see java.awt.Component.requestFocusInWindow
 */
public fun SwingModifier.initialFocus(): SwingModifier = this then InitialFocusElement

private object InitialFocusElement : SwingModifier.NodeElement<Component, InitialFocusElement.Node>() {
    override val name: String get() = "initialFocus"
    override val targetType: Class<Component> get() = Component::class.java
    override val additive: Boolean get() = true

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node()

    override fun update(node: Node): Unit = Unit

    // The declaration carries nothing, so the sole instance is the only element equal to it.
    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)

    class Node :
        SwingModifier.ComponentNode<Component>(),
        HierarchyListener {
        // Set once focus is requested.
        private var requested = false

        override fun onAttach() {
            if (requested) return
            if (component.isShowing) {
                takeFocus()
            } else {
                component.addHierarchyListener(this)
            }
        }

        override fun onDetach() {
            component.removeHierarchyListener(this)
        }

        override fun hierarchyChanged(event: HierarchyEvent) {
            // A showing change also reports a hide, so the component decides which report this was.
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && component.isShowing) {
                component.removeHierarchyListener(this)
                takeFocus()
            }
        }

        private fun takeFocus() {
            requested = true
            component.requestFocusInWindow()
        }
    }
}
