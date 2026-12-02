// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.style.StyleElement
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastMapTo
import java.awt.Component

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

    /**
     * Whether [records] holds a standing component record for [declaringNode] whose node is detached.
     *
     * @param records the records searched.
     * @param declaringNode the node declaring the records, or `null` for the outer modifier.
     */
    fun hasDetached(
        records: NodeRecords?,
        declaringNode: SwingModifier.Node?,
    ): Boolean = records?.fastFirstOrNull { it.isStandingFor(this, declaringNode) && !it.node.isAttached } != null

    /**
     * Refreshes this node's component declarations and returns whether a consumer needs invalidation.
     *
     * @param records the records holding the declarations to refresh.
     * @param holder the component holder supplying the component and its diagnostics.
     * @param declaringNode the node declaring the records, or `null` for the outer modifier.
     * @param mode whether equal declarations may be reused or must be written again.
     * @param within the property names written so far; only the records overlapping it are refreshed, each adding
     *   its own, or `null` to refresh every record.
     */
    fun refresh(
        records: NodeRecords?,
        holder: SwingNodeHolder<*>,
        declaringNode: SwingModifier.Node?,
        mode: WriteMode,
        within: PropertyFootprint? = null,
    ): Boolean {
        var invalidates = false
        records?.fastForEach { record ->
            if (record.isStandingFor(this, declaringNode)) {
                if ((within?.overlaps(records, typed(record)) ?: record.writesProperties) &&
                    typed(record).refreshOrReplay(holder.component, holder.owner?.diagnostics, mode, within)
                ) {
                    invalidates = true
                }
            }
        }
        return invalidates
    }
}

/** Lookup for parent-layout elements. */
internal object ParentLayoutNodeType : ModifierNodeType<ParentLayoutNodeRecord>() {
    override fun typed(record: NodeRecord<*, *>): ParentLayoutNodeRecord =
        if (record is ParentLayoutNodeRecord) record else foreign(record)
}

/** Changes that require publishing updated nodes or parent-layout declarations. */
@JvmInline
internal value class ModifierChanges private constructor(
    private val bits: Int,
) {
    /** These changes together with [other]. */
    operator fun plus(other: ModifierChanges): ModifierChanges = ModifierChanges(bits or other.bits)

    /** Whether a node joined or left the chain. */
    inline val nodesAddedOrRemoved: Boolean get() = bits and NODES_ADDED_OR_REMOVED != 0

    /** Whether a node's listener reads nodes that were updated. */
    inline val listenerNeedsUpdatedNodes: Boolean get() = bits and LISTENER_NEEDS_UPDATED_NODES != 0

    /** Whether the nodes declared to consumers have to be published again. */
    inline val needsDeclaredNodes: Boolean get() = nodesAddedOrRemoved || listenerNeedsUpdatedNodes

    companion object {
        private const val NODES_ADDED_OR_REMOVED: Int = 1
        private const val LISTENER_NEEDS_UPDATED_NODES: Int = 2

        /** No change. */
        val None: ModifierChanges = ModifierChanges(0)

        /** A node joined or left the chain. */
        val NodesAddedOrRemoved: ModifierChanges = ModifierChanges(NODES_ADDED_OR_REMOVED)

        /** A node's listener reads nodes that were updated. */
        val ListenerNeedsUpdatedNodes: ModifierChanges = ModifierChanges(LISTENER_NEEDS_UPDATED_NODES)
    }
}

/**
 * Publishes a keyed component record before its attachment callback and first update.
 *
 * @param element the element the new record holds.
 * @param holder the holder whose modifier state receives the record.
 * @param key the key the record is held under.
 * @param declaringNode the node declaring the record, or `null` for the outer modifier.
 */
internal fun <T : Component, N : SwingModifier.ComponentNode<T>> attachElement(
    element: SwingModifier.NodeElement<T, N>,
    holder: SwingNodeHolder<*>,
    key: Any,
    declaringNode: SwingModifier.Node? = null,
): Boolean {
    val state = checkNotNull(holder.modifierState)
    checkedTarget(element, holder.component)
    val record = ComponentNodeRecord.mark(element, holder, key, declaringNode)
    return record.runAttachLifecycle(state, holder.owner?.diagnostics)
}

