// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.util.fastForEach

/**
 * A component that is handed the modifier nodes it carries, in the order its modifier declares them - what a
 * component that paints or lays out through its nodes implements.
 */
public interface DeclaredNodesListener {
    /**
     * Receives [componentNode] and its additive component nodes and layout nodes on the event dispatch thread,
     * after a modifier pass in which one of them attached, detached, changed place, or was
     * written with a new element whose node [automatically invalidates][SwingModifier.Node.shouldAutoInvalidate],
     * or after a composition-local refresh that rewrote such a node. Delegates are handed over at their
     * delegator's position. The list is empty when there are no declared nodes. Every node handed over is
     * attached. If a replacement fails after nodes depart, the listener receives the nodes that are still declared.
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
 * @param includeLifecycleNodes whether a lifecycle callback also sees attached additive nodes that do not stand.
 * @param block receives each visited node.
 */
internal fun SwingNodeHolder<*>.visitDeclaredNodes(
    includeLifecycleNodes: Boolean = false,
    block: (SwingModifier.Node) -> Unit,
) {
    val state = modifierState ?: return
    val includeEntering = includeLifecycleNodes && state.inNodeLifecycleCallback
    state.records?.fastForEach { record ->
        val visible = record.key == null && (includeEntering || record.isStanding)
        if (record.isAttached && visible) block(record.node)
    }
}

/**
 * Notifies a [DeclaredNodesListener] component after a pass in which [chainChanged] is true.
 * An empty list clears a previous handoff or starts a fresh attachment.
 */
internal fun SwingNodeHolder<*>.notifyDeclaredNodes(
    chainChanged: Boolean,
    handedNodes: Boolean,
    initialAttachment: Boolean = false,
) {
    val state = modifierState
    val listener = component as? DeclaredNodesListener
    if (state == null || listener == null || !chainChanged) return
    val nodes = ArrayList<SwingModifier.Node>()
    visitDeclaredNodes { nodes += it }
    if (nodes.isNotEmpty() || handedNodes || initialAttachment) {
        state.handedNodes = nodes.isNotEmpty()
        runReportingUncaught { listener.onDeclaredNodesChanged(this, nodes) }
    }
}
