// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("SwingModifierKt")

package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.runReportingUncaught

/**
 * A component that is handed the modifier nodes it carries, in the order its modifier declares them - what a
 * component that paints or lays out through its nodes implements.
 */
public interface DeclaredNodesListener {
    /**
     * Receives [componentNode] and the nodes [SwingModifier.Node.visitDeclaredNodes] visits on the event
     * dispatch thread after a node attaches, detaches, changes position or is updated and
     * [automatically invalidates][SwingModifier.Node.shouldAutoInvalidate]. A local provider change also hands over
     * paint consumers that opt into automatic invalidation.
     * Every node passed over is attached.
     *
     * A throw is reported to the thread's uncaught-exception handler, as if this had returned.
     *
     * @param componentNode the node of the component whose modifier declares [nodes].
     * @param nodes the attached nodes, in declaration order.
     */
    public fun onDeclaredNodesChanged(
        componentNode: SwingComponentNode<*>,
        nodes: List<SwingModifier.Node>,
    )
}

/**
 * Visits the nodes [SwingModifier.Node.visitDeclaredNodes] visits, for this holder's modifier.
 *
 * @param block receives each visited node.
 */
internal fun SwingNodeHolder<*>.visitDeclaredNodes(block: (SwingModifier.Node) -> Unit) {
    modifierState?.visitAttachedNodes(block)
}

internal fun SwingModifierState.visitAttachedNodes(block: (SwingModifier.Node) -> Unit) {
    current.forEachNode { _, node -> node.visitInPlace(block) }
}

/**
 * Notifies the component of the nodes its modifier declares. Sends an empty list when [hadNodes], the previous
 * notification included nodes.
 */
internal fun SwingNodeHolder<*>.notifyDeclaredNodes(hadNodes: Boolean) {
    val listener = component as? DeclaredNodesListener ?: return
    val nodes = ArrayList<SwingModifier.Node>()
    visitDeclaredNodes { nodes += it }
    if (nodes.isNotEmpty() || hadNodes) {
        runReportingUncaught { listener.onDeclaredNodesChanged(this, nodes) }
    }
}

/**
 * Marks the declared nodes changed in the property update of this holder that is running, which hands them over as it
 * ends. Outside one, hands them over now.
 */
internal fun SwingNodeHolder<*>.markDeclaredNodesChanged() {
    val state = modifierState ?: return
    if (owner?.updateBatch?.markDeclaredNodesChanged(state) != true) notifyDeclaredNodes(state.hasAttachedNodes)
}

/**
 * Gives this component's declared nodes to its declared-nodes listener again: at once outside a property update,
 * and where the update ends inside one. Does nothing while this node is not attached.
 */
public fun SwingModifier.Node.invalidateDeclaredNodes() {
    checkEventDispatchThread()
    holder?.markDeclaredNodesChanged()
}
