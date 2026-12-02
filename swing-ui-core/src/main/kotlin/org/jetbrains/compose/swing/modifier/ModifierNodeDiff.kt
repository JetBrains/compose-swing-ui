// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.node.DemandScope
import org.jetbrains.compose.swing.node.ImplicitDeclaration
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.finishStyleReconciliation
import org.jetbrains.compose.swing.node.invalidateDemandBelow
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed

/** The record lookups owned by one modifier element family, whose records are [R]. */
internal sealed class ModifierNodeType<R : NodeRecord<*, *>> {
    /** [record] as this family's record type; fails when the record belongs to another family. */
    abstract fun typed(record: NodeRecord<*, *>): R

    /** Fails for a [record] that does not belong to this family. */
    protected fun foreign(record: NodeRecord<*, *>): Nothing =
        error("${record::class.simpleName} does not belong to the ${this::class.simpleName} family")

    /**
     * Whether [records] holds a standing record of this family for [declaringNode].
     *
     * @param records the records searched.
     * @param declaringNode the node declaring the records, or `null` for the outer modifier.
     */
    fun hasRecords(
        records: NodeRecords?,
        declaringNode: SwingModifier.Node?,
    ): Boolean = records?.fastFirstOrNull { it.isStandingFor(this, declaringNode) } != null
}

/** Lookup for component elements. */
internal object ComponentNodeType : ModifierNodeType<ComponentNodeRecord<*, *>>() {
    override fun typed(record: NodeRecord<*, *>): ComponentNodeRecord<*, *> =
        if (record is ComponentNodeRecord<*, *>) record else foreign(record)
}

/** Lookup for parent-layout elements. */
internal object ParentLayoutNodeType : ModifierNodeType<ParentLayoutNodeRecord>() {
    override fun typed(record: NodeRecord<*, *>): ParentLayoutNodeRecord =
        if (record is ParentLayoutNodeRecord) record else foreign(record)
}

/** Removes departing nodes together and attaches new nodes in declaration order; see [updateModifierNodes]. */
internal fun SwingNodeHolder<*>.writeModifierNodes(
    elements: List<SwingModifier.Element>,
    declaringNode: SwingModifier.ComponentNode<*>?,
    nodeType: ModifierNodeType<*>?,
    retrying: Boolean,
): ModifierChanges {
    val state = checkNotNull(modifierState)
    val records = state.records
    if (
        elements.isEmpty() &&
        records?.fastAny { it.matchesUpdate(nodeType, declaringNode) } != true
    ) {
        if (declaringNode == null) state.finishStyleReconciliation()
        if (declaringNode is StyleNode && nodeType === ComponentNodeType) declaringNode.componentPositions = null
        return ModifierChanges.None
    }
    return ModifierNodeUpdate(this, elements, declaringNode, nodeType, retrying).apply()
}

