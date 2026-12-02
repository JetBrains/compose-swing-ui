// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.checkLayoutDeclaration
import java.awt.Component

/**
 * Whether [node] can keep [held] for [next], the declaration the modifier being applied declares in its place; see
 * [SwingModifier.NodeElement.reuse].
 */
internal fun SwingNodeHolder<*>.keeps(
    node: SwingModifier.Node,
    held: SwingModifier.Element,
    next: SwingModifier.Element,
): Boolean {
    if (held.javaClass !== next.javaClass) return false
    val kept =
        if (held is SwingModifier.NodeElement<*, *>) {
            held.reuses(node, next as SwingModifier.NodeElement<*, *>)
        } else {
            held == next
        }
    if (kept) infoOf(node, next)
    return kept
}

/** Pushes [element] onto [node] and reports whether the update automatically invalidates its consumer. */
internal fun SwingNodeHolder<*>.pushElement(
    node: SwingModifier.Node,
    element: SwingModifier.Element,
): Boolean =
    if (element is SwingModifier.NodeElement<*, *>) {
        checkedTarget(element, component)
        element.pushTo(node)
    } else {
        val layout = element as ParentLayoutNodeElement<*>
        layout.pushTo(node)
        checkLayoutDeclaration(node as ParentLayoutNode, layout)
        node.shouldAutoInvalidate
    }

// As androidx NodeChain.updateUnsafe: the node at an entry was created by an element of the same class.
@Suppress("UNCHECKED_CAST")
private fun <T : Component, N : SwingModifier.ComponentNode<T>> SwingModifier.NodeElement<T, N>.pushTo(
    node: SwingModifier.Node,
): Boolean = updateAndInvalidate(node as N)

// The node at an entry was created by an element of the same class.
@Suppress("UNCHECKED_CAST")
private fun <T : Component, N : SwingModifier.ComponentNode<T>> SwingModifier.NodeElement<T, N>.reuses(
    node: SwingModifier.Node,
    next: SwingModifier.NodeElement<*, *>,
): Boolean = reuse(node as N, next)

// As androidx NodeChain.updateUnsafe: the node at an entry was created by an element of the same class.
@Suppress("UNCHECKED_CAST")
private fun <N : ParentLayoutNode> ParentLayoutNodeElement<N>.pushTo(node: SwingModifier.Node) = update(node as N)
