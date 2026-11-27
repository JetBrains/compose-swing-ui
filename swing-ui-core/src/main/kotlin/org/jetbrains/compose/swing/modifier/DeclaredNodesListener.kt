// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.style.StyleNode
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
     * after a composition-local refresh that rewrote such a node, or after a layout node the component's style
     * declares attached, detached or was written; an empty list when none is declared. Every node handed over is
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
    val batch = owner?.updateBatch
    val declaring = if (batch != null && batch.diffingState === state) batch.diffingRecords else null
    (declaring ?: state.records)?.fastForEach { record ->
        if (record == null || !record.isAttached) return@fastForEach
        if (includeEntering || record.isStandingFor(null, null)) {
            val node = record.node
            if (record.key == null) block(node)
            if (node is StyleNode) node.layoutNodes.fastForEach(block)
        }
    }
}

/**
 * Notifies a [DeclaredNodesListener] component after a pass in which [chainChanged] is true.
 * Includes the layout nodes declared by the component's style. Sends an empty list only when [handedNodes]
 * is true, meaning the previous notification included nodes.
 */
internal fun SwingNodeHolder<*>.notifyDeclaredNodes(
    chainChanged: Boolean,
    handedNodes: Boolean,
) {
    val state = modifierState
    val listener = component as? DeclaredNodesListener
    if (state == null || listener == null || !chainChanged) return
    val nodes = ArrayList<SwingModifier.Node>()
    visitDeclaredNodes { nodes += it }
    if (nodes.isNotEmpty() || handedNodes) {
        state.handedNodes = nodes.isNotEmpty()
        runReportingUncaught { listener.onDeclaredNodesChanged(this, nodes) }
    }
}

/**
 * Hands a [DeclaredNodesListener] component the nodes its modifier declares, after the layout nodes its style
 * declares detached; an empty list where none is declared. Inside a modifier pass of this holder, the pass hands them
 * over as it ends, so a pass that also changes the modifier's nodes hands them once.
 */
internal fun SwingNodeHolder<*>.handDeclaredNodes() {
    val listener = component as? DeclaredNodesListener ?: return
    val state = modifierState
    if (state != null && owner?.updateBatch?.diffingState === state) return
    val nodes = ArrayList<SwingModifier.Node>()
    visitDeclaredNodes { nodes += it }
    runReportingUncaught { listener.onDeclaredNodesChanged(this, nodes) }
}
