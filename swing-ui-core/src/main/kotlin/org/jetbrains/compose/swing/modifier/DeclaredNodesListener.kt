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
     * Receives [componentNode] and the nodes [SwingModifier.Node.visitDeclaredNodes] visits on the event
     * dispatch thread, after a modifier pass in which one of them attached, detached, changed place, or was
     * written with a new element whose node [automatically invalidates][SwingModifier.Node.shouldAutoInvalidate],
     * after a composition-local refresh that rewrote such a node, or after a layout node the component's style
     * declares attached, detached or was written. A resolution that receives a property contribution or restores a
     * property also notifies after the slot writes, even when resolution throws. Every node handed over is attached.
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
    modifierState?.records?.visitAttachedRecords { block(it.node) }
}

internal fun NodeRecords.visitAttachedRecords(
    parent: SwingModifier.Node? = null,
    block: (NodeRecord<*, *>) -> Unit,
) {
    fastForEach {
        if (it.declaringNode === parent && it.isAttached) {
            block(it)
            if (it.node is StyleNode) visitAttachedRecords(it.node, block)
        }
    }
}

/**
 * Notifies the component after a property update that changed the declared nodes. Sends an empty list when the
 * previous notification included nodes.
 */
internal fun SwingNodeHolder<*>.notifyDeclaredNodes() {
    val state = modifierState ?: return
    val listener = component as? DeclaredNodesListener ?: return
    val nodes = ArrayList<SwingModifier.Node>()
    visitDeclaredNodes { nodes += it }
    if (nodes.isNotEmpty() || state.propertyUpdates.handedNodes) {
        state.propertyUpdates.handedNodes = nodes.isNotEmpty()
        runReportingUncaught { listener.onDeclaredNodesChanged(this, nodes) }
    }
}

/**
 * Hands a [DeclaredNodesListener] component the nodes its modifier declares, after the layout nodes its style
 * declares detached; an empty list where none is declared. Inside a modifier pass of this holder, the pass hands them
 * over as it ends, so a pass that also changes the modifier's nodes hands them once.
 */
internal fun SwingNodeHolder<*>.handDeclaredNodes() {
    val state = modifierState ?: return
    if (state.propertyUpdates.running) {
        state.propertyUpdates.markDeclaredNodesChanged()
    } else if (owner?.updateBatch?.diffingState !== state) {
        notifyDeclaredNodes()
    }
}
