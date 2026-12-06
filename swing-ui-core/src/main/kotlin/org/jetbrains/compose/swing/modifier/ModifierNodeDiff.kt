// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.disposingOnFailure
import org.jetbrains.compose.swing.layout.ParentElement
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.modifier.layout.checkOnePlacement
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.checkParentElementsAccepted
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFilter
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastMap
import java.awt.Component
import java.util.IdentityHashMap

/** The record lookups owned by one modifier element family, whose records are [R]. */
internal sealed class ModifierNodeType<R : NodeRecord<*, *>> {
    /** [record] as this family's record type; fails when the record belongs to another family. */
    abstract fun typed(record: NodeRecord<*, *>): R

    /** Fails for a [record] that does not belong to this family. */
    protected fun foreign(record: NodeRecord<*, *>): Nothing =
        error("${record::class.simpleName} does not belong to the ${this::class.simpleName} family")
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

/** Reconciles the expanded modifier chain in declaration order. */
internal class RecordReconciliation(
    records: NodeRecords?,
    private val chain: ExpandedChain,
) {
    private val entries = chain.entries
    private val previous = records?.fastFilter { it.isStanding }.orEmpty()
    private val current = entries.fastMap { it.matched }
    private val retained =
        run {
            current.fastForEachIndexed { index, record ->
                if (record != null) {
                    val set = identitySet<NodeRecord<*, *>>()
                    set.add(record)
                    current.fastForEachIn(index + 1 until current.size) { match ->
                        if (match != null) set.add(match)
                    }
                    return@run set
                }
            }
            null
        }
    private val claimed = BooleanArray(previous.size) { retained?.contains(previous[it]) == true }
    private val writerOrder = if (previous.isEmpty()) null else WriterOrder(previous, claimed)
    var changes: ModifierChanges = ModifierChanges.None
        private set
    var departedNodes = false
        private set

    val declaredOrderChanged: Boolean =
        retained != null &&
            retainedNodesReordered(previous, claimed, current, DeclaredNodeContributors(records)::contains)

    fun traversableProvidersReordered(): Boolean =
        retainedNodesReordered(previous, claimed, current) {
            it.isStanding && it.isAttached && it.node is TraversableNode
        }

    /** Unwinds departed records before any new declaration applies. */
    private fun detachDeparted(
        holder: SwingNodeHolder<*>,
        replayRetained: Boolean = false,
    ) {
        val state = holder.modifierState
        val records = state?.records
        if (state == null || records == null || claimed.all { it }) return
        // An empty store has no claims to leave unclaimed, so it returned above.
        val order = checkNotNull(writerOrder)
        val departing = ArrayList<NodeRecord<*, *>>()
        val released = HashSet<String>()
        var departureChanges = ModifierChanges.None
        val departingOwners = identitySet<SwingModifier.Node>()
        previous.fastForEachIndexed { index, record ->
            if (!claimed[index]) {
                departingOwners.add(record.node)
                released.addAll(record.heldProperties)
            }
        }
        previous.asReversed().fastForEachIndexed { index, record ->
            if (!claimed[previous.lastIndex - index] && record.declaringNode !in departingOwners) {
                departing.add(record)
                val change =
                    if (record.key == null) {
                        ModifierChanges.NodesAddedOrRemoved
                    } else {
                        record.updateChanges(holder, record.node.holdsDeclaredNodes)
                    }
                departureChanges += change
            }
        }
        val diagnostics = holder.owner?.diagnostics
        changes += departureChanges
        departedNodes = departureChanges.needsDeclaredNodes
        departing.fastForEach(records::withdraw)
        if (replayRetained) {
            departing.fastForEach {
                val declarations = it.declaringNode?.delegatingNode?.declarations
                declarations?.removeFailedRecord(it, rejectedReplacement = true)
            }
            holder.declaration.markLayoutDirty()
        }
        val attached = departing.fastFilter { it.isAttached && !it.pendingAttach }
        var failure = collectFailure(null) { attached.detachAll(diagnostics) }
        departing.fastForEach { record ->
            failure = collectFailure(failure) { records.detachAndRemove(record, diagnostics) }
        }
        if (released.isNotEmpty()) {
            order.includeReleased(released)
            if (replayRetained || failure != null) {
                failure = collectFailure(failure) { order.replayAfterDeparture(holder) { changes += it } }
            }
        }
        failure?.let { throw it }
    }

    fun prepareIncoming(
        holder: SwingNodeHolder<*>,
        layout: ResolvedParentDeclarations,
    ): MarkedChain {
        val rejection =
            chain.rejection
                ?: checkTargets(holder.component, entries, onRefused = { chain.refusedOwner = it.owner }) { it.element }
                ?: collectFailure(null) {
                    holder.checkModifierPlacement(layout) { element ->
                        val owner = entries.lastOrNull { it.element === element }?.owner
                        if (!element.additive || !entries.fastAny { it.element === element && it.owner !== owner }) {
                            chain.refusedOwner = owner
                        }
                    }
                }
        var failure = collectFailure(rejection) { detachDeparted(holder, replayRetained = rejection != null) }
        var marked: MarkedChain? = null
        if (failure == null) failure = collectFailure(null) { marked = prepare(holder) }
        if (failure != null) {
            chain.rejection = rejection
            holder.declaration.markLayoutDirty()
            if (rejection == null) {
                failure = collectFailure(failure) { writerOrder?.replayAfterDeparture(holder) { changes += it } }
            }
            throw checkNotNull(failure)
        }
        return checkNotNull(marked)
    }

    private fun prepare(holder: SwingNodeHolder<*>): MarkedChain {
        val marked = MarkedChain.mark(holder, entries)
        val state = checkNotNull(holder.modifierState)
        var next = 0
        val changed =
            marked.hasRecords &&
                marked.records.fastAny { record -> record != null && previous.getOrNull(next++) !== record }
        val failure =
            collectFailure(null) {
                if (changed) state.commitRecords(marked.records)
            }
        if (failure != null) {
            collectFailure(failure) { marked.detachOrphaned(state.records) }
            throw failure
        }
        return marked
    }

    /** Applies the records in declaration order. */
    fun apply(
        holder: SwingNodeHolder<*>,
        mode: WriteMode,
        marked: MarkedChain,
        deferredWriters: Lazy<MutableSet<NodeRecord<*, *>>>,
        reask: Boolean,
    ) {
        val writes = RecordWrites(holder, mode, reask, writerOrder)
        val deferred = if (deferredWriters.isInitialized()) deferredWriters.value else null
        try {
            entries.fastForEachIndexed { index, entry ->
                val record = marked.records[index]
                writes.includeDeferred(record, deferred)
                writes.apply(entry.element, entry.occurrence, current[index], record, !entry.completesAfterChildren)
                if (record.hasPendingDeclarations) {
                    writes.deferReplay(current, index + 1, deferredWriters)
                    return
                }
                chain.completeDeclarations(index)
            }
        } finally {
            changes += writes.changes
        }
    }
}

internal inline fun <T> checkTargets(
    component: Component,
    entries: List<T>,
    crossinline onRefused: (T) -> Unit = {},
    crossinline elementOf: (T) -> SwingModifier.Element,
): Throwable? =
    collectFailure(null) {
        entries.fastForEach {
            val element = elementOf(it).declaredElement()
            if (element != null) {
                disposingOnFailure({ onRefused(it) }) { checkedTarget(element, component) }
            }
        }
    }

internal fun DeclarationResume.apply(
    holder: SwingNodeHolder<*>,
    deferredWriters: Lazy<MutableSet<NodeRecord<*, *>>>,
): Boolean {
    val records = matches
    records.fastForEachIndexed(partition::recordDemand)

    // Only deferred writers carry replay across a suspension.
    val writes = RecordWrites(holder, WriteMode.ReuseEqual, reask = false)
    val deferred = if (deferredWriters.isInitialized()) deferredWriters.value else null
    val entries = partition.reconciliationElements
    var next = position
    entries.fastForEachIn(position until entries.size) { element ->
        val index = next++
        val attached = records[index]
        writes.includeDeferred(attached, deferred)
        writes.apply(element, occurrences?.get(index) ?: 0, attached, attached)
        if (attached.hasPendingDeclarations) {
            writes.deferReplay(records, index + 1, deferredWriters)
            return writes.changes.needsDeclaredNodes
        }
    }
    return writes.changes.needsDeclaredNodes
}

private val NodeRecord<*, *>?.hasPendingDeclarations: Boolean
    get() {
        val delegator = this?.node?.delegatingNode
        return delegator?.declarations?.hasPending == true
    }

private class RecordWrites(
    private val holder: SwingNodeHolder<*>,
    mode: WriteMode,
    private val reask: Boolean,
    private val writerOrder: WriterOrder? = null,
) : WriterReplay() {
    var changes = ModifierChanges.None
        private set

    init {
        include(mode.rewritesEqual)
    }

    fun includeDeferred(
        record: NodeRecord<*, *>?,
        deferred: MutableSet<NodeRecord<*, *>>?,
    ) {
        include(deferred?.remove(record) == true)
    }

    /** Preserves replay required by writes and departures before the walk resumes with the new declarations. */
    fun deferReplay(
        current: List<NodeRecord<*, *>?>,
        from: Int,
        deferredWriters: Lazy<MutableSet<NodeRecord<*, *>>>,
    ) {
        current.fastForEachIn(from until current.size) { record ->
            val wasWriter = record.wroteBefore
            include(writerOrder?.startsReplay(record, wasWriter) == true)
            if (record != null && mode(wasWriter).rewritesEqual) deferredWriters.value.add(record)
        }
    }

    fun apply(
        element: SwingModifier.Element,
        occurrence: Int,
        previous: NodeRecord<*, *>?,
        attached: NodeRecord<*, *>?,
        complete: Boolean = true,
    ) {
        val withdrawn = attached != null && !attached.isStanding
        val absent = element is UnneededElement && attached == null
        if (withdrawn || absent) return
        holder.declaration.modifierLayoutPass?.encounter(element, attached)
        if (element.isLayoutOnlyElement) return
        val unneeded = element as? UnneededElement
        // The last update starts a node's wind down.
        if (unneeded != null && attached?.demanded == true) attached.needsUpdate = true
        val reasked = unneeded == null && reask
        val rewritesLater = writeEntry(previous, attached, unneeded?.element ?: element, reasked)
        if (attached is ComponentNodeRecord<*, *>) {
            attached.demanded = unneeded == null
            attached.occurrence = occurrence
            attached.settleDeclarations(holder, this, complete)
            include(reasked && attached.writesProperties && attached.askedByScope)
        }
        include(rewritesLater)
    }

    private fun writeEntry(
        record: NodeRecord<*, *>?,
        attached: NodeRecord<*, *>?,
        element: SwingModifier.Element,
        reasked: Boolean,
    ): Boolean {
        val wasWriter = record.wroteBefore
        val directWrites = element.writesComponentProperties
        val isWriter = directWrites || (record as? ComponentNodeRecord<*, *>)?.managesPropertyList == true
        include(writerOrder?.startsReplay(record, wasWriter) == true)
        val writeMode = mode(wasWriter || isWriter)
        val writerChanged = wasWriter != isWriter
        val attaching = attached?.pendingAttach == true
        val needsWrite = attaching || writerChanged || record?.needsUpdate == true
        if (needsWrite || record == null || mustWrite(record, element, writeMode)) {
            // A node re-asked for what it read may resolve to other values, so later writers write again.
            val changed = needsWrite || record.changesValues(element, reasked)
            val written = checkNotNull(attached)
            changes += writeRecord(element, written, writeMode, this)
            return changed && (wasWriter || written.writesProperties)
        }
        return false
    }

    private fun mustWrite(
        record: NodeRecord<*, *>,
        element: SwingModifier.Element,
        mode: WriteMode,
    ): Boolean = mode.rewritesEqual || record.needsUpdate || record.node.needsLocalRefresh || !record.reuse(element)
}

internal inline fun SwingNodeHolder<*>.checkModifierPlacement(
    layout: ResolvedParentDeclarations,
    onRefused: (ParentElement) -> Unit = {},
) {
    checkOnePlacement(layout.slot, layout.declarations)
    checkDeclaredPlacement(layout.slot, layout.declarations)
    declaration.checkParentElementsAccepted(layout.declarations, onRefused)
}

private fun writeRecord(
    element: SwingModifier.Element,
    record: NodeRecord<*, *>,
    mode: WriteMode,
    replay: WriterReplay?,
): ModifierChanges {
    val holder = checkNotNull(record.node.holder)
    val diagnostics = holder.owner?.diagnostics
    val attaching = record.pendingAttach
    val invalidates =
        when {
            attaching -> {
                record.attachTo(element, checkNotNull(holder.modifierState), diagnostics, replay, null)
            }

            record.replaysInPlace(element, mode) -> {
                record.refreshOrReplay(holder.component, diagnostics, mode)
            }

            else -> {
                record.updateTo(element, diagnostics, mode, replay)
            }
        }
    return if (attaching && record.key == null) {
        ModifierChanges.NodesAddedOrRemoved
    } else {
        record.updateChanges(holder, invalidates)
    }
}

/** Tracks whether a changed writer makes later equal declarations write again. */
internal open class WriterReplay {
    private var laterWritersReplay = false