private class ModifierNodeUpdate(
    private val holder: SwingNodeHolder<*>,
    private val elements: List<SwingModifier.Element>,
    private val declaringNode: SwingModifier.ComponentNode<*>?,
    private val nodeType: ModifierNodeType<*>?,
    private val retrying: Boolean,
) {
    private val recordsByPosition = arrayOfNulls<NodeRecord<*, *>>(elements.size)
    private val state = checkNotNull(holder.modifierState)
    private val diagnostics = holder.owner?.diagnostics
    private val previous =
        state.records
            ?.takeIf { records -> records.fastAny { it.isStandingFor(nodeType, declaringNode) } }
            ?.standing(nodeType, declaringNode)
            .orEmpty()
    private val positions =
        when {
            declaringNode == null -> state.records?.positions
            declaringNode is StyleNode && nodeType === ComponentNodeType -> declaringNode.componentPositions
            else -> null
        }
    private val trailingDormantStyle = state.records.takeIf { declaringNode == null }?.trailingDormantStyle
    private val departing =
        if (previous.isEmpty()) {
            ArrayList()
        } else {
            matchModifierNodes(previous, elements, recordsByPosition, positions, trailingDormantStyle)
        }
    private val arriving = if (previous.isEmpty()) ArrayList<NodeRecord<*, *>>(elements.size) else ArrayList()
    private var started = 0

    /** Whether the prefix pass paired every element with a previous record and nothing departs or sits dormant. */
    private val shapeUnchanged: Boolean
        get() =
            elements.isNotEmpty() && departing.isEmpty() && previous.size == elements.size &&
                positions == null && trailingDormantStyle == null

    fun apply(): ModifierChanges {
        var changes = ModifierChanges.None

        /**
         * Updates each record where it stands when [shapeUnchanged] holds, every element is paired with an attached
         * record and still wants its node, which leaves nothing to depart, arrive, reorder or resolve. Answers `null`,
         * having written nothing, where the full update has work to do.
         */
        fun updateInPlace(): ModifierChanges? {
            val scope = if (shapeUnchanged) DemandScope(holder) else null
            var index = 0
            val blocked =
                scope == null ||
                    elements.fastAny { element ->
                        val record = recordsByPosition[index++]
                        record?.isAttached != true ||
                            (element is SwingModifier.NodeElement<*, *> && !scope.resolve(element, element))
                    }
            if (blocked) return null
            var updated = ModifierChanges.None
            elements.fastForEachIndexed { position, element ->
                updated +=
                    updateRetainedRecord(
                        checkNotNull(recordsByPosition[position]),
                        element,
                    )
            }
            return updated
        }

        val updateFailure =
            collectFailure(null) {
                val unchanged = updateInPlace()
                if (unchanged != null) {
                    changes = unchanged
                    return@collectFailure
                }
                val demand = BooleanArray(elements.size) { true }
                val scope = DemandScope(holder)
                val exitFailure =
                    collectFailure(null) {
                        resolveRetainedDemand(demand, scope)
                        departWithoutDemand(demand)
                    }
                changes += departureChanges(departing, departing.fastAny { it.nodeType === ParentLayoutNodeType })
                removeDepartures(exitFailure)?.let { throw it }
                val ordered = markModifierNodes(demand, scope)
                rememberDemandPositions(demand)
                changes += orderModifierNodes(ordered)
                changes += applyRecords(demand)
                state.records.takeIf { declaringNode == null }?.compactDemandPositions(elements, recordsByPosition)
            }
        val cleanupFailure = state.detachOrphaned(arriving, started, updateFailure)
        collectFailure(cleanupFailure) {
            if (declaringNode == null) state.finishStyleReconciliation()
        }?.let { throw it }
        return changes
    }

    private fun applyRecords(demand: BooleanArray): ModifierChanges {
        var changes = ModifierChanges.None
        elements.fastForEachIndexed { index, element ->
            val record = recordsByPosition[index] ?: return@fastForEachIndexed
            if (record.isStanding) {
                if (demand[index]) {
                    changes += updateRetainedRecord(record, element)
                }
            } else {
                started++
                changes += holder.attachRecord(record, state, diagnostics)
            }
        }
        return changes
    }

    private fun resolveRetainedDemand(
        demand: BooleanArray,
        scope: DemandScope,
    ) {
        elements.fastForEachIndexed { index, declaration ->
            if (recordsByPosition[index]?.isAttached == true) {
                val element = if (declaration is ImplicitDeclaration) declaration.key.element else declaration
                if (element is SwingModifier.NodeElement<*, *>) demand[index] = scope.resolve(declaration, element)
            }
        }
    }

    private fun departWithoutDemand(demand: BooleanArray) {
        elements.fastForEachIndexed { index, _ ->
            if (demand[index]) return@fastForEachIndexed
            val record = recordsByPosition[index] as? ComponentNodeRecord<*, *> ?: return@fastForEachIndexed
            if (!record.isAttached) return@fastForEachIndexed
            departing.add(record)
            recordsByPosition[index] = null
        }
    }

    private fun removeDepartures(previousFailure: Throwable?): Throwable? {
        if (departing.isEmpty()) return previousFailure
        val records = checkNotNull(checkNotNull(holder.modifierState).records)
        if (trailingDormantStyle != null) {
            // A failed update can leave holes in the previous property records.
            records.setPositions(
                ModifierPositions(
                    previous.map { it.element } + trailingDormantStyle,
                    Array(previous.size + 1) { previous.getOrNull(it) },
                ),
            )
        }
        val reversed = previous.asReversed().filter(departing.toHashSet()::contains)
        var failure = collectFailure(previousFailure) { reversed.filter { it.isAttached }.detachAll(diagnostics) }
        reversed.fastForEach { record ->
            failure = collectFailure(failure) { records.detachAndRemove(record, diagnostics) }
        }
        if (departing.fastAny { it.nodeType === ParentLayoutNodeType }) {
            failure = collectFailure(failure) { holder.declaration.withdrawLayoutNodes()?.revalidate() }
        }
        return failure
    }

    private fun markModifierNodes(
        demand: BooleanArray,
        scope: DemandScope,
    ): List<NodeRecord<*, *>> {
        val currentState = checkNotNull(holder.modifierState)
        val ordered = ArrayList<NodeRecord<*, *>>(elements.size)
        elements.fastForEachIndexed { index, declaration ->
            val element = if (declaration is ImplicitDeclaration) declaration.key.element else declaration
            var matched = recordsByPosition[index]
            if (element is SwingModifier.NodeElement<*, *>) {
                if (matched?.isAttached != true && demand[index]) demand[index] = scope.resolve(declaration, element)
                if (!demand[index] && discardUnattached(index)) matched = null
                if (!demand[index] && matched == null) return@fastForEachIndexed
            }
            val record =
                matched ?: NodeRecord.mark(element, holder, declaringNode).also {
                    currentState.insert(it)
                    recordsByPosition[index] = it
                }
            if (matched == null || !record.isAttached) {
                if (matched != null) record.prepareReattach(element, holder)
                arriving.add(record)
                record.withdraw()
            }
            ordered.add(record)
        }
        return ordered
    }

    /** Removes the unattached component record at [index], whose element needs no node. */
    private fun discardUnattached(index: Int): Boolean {
        val record = recordsByPosition[index] as? ComponentNodeRecord<*, *>
        val discard = record != null && !record.isAttached
        if (discard) {
            checkNotNull(state.records).detachAndRemove(record, diagnostics)
            recordsByPosition[index] = null
        }
        return discard
    }

    private fun rememberDemandPositions(demand: BooleanArray) {
        val hasDormantDeclarations = !demand.all { it }
        if (declaringNode == null) {
            val hasImplicit = elements.lastOrNull() is ImplicitDeclaration
            val records = state.records ?: return
            records.setPositions(
                if ((hasImplicit || hasDormantDeclarations) && recordsByPosition.any { it != null }) {
                    ModifierPositions(elements, recordsByPosition)
                } else {
                    null
                },
            )
        } else if (declaringNode is StyleNode && nodeType === ComponentNodeType) {
            // The style collector recycles its list after resolution.
            declaringNode.componentPositions =
                if (hasDormantDeclarations) ModifierPositions(elements.toList(), recordsByPosition) else null
        }
    }

    private fun orderModifierNodes(ordered: List<NodeRecord<*, *>>): ModifierChanges {
        val moved = state.records?.order?.replace(declaringNode, nodeType, ordered) == true
        if (moved) {
            state.invalidatePropertyOrder()
            if (
                ordered.fastAny { it.node.implicitKeys.isNotEmpty() || (it.node as? StyleNode)?.providesStyles == true }
            ) {
                holder.invalidateDemandBelow()
            }
        }
        if (declaringNode == null) state.finishStyleReconciliation()
        return if (moved) ModifierChanges.NodesAddedOrRemoved else ModifierChanges.None
    }

    private fun updateRetainedRecord(
        record: NodeRecord<*, *>,
        declaration: SwingModifier.Element,
    ): ModifierChanges {
        val diagnostics = holder.owner?.diagnostics
        return if (retrying || providerChanged(positions, record, declaration) || !record.reuse(declaration)) {
            val element = if (declaration is ImplicitDeclaration) declaration.key.element else declaration
            record.updateChanges(holder, record.updateTo(element, holder.component, diagnostics))
        } else {
            ModifierChanges.None
        }
    }
}

