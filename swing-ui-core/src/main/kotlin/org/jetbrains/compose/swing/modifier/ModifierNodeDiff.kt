// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.DemandScope
import org.jetbrains.compose.swing.node.ImplicitDeclaration
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.invalidateDemandBelow
import org.jetbrains.compose.swing.node.providesImplicitElements
import org.jetbrains.compose.swing.util.fastAll
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastForEachIndexed

/** Removes departing nodes together and attaches new nodes in declaration order. */
internal fun SwingNodeHolder<*>.writeModifierNodes(elements: List<SwingModifier.Element>): ModifierChanges {
    val state = checkNotNull(modifierState)
    if (state.current.size == 0) return if (elements.isEmpty()) ModifierChanges.None else insertNodes(state, elements)
    return updateInPlace(state, elements) ?: ModifierNodeUpdate(this, state, elements).apply()
}

/**
 * Creates the nodes of [elements] for a table that holds none, marks them all attached, then attaches each
 * in order.
 */
private fun SwingNodeHolder<*>.insertNodes(
    state: SwingModifierState,
    elements: List<SwingModifier.Element>,
): ModifierChanges {
    val scope = DemandScope(this)
    val arriving = ArrayList<SwingModifier.Node>()
    var started = 0
    var changes = ModifierChanges.None
    val failure =
        collectFailure(null) {
            state.updateFrom(elements) { index ->
                val declaration = elements[index]
                val element = declaration.declaredElement
                if (element is SwingModifier.NodeElement<*, *> && !scope.resolve(declaration, element)) {
                    null
                } else {
                    createNode(element).also { arriving.add(it) }
                }
            }
            state.current.forEachNode { declaration, node ->
                started++
                changes += attachNode(state, declaration.declaredElement, node)
            }
        }
    state.detachOrphaned(arriving, started, failure)?.let { throw it }
    return changes
}

/**
 * Updates each node where it stands when [elements] pair with every entry of the table, each node is attached, and
 * each element still needs its node. Allocates nothing until an element changes. Answers `null`, having written
 * nothing, where the full update has work to do.
 */
private fun SwingNodeHolder<*>.updateInPlace(
    state: SwingModifierState,
    elements: List<SwingModifier.Element>,
): ModifierChanges? {
    val current = state.current
    val scope = DemandScope(this)
    var index = 0
    val stays =
        current.pairsWith(elements) &&
            elements.fastAll { declaration ->
                val element = declaration.declaredElement
                current.nodeAt(index++)?.isAttached == true &&
                    (element !is SwingModifier.NodeElement<*, *> || scope.resolve(declaration, element))
            }
    if (!stays) return null
    var changes = ModifierChanges.None
    var published = false
    elements.fastForEachIndexed { at, declaration ->
        val node = checkNotNull(current.nodeAt(at))
        if (retains(node, current.elementAt(at), declaration)) return@fastForEachIndexed
        if (!published) {
            state.updateFrom(elements) { current.nodeAt(it) }
            published = true
        }
        changes += updateNode(node, declaration.declaredElement)
    }
    return changes
}