    fun include(changedWriter: Boolean) {
        laterWritersReplay = laterWritersReplay || changedWriter
    }

    fun mode(writer: Boolean): WriteMode =
        if (writer && laterWritersReplay) WriteMode.RewriteEqual else WriteMode.ReuseEqual
}

private inline fun retainedNodesReordered(
    previous: List<NodeRecord<*, *>>,
    claimed: BooleanArray,
    current: List<NodeRecord<*, *>?>,
    contributes: (NodeRecord<*, *>) -> Boolean,
): Boolean {
    var index = 0
    current.fastForEach { record ->
        if (record != null && contributes(record)) {
            val matching =
                run match@{
                    previous.fastForEachIn(index until previous.size) { old ->
                        if (claimed[index++] && contributes(old)) return@match old
                    }
                    null
                }
            if (matching !== record) return true
        }
    }
    return false
}

private class DeclaredNodeContributors(
    records: NodeRecords?,
) {
    private val delegateOwners by lazy(LazyThreadSafetyMode.NONE) { records?.visibleDelegateOwners().orEmpty() }

    operator fun contains(record: NodeRecord<*, *>): Boolean =
        record.key == null ||
            (record.isAttached && record.node.delegatingNode != null && record.node in delegateOwners)

    private fun NodeRecords.visibleDelegateOwners(): Set<SwingModifier.Node> {
        val directOwners = ArrayList<SwingModifier.Node>()
        val keyedParents = IdentityHashMap<SwingModifier.Node, SwingModifier.Node>()
        fastForEach { record ->
            val owner = record.declaringNode ?: return@fastForEach
            if (!record.isStanding || !record.isAttached) return@fastForEach
            if (record.key == null) {
                directOwners.add(owner)
            } else if (record.node.delegatingNode != null) {
                keyedParents[record.node] = owner
            }
        }
        if (directOwners.isEmpty()) return emptySet()
        val owners = identitySet<SwingModifier.Node>()
        directOwners.fastForEach { directOwner ->
            var owner: SwingModifier.Node? = directOwner
            while (owner != null && owners.add(owner)) owner = keyedParents[owner]
        }
        return owners
    }
}

/**
 * Claims the standing record each element updates. A record of a repeated key is claimed by the element standing
 * at the occurrence it last ran at, and by no other.
 */
internal class RecordClaims(
    private val previous: List<NodeRecord<*, *>>,
    private val elements: List<SwingModifier.Element>,
    private val occurrences: IntArray?,
) {
    // Link 0 leads to the first unclaimed record. Link index + 1 leads to the next.
    private val nextUnclaimed = if (previous.isEmpty()) null else IntArray(previous.size + 1) { it }

    fun takeAll(matchLayoutByKey: Boolean): Array<NodeRecord<*, *>?>? {
        var taken: Array<NodeRecord<*, *>?>? = null
        if (matchLayoutByKey) {
            elements.fastForEachIndexed { index, entry ->
                val record =
                    (entry as? ParentLayoutNodeElement<*>)
                        ?.takeUnless { it.isLayoutOnlyElement || it.additive }
                        ?.let(::claimLayout)
                if (record != null) {
                    val matches = taken ?: arrayOfNulls<NodeRecord<*, *>>(elements.size).also { taken = it }
                    matches[index] = record
                }
            }
        }
        elements.fastForEachIndexed { index, entry ->
            if (taken?.get(index) == null) {
                val record = takeRecord(index, entry)
                if (record != null) {
                    val matches = taken ?: arrayOfNulls<NodeRecord<*, *>>(elements.size).also { taken = it }
                    matches[index] = record
                }
            }
        }
        return taken
    }

    private fun claimLayout(element: ParentLayoutNodeElement<*>): NodeRecord<*, *>? {
        forEachUnclaimed { link, index, record ->
            if (record is ParentLayoutNodeRecord && NodeRecord.canUpdate(record, element)) {
                if (record.element.key == element.key && !record.element.additive) {
                    claim(link, index)
                    return record
                }
            }
        }
        return null
    }

    private inline fun forEachUnclaimed(action: (Int, Int, NodeRecord<*, *>) -> Unit) {
        val nextUnclaimed = nextUnclaimed ?: return
        var link = 0
        while (nextUnclaimed[link] < previous.size) {
            val index = nextUnclaimed[link]
            action(link, index, previous[index])
            link = index + 1
        }
    }

    private fun claim(
        link: Int,
        index: Int,
    ) {
        val links = checkNotNull(nextUnclaimed)
        links[link] = links[index + 1]
    }

    private fun takeRecord(
        index: Int,
        entry: SwingModifier.Element,
    ): NodeRecord<*, *>? {
        val unneeded = entry as? UnneededElement
        val element = unneeded?.element ?: entry
        return if (element.isLayoutOnlyElement) null else scan(unneeded, element, occurrences?.get(index) ?: 0)
    }

    private fun scan(
        unneeded: UnneededElement?,
        element: SwingModifier.Element,
        occurrence: Int,
    ): NodeRecord<*, *>? {
        val componentElement = element as? SwingModifier.NodeElement<*, *>
        val family = if (componentElement == null) ParentLayoutNodeType else ComponentNodeType
        val keyed = componentElement != null && !componentElement.additive
        forEachUnclaimed { link, index, record ->
            if (!sharesSlot(componentElement, family, record, occurrence)) return@forEachUnclaimed
            val woundDown = isWoundDown(unneeded, record)
            val canUpdate = !woundDown && NodeRecord.canUpdate(record, element)
            val shouldClaim = woundDown || canUpdate
            if (shouldClaim) claim(link, index)
            if (shouldClaim || keyed) return if (canUpdate) record else null
        }
        return null
    }

    private fun sharesSlot(
        element: SwingModifier.NodeElement<*, *>?,
        family: ModifierNodeType<*>,
        record: NodeRecord<*, *>,
        occurrence: Int,
    ): Boolean =
        record.nodeType === family &&
            (if (element == null) record.key == null else element.sharesSlotWith(record)) &&
            (record !is ComponentNodeRecord<*, *> || record.occurrence == occurrence)

    private fun isWoundDown(
        unneeded: UnneededElement?,
        record: NodeRecord<*, *>,
    ): Boolean = unneeded != null && record is ComponentNodeRecord<*, *> && !record.demanded && record.node.idleNow
}

/** Compares writer order independently of records that do not write properties. */
private class WriterOrder(
    previous: List<NodeRecord<*, *>>,
    claimed: BooleanArray,
) {
    private val retained = ArrayList<NodeRecord<*, *>>()
    private var firstDeparture = Int.MAX_VALUE
    private var next = 0

    init {
        previous.fastForEachIndexed { index, record ->
            if (record.writesProperties) {
                if (claimed[index]) retained.add(record) else firstDeparture = minOf(firstDeparture, retained.size)
            }
        }
    }

    /** Extends a departure's replay to the earliest retained writer holding a released name. */
    fun includeReleased(names: Set<String>) {
        retained.fastForEachIndexed { index, record ->
            if (index >= firstDeparture) return
            if (record.heldProperties.any { it in names }) {
                firstDeparture = index
                return
            }
        }
    }

    fun replayAfterDeparture(
        holder: SwingNodeHolder<*>,
        onChange: (ModifierChanges) -> Unit,
    ) {
        val diagnostics = holder.owner?.diagnostics
        var failure: Throwable? = null
        retained.fastForEachIndexed { index, record ->
            if (index < firstDeparture) return@fastForEachIndexed
            if (record.isStanding && record.isAttached && !record.pendingAttach) {
                failure =
                    collectFailure(failure) {
                        val invalidates = record.refreshOrReplay(holder.component, diagnostics, WriteMode.RewriteEqual)
                        onChange(record.updateChanges(holder, invalidates))
                    }
            }
        }
        failure?.let { throw it }
    }

    fun startsReplay(
        record: NodeRecord<*, *>?,
        wasWriter: Boolean,
    ): Boolean {
        val position = if (wasWriter) next++ else next
        return position >= firstDeparture || (wasWriter && retained.getOrNull(position) !== record)
    }
}

private val NodeRecord<*, *>?.wroteBefore: Boolean
    get() = this != null && isStanding && !pendingAttach && writesProperties

internal val SwingModifier.Element.writesComponentProperties: Boolean
    get() = this is SwingModifier.NodeElement<*, *> && heldProperties.isNotEmpty()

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

/** The property names a `rewriteOn` event replay has written or released so far. */
internal class PropertyFootprint(
    names: Set<String>,
) {
    private val written = HashSet(names)

    /** Includes names written or released even if they did not overlap this footprint. */
    fun add(names: Set<String>) {
        written.addAll(names)
    }

    /** Adds the direct writes a record replays and supplies the footprint for its property list. */
    fun replayFor(record: ComponentNodeRecord<*, *>): PropertyReplay? =
        if (overlapsDeclared(record)) PropertyReplay(this, record.node.propertyDeclarations != null) else null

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

/** Describes the properties a write affects, including its own declaration when applicable. */
internal class PropertyReplay(
    val footprint: PropertyFootprint,
    includesOwn: Boolean,
) {
    val ownFootprint: PropertyFootprint? = if (includesOwn) footprint else null
}

/**
 * Which later declarations a rewrite reaches.
 *
 * @property footprint names written or released during a `rewriteOn` event, or `null` to replay every later writer.
 * @property updateSource whether the first declaration still needs to write.
 */
internal class RewriteScope(
    val footprint: PropertyFootprint? = null,
    val updateSource: Boolean = true,
) {
    companion object {
        val All = RewriteScope()
    }
}

/**
 * Rewrites the selected record and every later property writer. With a footprint, only the
 * later declarations overlapping it. Returns whether [from] selected a record.
 *
 * @param records the records searched, or `null` for none.
 * @param rewrite writes one record under the given mode.
 * @param from selects the first record to rewrite.
 * @param scope which later declarations are rewritten, and in which order.
 */
internal fun rewriteRecordsFrom(
    records: NodeRecords?,
    rewrite: (ComponentNodeRecord<*, *>, WriteMode, PropertyReplay?) -> Unit,
    from: (ComponentNodeRecord<*, *>) -> Boolean,
    scope: RewriteScope = RewriteScope.All,
): Boolean {
    if (records == null) return false
    val footprint = scope.footprint
    var writing = false
    records.fastForEach { record ->
        if (record is ComponentNodeRecord<*, *> && record.isStanding) {
            if (!record.isAttached || record.pendingAttach) return@fastForEach
            if (writing) {
                val replay = footprint?.replayFor(record)
                val writes = if (footprint == null) record.writesProperties || from(record) else replay != null
                if (writes) {
                    rewrite(record, WriteMode.RewriteEqual, replay)
                }
            } else if (from(record)) {
                writing = true
                if (scope.updateSource) rewrite(record, WriteMode.ReuseEqual, null)
            }
        }
    }
    return writing
}

/** Whether writing [element] to this record, if it has one, can change what the record's node writes. */
private fun NodeRecord<*, *>?.changesValues(
    element: SwingModifier.Element,
    reasked: Boolean,
): Boolean =
    (reasked && this?.askedByScope == true) || this?.node?.needsLocalRefresh == true || this?.element != element