private fun NodeRecord<*, *>.matchesUpdate(
    nodeType: ModifierNodeType<*>?,
    declaringNode: SwingModifier.Node?,
): Boolean =
    isStandingFor(nodeType, declaringNode) ||
        (this.declaringNode === declaringNode && (if (nodeType == null) key == null else this.nodeType === nodeType))

private fun DemandScope.resolve(
    declaration: SwingModifier.Element,
    element: SwingModifier.NodeElement<*, *>,
): Boolean {
    checkedTarget(element, holder.component)
    return !(declaration is ImplicitDeclaration && declaration.provider == null) && ask(element)
}

private fun departureChanges(
    departing: List<NodeRecord<*, *>>,
    layoutNodesDeparted: Boolean,
): ModifierChanges =
    when {
        layoutNodesDeparted -> ModifierChanges.ParentLayoutNodesAddedOrRemoved
        departing.isNotEmpty() -> ModifierChanges.NodesAddedOrRemoved
        else -> ModifierChanges.None
    }

private fun SwingNodeHolder<*>.attachRecord(
    record: NodeRecord<*, *>,
    state: SwingModifierState,
    diagnostics: SwingCompositionDiagnostics?,
): ModifierChanges {
    val invalidates = record.runAttachLifecycle(state, diagnostics)
    val added =
        if (record.nodeType === ParentLayoutNodeType) {
            ModifierChanges.ParentLayoutNodesAddedOrRemoved
        } else {
            ModifierChanges.NodesAddedOrRemoved
        }
    return added + record.updateChanges(this, invalidates)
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

/** Whether [declaration] is implicit and its provider differs from the one [record] held in [positions]. */
private fun providerChanged(
    positions: ModifierPositions?,
    record: NodeRecord<*, *>,
    declaration: SwingModifier.Element,
): Boolean {
    if (declaration !is ImplicitDeclaration || positions == null) return false
    val oldIndex = positions.elements.indices.firstOrNull { positions.recordAt(it) === record }
    val old = oldIndex?.let { positions.elements[it] } as? ImplicitDeclaration
    return old?.provider !== declaration.provider
}
