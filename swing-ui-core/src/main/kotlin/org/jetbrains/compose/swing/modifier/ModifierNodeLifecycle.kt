// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.ImplicitDeclaration
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.implicitDeclarations
import org.jetbrains.compose.swing.node.runDetachLifecycle
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn

/** The declaration an entry of [CurrentEntries] asks its node to carry out: an implicit one stands for its element. */
@Suppress("SwingModifierFactoryExtensionFunction") // A lookup of an element this declaration holds; it builds nothing.
internal val SwingModifier.Element.declaredElement: SwingModifier.Element
    get() = if (this is ImplicitDeclaration) key.element else this

/** Whether any node of the table is attached. */
internal fun CurrentEntries.anyAttached(): Boolean {
    var attached = false
    forEachNode { _, node -> if (node.isAttached) attached = true }
    return attached
}

/** The nodes in reverse declaration order. */
internal fun SwingModifierState.nodesInUnwindOrder(): List<SwingModifier.Node> {
    val nodes = ArrayList<SwingModifier.Node>(current.size)
    current.forEachNodeReversed { _, node -> nodes.add(node) }
    return nodes
}

/**
 * Detaches every node of the modifier from its composition, in [nodesInUnwindOrder]:
 * the nodes run [SwingModifier.Node.onDetach] as [detachAll] does, and only then is any node marked detached. Every
 * entry keeps its node, for [attachNodes] to attach the same nodes again.
 *
 * @param holder the component whose property slots are restored.
 */
internal fun SwingModifierState.detachNodes(holder: SwingNodeHolder<*>) {
    updateProperties(holder, settleLayout = {}) { nodesInUnwindOrder().detachAll(holder) }
}

/** Marks the retained nodes attached, then runs their attachment callbacks in declaration order. */
internal fun SwingModifierState.attachNodes(holder: SwingNodeHolder<*>) {
    updateProperties(holder) {
        discardUnavailableImplicitNodes(holder)
        val retained = ArrayList<SwingModifier.Node>(current.size)
        current.forEachNode { _, node -> retained.add(node) }
        val batch = holder.owner?.updateBatch
        val previousState = batch?.diffingState
        batch?.diffingState = this
        var started = 0
        val failure =
            try {
                val attachFailure =
                    collectFailure(null) {
                        retained.fastForEach { it.attach(holder) }
                        retained.fastForEach { node ->
                            started++
                            holder.attachNode(this, checkNotNull(current.elementOf(node)).declaredElement, node)
                        }
                    }
                detachOrphaned(retained, started, attachFailure)
            } finally {
                batch?.diffingState = previousState
            }
        failure?.let { throw it }
    }
}

/** Removes the nodes of implicit declarations whose provider is gone, which the component's new ancestors name. */
private fun SwingModifierState.discardUnavailableImplicitNodes(holder: SwingNodeHolder<*>) {
    var hasImplicit = false
    current.forEachNode { element, _ -> if (element is ImplicitDeclaration) hasImplicit = true }
    if (!hasImplicit) return
    val elements = ArrayList<SwingModifier.Element>(current.size)
    repeat(current.size) { elements.add(current.elementAt(it)) }
    val inherited = holder.implicitDeclarations(elements)
    removeNodes { node ->
        val element = current.elementOf(node)
        val unavailable = element is ImplicitDeclaration && inherited.none { it.key === element.key }
        if (unavailable) node.detachReportingCallbackFailure()
        unavailable
    }
}

/** Releases nodes whose attachment callback never ran and unwinds any delegates that started. */
internal fun SwingModifierState.detachOrphaned(
    nodes: List<SwingModifier.Node>,
    started: Int,
    failure: Throwable?,
): Throwable? {
    var first = failure
    nodes.fastForEachIn(started until nodes.size) { node ->
        first =
            collectFailure(first) {
                removeNodes { it === node }
                node.detachWithLifecycle()
            }
    }
    return first
}

/** Runs this node's detach callback and detaches it; a throw from the callback propagates after the node detached. */
internal fun SwingModifier.Node.detachWithLifecycle() {
    if (!isAttached) return
    runEveryStep({ runDetachLifecycle(reportingCallbackFailure = false) }, { if (isAttached) detach() })
}

/** As [detachWithLifecycle], but a throw from the detach callback is reported instead of propagating. */
internal fun SwingModifier.Node.detachReportingCallbackFailure() {
    if (!isAttached) return
    runEveryStep({ runDetachLifecycle(reportingCallbackFailure = true) }, { if (isAttached) detach() })
}

/**
 * Runs each node's [SwingModifier.Node.onDetach] in order, and only then marks the nodes detached. A step that
 * fails does not stop the others: every lifecycle step is attempted and every node is marked detached, and the
 * first failure propagates with the later ones suppressed on it. A failed library check before a node's callback
 * prevents that callback from running.
 *
 * @param holder the component the nodes are attached to.
 */
internal fun List<SwingModifier.Node>.detachAll(holder: SwingNodeHolder<*>) {
    var first: Throwable? = null
    fastForEach { node ->
        first = collectFailure(first) { holder.runDetachLifecycleWatched(node, reportingCallbackFailure = true) }
    }
    fastForEach { node -> first = collectFailure(first) { node.detach() } }
    first?.let { throw it }
}

/** Takes every component node apart and drops it, in [nodesInUnwindOrder]; the parent-layout nodes stay. */
internal fun SwingNodeHolder<*>.unwindComponentNodes(state: SwingModifierState): Boolean {
    val unwinding = state.nodesInUnwindOrder().filterIsInstance<SwingModifier.ComponentNode<*>>()
    try {
        unwinding.detachAll(this)
    } finally {
        state.removeNodes { it is SwingModifier.ComponentNode<*> }
    }
    return unwinding.isNotEmpty()
}

/** Whether this node carries layout the parent reads, itself or through a delegate. */
internal fun SwingModifier.Node.isLayoutSource(): Boolean = this is ParentLayoutNode || this is DelegatingNode<*>