/** Pairs incoming elements with standing records for one declaring node. */
internal class RecordReconciliation(
    records: NodeRecords?,
    private val declaringNode: SwingModifier.ComponentNode<*>?,
    private val elements: List<SwingModifier.Element>,
    private val eventFootprint: PropertyFootprint? = null,
) {
    private val previous =
        records?.standing(if (declaringNode == null) null else ComponentNodeType, declaringNode).orEmpty()
    private val claimed = BooleanArray(previous.size)
    private var nextUnclaimed = 0
    private val current = elements.fastMapTo(ArrayList<NodeRecord<*, *>?>(elements.size), ::takeRecord)
    private val writerOrder = WriterOrder(previous, claimed)
    var changes: ModifierChanges = ModifierChanges.None
        private set

    /** What the departures changed. */
    var departed: ModifierChanges = ModifierChanges.None
        private set
    val previousOrder: List<NodeRecord<*, *>> get() = previous
    val declaredOrderChanged: Boolean =
        run {
            var index = 0
            current.fastForEach { record ->
                if (record != null && record.contributesDeclaredNodes) {
                    val matching =
                        run match@{
                            previous.fastForEachIn(index until previous.size) { old ->
                                if (claimed[index++] && old.contributesDeclaredNodes) return@match old
                            }
                            null
                        }
                    if (matching !== record) return@run true
                }
            }
            false
        }

    private fun takeRecord(element: SwingModifier.Element): NodeRecord<*, *>? {
        if (element.isLayoutOnlyElement) return null
        val componentElement = element as? SwingModifier.NodeElement<*, *>
        val family = if (componentElement == null) ParentLayoutNodeType else ComponentNodeType
        val key = componentElement?.takeUnless { it.additive }?.key
        var taken: NodeRecord<*, *>? = null
        var searching = true
        var index = nextUnclaimed
        while (searching && index < previous.size) {
            val record = previous[index]
            if (!claimed[index] && record.nodeType === family && record.key == key) {
                taken = record.takeIf { NodeRecord.canUpdate(it, element) }
                // A keyed record of another class departs. Each positional class has its own occurrences.
                if (taken != null) claimed[index] = true
                if (taken != null || key != null) searching = false
            }
            index++
        }
        while (nextUnclaimed < previous.size && claimed[nextUnclaimed]) nextUnclaimed++
        return taken
    }

    /** Unwinds departures. Returns whether replay starts before this group's element declarations. */
    fun detachDeparted(holder: SwingNodeHolder<*>): Boolean {
        val state = holder.modifierState
        val records = state?.records
        if (state == null || records == null || claimed.all { it }) return false
        val departing = ArrayList<NodeRecord<*, *>>()
        val released = HashSet<String>()
        var departureChanges = ModifierChanges.None
        previous.asReversed().fastForEachIndexed { index, record ->
            if (!claimed[previous.lastIndex - index]) {
                departing.add(record)
                records.collectHeldProperties(record, released)
                val change =
                    if (record.key == null) {
                        ModifierChanges.NodesAddedOrRemoved
                    } else {
                        record.updateChanges(holder, record.node.holdsLayoutNodes)
                    }
                departureChanges += change
            }
        }
        val diagnostics = holder.owner?.diagnostics
        changes += departureChanges
        departed = departureChanges
        departing.fastForEach { records.withdraw(it) }
        var failure = collectFailure(null) { departing.detachAll(diagnostics) }
        departing.fastForEach { record ->
            failure = collectFailure(failure) { records.detachAndRemove(record, diagnostics) }
        }
        var replayBeforeElements = false
        if (released.isNotEmpty()) {
            writerOrder.includeReleased(records, released)
            if (declaringNode != null) {
                failure =
                    collectFailure(failure) {
                        val replayedEarlier = state.reassertPropertiesBefore(declaringNode, released)
                        replayBeforeElements =
                            replayedEarlier || declaringNode.propertyDeclarations?.holdsAny(released) == true
                    }
            }
            // The pass ends here, so no later declaration is written by it.
            if (failure != null && declaringNode != null) {
                failure = collectFailure(failure) { state.reassertPropertiesAfter(declaringNode) }
            }
        }
        failure?.let { throw it }
        return replayBeforeElements
    }

    fun prepare(holder: SwingNodeHolder<*>): MarkedChain = MarkedChain.mark(holder, elements, current, declaringNode)

    fun layoutRecords(): List<ParentLayoutNodeRecord?> =
        buildList {
            elements.fastForEachIndexed { index, element ->
                if (element is ParentLayoutNodeElement<*> && !element.isLayoutOnlyElement) {
                    add(current[index] as? ParentLayoutNodeRecord)
                }
            }
        }

    /** Applies the records in declaration order. */
    fun apply(
        holder: SwingNodeHolder<*>,
        mode: WriteMode,
        marked: MarkedChain,
        replayBeforeElements: Boolean,
    ): ModifierChanges {
        writerOrder.replaying = mode.rewritesEqual || replayBeforeElements
        elements.fastForEachIndexed { index, element ->
            val record = current[index]
            if (declaringNode == null) holder.declaration.modifierLayoutPass?.encounter(element, marked.records[index])
            if (element.isLayoutOnlyElement) return@fastForEachIndexed
            val wasWriter = record?.writesProperties == true
            val isWriter = element.writesComponentProperties || record.declaresPropertyList
            val orderedMode = writerOrder.modeFor(record, wasWriter, isWriter)
            val footprint = eventReplay(holder, record, orderedMode)
            val writeMode = if (footprint == null) orderedMode else WriteMode.RewriteEqual
            val writerChanged = wasWriter != isWriter
            if (record == null || rewrites(record, writerChanged, writeMode) || !record.reuse(element)) {
                val changed = writerChanged || record?.node?.needsLocalRefresh == true || record?.element != element
                val existing = current[index]
                val written =
                    if (existing != null) {
                        updateRecord(holder, existing, element, writeMode, footprint)
                    } else {
                        attachRecord(holder, marked, index)
                    }
                replayWritten(index, isWriter)
                changes += written
                writerOrder.wrote(changed, wasWriter || current[index]?.writesProperties == true)
            }
        }
        return changes
    }

    private fun eventReplay(
        holder: SwingNodeHolder<*>,
        record: NodeRecord<*, *>?,
        orderedMode: WriteMode,
    ): PropertyFootprint? {
        val footprint = eventFootprint ?: return null
        val records = holder.modifierState?.records
        val matches =
            !orderedMode.rewritesEqual && records != null &&
                record is ComponentNodeRecord<*, *> && footprint.overlaps(records, record)
        return footprint.takeIf { matches }
    }

    private fun rewrites(
        record: NodeRecord<*, *>?,
        writerChanged: Boolean,
        mode: WriteMode,
    ): Boolean =
        writerChanged || mode.rewritesEqual || record?.needsUpdate == true || record?.node?.needsLocalRefresh == true

    private fun replayWritten(
        index: Int,
        isWriter: Boolean,
    ) {
        if (eventFootprint != null && isWriter) eventFootprint.add(checkNotNull(current[index]).heldProperties)
    }

    private fun updateRecord(
        holder: SwingNodeHolder<*>,
        record: NodeRecord<*, *>,
        element: SwingModifier.Element,
        mode: WriteMode,
        footprint: PropertyFootprint?,
    ): ModifierChanges {
        val diagnostics = holder.owner?.diagnostics
        val invalidates =
            if (record.replaysInPlace(element, mode)) {
                record.refreshOrReplay(holder.component, diagnostics, mode, footprint)
            } else {
                record.updateTo(element, holder.component, diagnostics, mode, footprint)
            }
        return record.updateChanges(holder, invalidates)
    }

    private fun attachRecord(
        holder: SwingNodeHolder<*>,
        marked: MarkedChain,
        index: Int,
    ): ModifierChanges {
        val added = checkNotNull(marked.records[index])
        current[index] = added
        val diagnostics = holder.owner?.diagnostics
        val invalidates = added.runAttachLifecycle(checkNotNull(holder.modifierState), diagnostics)
        // Only a record without a key holds a place among the nodes declared to consumers.
        return if (added.key == null) ModifierChanges.NodesAddedOrRemoved else added.updateChanges(holder, invalidates)
    }

    fun commit(records: NodeRecords?) {
        records?.order?.commit(declaringNode, current)
    }
}