private class ModifierNodeUpdate(
    private val holder: SwingNodeHolder<*>,
    private val state: SwingModifierState,
    private val elements: List<SwingModifier.Element>,
) {
    private val previous = state.current
    private val matched = matchModifierNodes(previous, elements)
    private val nodes = Array(elements.size) { index -> matched[index].takeIf { it >= 0 }?.let(previous::nodeAt) }
    private val demand = BooleanArray(elements.size) { true }
    private val departing = ArrayList<SwingModifier.Node>()
    private val arriving = ArrayList<SwingModifier.Node>()
    private var started = 0

    fun apply(): ModifierChanges {
        var changes = ModifierChanges.None
        val updateFailure =
            collectFailure(null) {
                collectDeparting()
                val scope = DemandScope(holder)
                val exitFailure =
                    collectFailure(null) {
                        resolveRetainedDemand(scope)
                        departWithoutDemand()
                    }
                changes += departureChanges()
                removeDepartures(exitFailure)?.let { throw it }
                markModifierNodes(scope)
                changes += installNodes()
                changes += applyNodes()
            }
        state.detachOrphaned(arriving, started, updateFailure)?.let { throw it }
        return changes
    }

    private fun collectDeparting() {
        val kept = BooleanArray(previous.size)
        matched.forEach { if (it >= 0) kept[it] = true }
        repeat(previous.size) { index -> if (!kept[index]) previous.nodeAt(index)?.let(departing::add) }
    }

    private fun applyNodes(): ModifierChanges {
        var changes = ModifierChanges.None
        elements.fastForEachIndexed { index, declaration ->
            val node = nodes[index] ?: return@fastForEachIndexed
            if (arriving.getOrNull(started) === node) {
                started++
                changes += holder.attachNode(state, declaration.declaredElement, node)
            } else {
                changes += updateRetained(index, node, declaration)
            }
        }
        return changes
    }

    private fun resolveRetainedDemand(scope: DemandScope) {
        elements.fastForEachIndexed { index, declaration ->
            if (nodes[index]?.isAttached == true) {
                val element = declaration.declaredElement
                if (element is SwingModifier.NodeElement<*, *>) demand[index] = scope.resolve(declaration, element)
            }
        }
    }

    private fun departWithoutDemand() {
        elements.fastForEachIndexed { index, _ ->
            if (demand[index]) return@fastForEachIndexed
            val node = nodes[index] as? SwingModifier.ComponentNode<*> ?: return@fastForEachIndexed
            if (!node.isAttached) return@fastForEachIndexed
            departing.add(node)
            nodes[index] = null
        }
    }

    private fun removeDepartures(previousFailure: Throwable?): Throwable? {
        if (departing.isEmpty()) return previousFailure
        val reversed = ArrayList<SwingModifier.Node>(departing.size)
        previous.forEachNodeReversed { _, node -> if (departing.fastAny { it === node }) reversed.add(node) }
        // A delegating node, a style among them, may carry layout nodes; a removed node is no longer there to ask.
        val withdrawsLayout = departing.fastAny { it is ParentLayoutNode || it is DelegatingNode<*> }
        var failure = collectFailure(previousFailure) { reversed.filter { it.isAttached }.detachAll(holder) }
        state.removeNodes { node -> departing.fastAny { it === node } }
        if (withdrawsLayout) {
            failure = collectFailure(failure) { holder.declaration.withdrawLayoutNodes()?.revalidate() }
        }
        return failure
    }

    private fun markModifierNodes(scope: DemandScope) {
        elements.fastForEachIndexed { index, declaration ->
            val element = declaration.declaredElement
            var node = nodes[index]
            if (element is SwingModifier.NodeElement<*, *>) {
                if (node?.isAttached != true && demand[index]) demand[index] = scope.resolve(declaration, element)
                if (!demand[index]) {
                    nodes[index] = null
                    return@fastForEachIndexed
                }
            }
            if (node == null) {
                node = holder.createNode(element)
                nodes[index] = node
                arriving.add(node)
            } else if (!node.isAttached) {
                holder.reattach(element, node)
                arriving.add(node)
            }
        }
    }

    /** Publishes the nodes, the new ones marked attached, and reports whether their order changed. */
    private fun installNodes(): ModifierChanges {
        var lastPrevious = -1
        var arrived = false
        var moved = false
        elements.fastForEachIndexed { index, _ ->
            val node = nodes[index] ?: return@fastForEachIndexed
            val old = matched[index]
            if (old >= 0 && previous.nodeAt(old) === node) {
                if (arrived || old < lastPrevious) moved = true
                lastPrevious = old
            } else {
                arrived = true
            }
        }
        state.updateFrom(elements, nodes::get)
        if (!moved) return ModifierChanges.None
        var invalidatesDemand = false
        state.current.forEachNode { _, node ->
            node.visitInPlace { it.markPropertyChange() }
            if (node.providesImplicitElements() || node is TraversableNode) invalidatesDemand = true
        }
        if (invalidatesDemand) holder.invalidateDemandBelow()
        return ModifierChanges.NodesAddedOrRemoved
    }

    private fun updateRetained(
        index: Int,
        node: SwingModifier.Node,
        declaration: SwingModifier.Element,
    ): ModifierChanges {
        val held = previous.elementAt(matched[index])
        return if (holder.retains(node, held, declaration)) {
            ModifierChanges.None
        } else {
            holder.updateNode(node, declaration.declaredElement)
        }
    }

    private fun departureChanges(): ModifierChanges =
        when {
            departing.fastAny { it is ParentLayoutNode } -> ModifierChanges.ParentLayoutNodesAddedOrRemoved
            departing.isNotEmpty() -> ModifierChanges.NodesAddedOrRemoved
            else -> ModifierChanges.None
        }
}

