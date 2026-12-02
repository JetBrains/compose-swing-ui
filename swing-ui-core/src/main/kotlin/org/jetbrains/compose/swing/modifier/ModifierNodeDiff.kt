// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.requireInheritableIsNotAdditive
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.finishStyleReconciliation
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
    val diagnostics = owner?.diagnostics
    val records = state.records
    if (
        elements.isEmpty() &&
        records?.fastAny { it.matchesUpdate(nodeType, declaringNode) } != true
    ) {
        if (declaringNode == null) state.finishStyleReconciliation()
        return ModifierChanges.None
    }
    val previous = records.standingOrEmpty(nodeType, declaringNode)
    val retained = arrayOfNulls<NodeRecord<*, *>>(elements.size)
    val departing = departingRecords(previous, elements, retained)
    val layoutNodesDeparted = departing.fastAny { it.nodeType === ParentLayoutNodeType }
    removeModifierNodes(departing, layoutNodesDeparted, diagnostics)?.let { throw it }
    val arriving = if (previous.isEmpty()) ArrayList<NodeRecord<*, *>>(elements.size) else ArrayList()
    var started = 0
    var changes = departureChanges(departing, layoutNodesDeparted)
    val attachFailure =
        collectFailure(null) {
            val inPlace =
                updateInPlace(elements, retained, departing.isEmpty() && previous.size == elements.size, retrying)
            if (inPlace != null) {
                changes += inPlace
                if (declaringNode == null) state.finishStyleReconciliation()
                return@collectFailure
            }
            val ordered = markModifierNodes(elements, retained, declaringNode, arriving)
            if (state.records?.order?.replace(declaringNode, nodeType, ordered) == true) {
                changes += ModifierChanges.NodesAddedOrRemoved
                state.invalidatePropertyOrder()
            }
            if (declaringNode == null) state.finishStyleReconciliation()
            ordered.fastForEachIndexed { index, record ->
                if (record.isStanding) {
                    changes += updateRetainedRecord(record, elements[index], retrying)
                } else {
                    started++
                    changes += attachRecord(record, state, diagnostics)
                }
            }
        }
    val cleanupFailure = state.detachOrphaned(arriving, started, attachFailure)
    collectFailure(cleanupFailure) {
        if (declaringNode == null) state.finishStyleReconciliation()
    }?.let { throw it }
    return changes
}

private fun departingRecords(
    previous: List<NodeRecord<*, *>>,
    elements: List<SwingModifier.Element>,
    retained: Array<NodeRecord<*, *>?>,
): List<NodeRecord<*, *>> =
    if (previous.isEmpty()) {
        emptyList()
    } else {
        ArrayList<NodeRecord<*, *>>().also { matchModifierNodes(previous, elements, retained, it) }
    }

private fun NodeRecords?.standingOrEmpty(
    nodeType: ModifierNodeType<*>?,
    declaringNode: SwingModifier.Node?,
): List<NodeRecord<*, *>> =
    if (this?.fastAny { it.isStandingFor(nodeType, declaringNode) } == true) {
        standing(nodeType, declaringNode)
    } else {
        emptyList()
    }

private fun NodeRecord<*, *>.matchesUpdate(
    nodeType: ModifierNodeType<*>?,
    declaringNode: SwingModifier.Node?,
): Boolean =
    isStandingFor(nodeType, declaringNode) ||
        (this.declaringNode === declaringNode && (if (nodeType == null) key == null else this.nodeType === nodeType))

/** Refuses, before anything is written, a retained record whose element the component cannot take. */
private fun SwingNodeHolder<*>.checkRetainedElements(
    elements: List<SwingModifier.Element>,
    retained: Array<NodeRecord<*, *>?>,
) {
    elements.fastForEachIndexed { index, element ->
        if (retained[index]?.isAttached != true) return@fastForEachIndexed
        if (element is SwingModifier.NodeElement<*, *>) checkedTarget(element, component)
        if (element is ParentLayoutNodeElement<*>) element.requireInheritableIsNotAdditive()
    }
}

/**
 * Updates each record where it stands when [shapeUnchanged] and every element is paired with an attached record.
 * Answers `null`, having written nothing, where the full update has work to do.
 */
private fun SwingNodeHolder<*>.updateInPlace(
    elements: List<SwingModifier.Element>,
    retained: Array<NodeRecord<*, *>?>,
    shapeUnchanged: Boolean,
    retrying: Boolean,
): ModifierChanges? {
    checkRetainedElements(elements, retained)
    if (!shapeUnchanged || elements.isEmpty() || !retained.all { it?.isAttached == true }) return null
    var changes = ModifierChanges.None
    elements.fastForEachIndexed { index, element ->
        changes += updateRetainedRecord(checkNotNull(retained[index]), element, retrying)
    }
    return changes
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

private fun SwingNodeHolder<*>.removeModifierNodes(
    departing: List<NodeRecord<*, *>>,
    layoutNodesDeparted: Boolean,
    diagnostics: SwingCompositionDiagnostics?,
): Throwable? {
    if (departing.isEmpty()) return null
    val records = checkNotNull(checkNotNull(modifierState).records)
    val reversed = departing.asReversed()
    var failure = collectFailure(null) { reversed.filter { it.isAttached }.detachAll(diagnostics) }
    reversed.fastForEach { record ->
        failure = collectFailure(failure) { records.detachAndRemove(record, diagnostics) }
    }
    if (layoutNodesDeparted) {
        failure = collectFailure(failure) { declaration.withdrawLayoutNodes()?.revalidate() }
    }
    return failure
}

private fun SwingNodeHolder<*>.markModifierNodes(
    elements: List<SwingModifier.Element>,
    retained: Array<NodeRecord<*, *>?>,
    declaringNode: SwingModifier.Node?,
    arriving: MutableList<NodeRecord<*, *>>,
): List<NodeRecord<*, *>> {
    val state = checkNotNull(modifierState)
    elements.fastForEachIndexed { index, element ->
        val previous = retained[index]
        val record = previous ?: NodeRecord.mark(element, this, declaringNode).also { state.insert(it) }
        if (previous == null || !record.isAttached) {
            if (previous != null) record.prepareReattach(element, this)
            arriving.add(record)
            record.withdraw()
        }
        retained[index] = record
    }
    return retained.requireNoNulls().asList()
}

private fun SwingNodeHolder<*>.updateRetainedRecord(
    record: NodeRecord<*, *>,
    element: SwingModifier.Element,
    retrying: Boolean,
): ModifierChanges {
    if (!retrying && record.reuse(element)) return ModifierChanges.None
    val invalidates = record.updateTo(element, component, owner?.diagnostics)
    return record.updateChanges(this, invalidates)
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