private val NodeRecord<*, *>.contributesDeclaredNodes: Boolean
    get() = key == null || node.holdsLayoutNodes

/** Compares writer order independently of records that do not write properties. */
private class WriterOrder(
    previous: List<NodeRecord<*, *>>,
    claimed: BooleanArray,
) {
    private val retained = ArrayList<NodeRecord<*, *>>()
    private var firstDeparture = Int.MAX_VALUE
    private var next = 0
    var replaying = false

    init {
        previous.fastForEachIndexed { index, record ->
            if (record.writesProperties) {
                if (claimed[index]) retained.add(record) else firstDeparture = minOf(firstDeparture, retained.size)
            }
        }
    }

    /** Extends a departure's replay to the earliest retained writer holding a released name. */
    fun includeReleased(
        records: NodeRecords,
        names: Set<String>,
    ) {
        retained.fastForEachIndexed { index, record ->
            if (index >= firstDeparture) return
            if (records.holdsReleased(record, names)) {
                firstDeparture = index
                return
            }
        }
    }

    fun modeFor(
        record: NodeRecord<*, *>?,
        wasWriter: Boolean,
        isWriter: Boolean,
    ): WriteMode {
        val position = if (wasWriter) next++ else next
        if (wasWriter && retained.getOrNull(position) !== record) replaying = true
        if (position >= firstDeparture) replaying = true
        return if ((wasWriter || isWriter) && replaying) {
            WriteMode.RewriteEqual
        } else {
            WriteMode.ReuseEqual
        }
    }

    /** Makes every later writer write again where a writer's declaration was written and differed. */
    fun wrote(
        changed: Boolean,
        writer: Boolean,
    ) {
        if (changed && writer) replaying = true
    }
}

