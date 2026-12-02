// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.core.watchRestore
import org.jetbrains.compose.swing.core.watchWrite
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.checkLayoutDeclaration
import org.jetbrains.compose.swing.node.parentReads
import org.jetbrains.compose.swing.node.runAttachLifecycle
import org.jetbrains.compose.swing.node.runDetachLifecycle

/** Runs the detach callback of [node] while its target is injected; see [runDetachLifecycle]. */
internal fun SwingNodeHolder<*>.runDetachLifecycleWatched(
    node: SwingModifier.Node,
    reportingCallbackFailure: Boolean,
) {
    val info = owner?.takeIf { it.diagnostics != null }?.nodeInfos?.get(node)
    if (info == null) {
        node.runDetachLifecycle(reportingCallbackFailure)
    } else {
        owner?.diagnostics.watchRestore(info) { node.runDetachLifecycle(reportingCallbackFailure) }
    }
}

/**
 * Detaches [node] after its attachment callback threw, even when its detach callback fails; a throw from the
 * callback propagates.
 */
private fun SwingNodeHolder<*>.detachFailedAttach(node: SwingModifier.Node) {
    runEveryStep(
        { runEveryStep({ runDetachLifecycleWatched(node, reportingCallbackFailure = true) }, node::detach) },
        { if (node is ParentLayoutNode) declaration.withdrawLayoutNodes()?.revalidate() },
    )
}

/**
 * Creates the node of [element] and marks it attached in this holder, without running its `onAttach`.
 *
 * @param element the declaration the new node carries, an implicit one already replaced by its element.
 */
internal fun SwingNodeHolder<*>.createNode(element: SwingModifier.Element): SwingModifier.Node =
    when (element) {
        is SwingModifier.NodeElement<*, *> -> {
            checkedTarget(element, component)
            element.create().also { it.attach(this) }
        }

        else -> {
            val layout = element as ParentLayoutNodeElement<*>
            val node = layout.create()
            check(node.parent == null) { "A delegate cannot be attached as a modifier node" }
            checkLayoutDeclaration(node, layout)
            node.attach(this)
            node
        }
    }

/**
 * Checks the component of this holder with [checkedTarget] where [element] is a component element, then marks [node]
 * attached again, without running its `onAttach`.
 */
internal fun SwingNodeHolder<*>.reattach(
    element: SwingModifier.Element,
    node: SwingModifier.Node,
) {
    if (element is SwingModifier.NodeElement<*, *>) checkedTarget(element, component)
    node.attach(this)
}

/**
 * Runs the node's [SwingModifier.Node.onAttach], then pushes [element] onto it: the first install. A node whose
 * `onAttach` throws leaves [state], is detached - its `onDetach` runs, its `coroutineScope` cancels, and its
 * observed reads clear - and the failure propagates. A node whose `onAttach` succeeded and whose first `update`
 * then throws stays installed instead, for the next modifier update to hand the same node its declaration again.
 *
 * @param state the modifier state the node belongs to.
 * @param element the declaration the node carries, an implicit one already replaced by its element.
 * @param node the node, already marked attached.
 */
internal fun SwingNodeHolder<*>.attachNode(
    state: SwingModifierState,
    element: SwingModifier.Element,
    node: SwingModifier.Node,
): ModifierChanges {
    var invalidates = false
    writing(node, element) {
        val failure = collectFailure(null) { node.runAttachLifecycle() }
        if (failure != null) {
            state.removeNodes { it === node }
            collectFailure(failure) { detachFailedAttach(node) }
            throw failure
        }
        invalidates = pushElement(node, element)
        node.visitInPlace { it.markPropertyChange() }
    }
    val added =
        if (node is ParentLayoutNode) {
            ModifierChanges.ParentLayoutNodesAddedOrRemoved
        } else {
            ModifierChanges.NodesAddedOrRemoved
        }
    return added + updateChanges(node, invalidates)
}

/** Pushes [element] onto [node], which carried an element of the same class before, and reports what that changes. */
internal fun SwingNodeHolder<*>.updateNode(
    node: SwingModifier.Node,
    element: SwingModifier.Element,
): ModifierChanges {
    var invalidates = false
    writing(node, element) { invalidates = pushElement(node, element) }
    node.visitInPlace { it.markPropertyChange() }
    return updateChanges(node, invalidates)
}

private fun SwingNodeHolder<*>.updateChanges(
    node: SwingModifier.Node,
    invalidates: Boolean,
): ModifierChanges {
    val listener = if (invalidates) ModifierChanges.ListenerNeedsUpdatedNodes else ModifierChanges.None
    return if (node is ParentLayoutNode && declaration.parentReads(node)) {
        listener + ModifierChanges.ParentLayoutUpdated
    } else {
        listener
    }
}

/** Runs [write], which writes [element] onto [node], as a declaration the composition's diagnostics watch. */
private inline fun SwingNodeHolder<*>.writing(
    node: SwingModifier.Node,
    element: SwingModifier.Element,
    crossinline write: () -> Unit,
) {
    val info = infoOf(node, element)
    if (info == null) write() else owner?.diagnostics.watchWrite(info) { write() }
}

/** The identity diagnostics report [node] under, naming [element]; `null` where no diagnostics watch the node. */
internal fun SwingNodeHolder<*>.infoOf(
    node: SwingModifier.Node,
    element: SwingModifier.Element,
): NodeInfo? {
    val owner = owner?.takeIf { it.diagnostics != null }
    if (owner == null || node !is SwingModifier.ComponentNode<*> || node is PropertyModifierNode) return null
    val infos = owner.nodeInfos
    return infos[node]?.also { it.modifier = element } ?: NodeInfo(component, element).also { infos[node] = it }
}