/** Whether [node], which carries [held], can stay as it is for [declaration]. */
private fun SwingNodeHolder<*>.retains(
    node: SwingModifier.Node,
    held: SwingModifier.Element,
    declaration: SwingModifier.Element,
): Boolean = !providerChanged(held, declaration) && keeps(node, held.declaredElement, declaration.declaredElement)

private fun DemandScope.resolve(
    declaration: SwingModifier.Element,
    element: SwingModifier.NodeElement<*, *>,
): Boolean {
    checkedTarget(element, holder.component)
    return !(declaration is ImplicitDeclaration && declaration.provider == null) && ask(element)
}

/** Changes that require publishing updated nodes or parent-layout declarations. */
@JvmInline
internal value class ModifierChanges private constructor(
    private val bits: Int,
) {
    /** These changes together with [other]. */
    operator fun plus(other: ModifierChanges): ModifierChanges = ModifierChanges(bits or other.bits)

    /** Whether a node joined or left the chain. */
    inline val nodesAddedOrRemoved: Boolean
        get() = bits and (NODES_ADDED_OR_REMOVED or PARENT_LAYOUT_NODES_ADDED_OR_REMOVED) != 0

    /** Whether a node's listener reads nodes that were updated. */
    inline val listenerNeedsUpdatedNodes: Boolean get() = bits and LISTENER_NEEDS_UPDATED_NODES != 0

    /** Whether a node the parent reads was updated. */
    inline val parentLayoutUpdated: Boolean get() = bits and PARENT_LAYOUT_UPDATED != 0

    /** Whether the nodes declared to consumers have to be published again. */
    inline val needsDeclaredNodes: Boolean get() = nodesAddedOrRemoved || listenerNeedsUpdatedNodes

    /** Changes that require rebuilding the component's parent declaration. */
    val parentLayoutChanges: ModifierChanges
        get() = ModifierChanges(bits and (PARENT_LAYOUT_NODES_ADDED_OR_REMOVED or PARENT_LAYOUT_UPDATED))

    companion object {
        private const val NODES_ADDED_OR_REMOVED: Int = 1
        private const val PARENT_LAYOUT_UPDATED: Int = 2
        private const val LISTENER_NEEDS_UPDATED_NODES: Int = 4
        private const val PARENT_LAYOUT_NODES_ADDED_OR_REMOVED: Int = 8

        /** No change. */
        val None: ModifierChanges = ModifierChanges(0)

        /** A node joined or left the chain. */
        val NodesAddedOrRemoved: ModifierChanges = ModifierChanges(NODES_ADDED_OR_REMOVED)

        /** A parent-layout node joined or left the modifier. */
        val ParentLayoutNodesAddedOrRemoved: ModifierChanges = ModifierChanges(PARENT_LAYOUT_NODES_ADDED_OR_REMOVED)

        /** A node the parent reads was updated. */
        val ParentLayoutUpdated: ModifierChanges = ModifierChanges(PARENT_LAYOUT_UPDATED)

        /** A node's listener reads nodes that were updated. */
        val ListenerNeedsUpdatedNodes: ModifierChanges = ModifierChanges(LISTENER_NEEDS_UPDATED_NODES)
    }
}

/** Whether [declaration] is implicit and its provider differs from the one [held] had. */
private fun providerChanged(
    held: SwingModifier.Element,
    declaration: SwingModifier.Element,
): Boolean = declaration is ImplicitDeclaration && (held as? ImplicitDeclaration)?.provider !== declaration.provider