internal val SwingModifier.Element.writesComponentProperties: Boolean
    get() = this is SwingModifier.NodeElement<*, *> && (this is StyleElement<*, *> || heldProperties.isNotEmpty())

private fun NodeRecords.collectHeldProperties(
    record: NodeRecord<*, *>,
    names: MutableSet<String>,
) {
    names.addAll(record.heldProperties)
    val style = record.node as? StyleNode ?: return
    fastForEach {
        if (it.isStandingFor(ComponentNodeType, style)) collectHeldProperties(it, names)
    }
}

private fun NodeRecords.holdsReleased(
    record: NodeRecord<*, *>,
    names: Set<String>,
): Boolean {
    val style = record.node as? StyleNode
    return record.heldProperties.any { it in names } ||
        (style != null && fastAny { it.isStandingFor(ComponentNodeType, style) && holdsReleased(it, names) })
}

/**
 * Applies a style's element declarations after its own descriptor properties.
 *
 * @param incoming the style's element declarations.
 * @param declaringNode the style node declaring them.
 * @param within the footprint of an earlier `rewriteOn` event.
 * @param reconcileProperties resolves the style's descriptor properties first and answers how the elements write.
 */
internal inline fun SwingNodeHolder<*>.diffComponentElements(
    incoming: List<SwingModifier.NodeElement<*, *>>,
    declaringNode: StyleNode,
    within: PropertyFootprint?,
    reconcileProperties: (Boolean) -> WriteMode,
): Boolean {
    val state = checkNotNull(modifierState)
    val pass = RecordReconciliation(state.records, declaringNode, incoming, within)
    val replayBeforeElements = pass.detachDeparted(this)
    val marked = pass.prepare(this)
    val previousOrder = declaringNode.applyingComponentRecords
    declaringNode.applyingComponentRecords = marked.records
    try {
        val mode = reconcileProperties(replayBeforeElements)
        return pass.apply(this, mode, marked, replayBeforeElements).needsDeclaredNodes
    } finally {
        declaringNode.applyingComponentRecords = previousOrder
        pass.commit(state.records)
        marked.detachOrphaned()
    }
}

/**
 * Finds the next standing positional record without revisiting earlier positions.
 *
 * @param from the first position to inspect.
 * @param nodeType the family the record belongs to, or `null` for any.
 * @param declaringNode the node declaring the record, or `null` for the outer modifier.
 */
internal fun NodeRecords.nextPositionalIndex(
    from: Int,
    nodeType: ModifierNodeType<*>? = null,
    declaringNode: SwingModifier.Node? = null,
): Int {
    var index = from
    fastForEachIn(from until size) {
        if (it.key == null && it.isStandingFor(nodeType, declaringNode)) return index
        index++
    }
    return index
}

/**
 * Finds a record again only when callbacks changed its physical position.
 *
 * @param record the record whose position follows.
 * @param from the position [record] held before the callbacks ran.
 */
internal fun NodeRecords.indexAfter(
    record: NodeRecord<*, *>,
    from: Int,
): Int {
    if (from < size && this[from] === record) return from + 1
    val index = indexOfFirst { it === record }
    return if (index >= 0) index + 1 else minOf(from, size)
}

/** The property names a `rewriteOn` event replay has written so far. */
internal class PropertyFootprint(
    names: Set<String>,
) {
    private val written = HashSet(names)

    /** Includes the properties of a declaration that wrote independently of its overlap with this footprint. */
    fun add(names: Set<String>) {
        written.addAll(names)
    }

    /**
     * Determines whether the declaration must write again and adds the properties it writes to the footprint.
     * A style receives the footprint so its component declarations and retained descriptor entries can each
     * determine whether to write again and add their own properties.
     *
     * @param records the records searched for component declarations owned by a style.
     * @param record the component record whose declaration is checked.
     */
    fun overlaps(
        records: NodeRecords,
        record: ComponentNodeRecord<*, *>,
    ): Boolean {
        val style = record.node as? StyleNode
        if (style == null) return overlapsDeclared(record)
        val overlapping =
            records.standing(ComponentNodeType, style).fastAny { holdsWritten(it.heldProperties) } ||
                style.holdsAny(written)
        if (overlapping) style.replayFootprint = this
        return overlapping
    }

    private fun overlapsDeclared(record: ComponentNodeRecord<*, *>): Boolean {
        val table = record.node.propertyDeclarations
        val manual = record.elementHeldProperties
        val overlapping = holdsWritten(manual) || table?.holdsAny(written) == true
        if (overlapping) written.addAll(manual)
        return overlapping
    }

    private fun holdsWritten(names: Set<String>): Boolean = names.any { it in written }

    /** Whether [names] hold one of this footprint's, adding them all when they do. */
    fun overlaps(names: Set<String>): Boolean {
        val overlapping = holdsWritten(names)
        if (overlapping) add(names)
        return overlapping
    }
}

/**
 * Which later declarations a rewrite reaches.
 *
 * @property footprint the names written while handling a `rewriteOn` event, or `null` to replay every later writer.
 * @property ordered the incoming record order during a modifier pass, or `null` for the installed order.
 * @property updateSource whether the first declaration still needs to write.
 */
internal class RewriteScope(
    val footprint: PropertyFootprint? = null,
    val ordered: List<NodeRecord<*, *>?>? = null,
    val updateSource: Boolean = true,
) {
    companion object {
        val All = RewriteScope()
    }
}

/**
 * Rewrites the selected record and every later property writer of [declaringNode]. With a [footprint], only the
 * later declarations overlapping it. Returns whether [from] selected a record.
 *
 * @param records the records searched, or `null` for none.
 * @param declaringNode the node declaring the records, or `null` for the outer modifier.
 * @param rewrite writes one record under the given mode.
 * @param from selects the first record to rewrite.
 * @param scope which later declarations are rewritten, and in which order.
 */
internal fun rewriteRecordsFrom(
    records: NodeRecords?,
    declaringNode: SwingModifier.Node?,
    rewrite: (ComponentNodeRecord<*, *>, WriteMode, PropertyFootprint?) -> Unit,
    from: (ComponentNodeRecord<*, *>) -> Boolean,
    scope: RewriteScope = RewriteScope.All,
): Boolean {
    if (records == null) return false
    val footprint = scope.footprint
    var writing = false
    (scope.ordered ?: records.standing(ComponentNodeType, declaringNode)).fastForEach { record ->
        if (record is ComponentNodeRecord<*, *> && record.isStandingFor(ComponentNodeType, declaringNode)) {
            if (writing) {
                if (footprint?.overlaps(records, record) ?: (record.writesProperties || from(record))) {
                    rewrite(record, WriteMode.RewriteEqual, footprint)
                }
            } else if (from(record)) {
                writing = true
                if (scope.updateSource) rewrite(record, WriteMode.ReuseEqual, null)
            }
        }
    }
    return writing
}
