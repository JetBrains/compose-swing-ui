// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.collection.MutableIntObjectMap
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.layout.ParentElement
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.node.DelegateEntries
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.LayoutElements
import org.jetbrains.compose.swing.node.OccurrenceCounter
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.checkPendingPlacement
import org.jetbrains.compose.swing.node.discardRefusedDeclarations
import org.jetbrains.compose.swing.node.hasIdleRetiring
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.util.fastAll
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn
import org.jetbrains.compose.swing.util.fastForEachIndexed
import java.util.Collections
import java.util.IdentityHashMap

/** An expanded entry keeps the index in its declaring partition and the occurrence in its owner's namespace. */
internal open class ChainEntry(
    val element: SwingModifier.Element,
    val owner: DelegatingNode<*>?,
    val matched: NodeRecord<*, *>?,
    val occurrence: Int,
    val partitionIndex: Int,
    val partition: ModifierPartition,
) {
    open val completesAfterChildren: Boolean get() = false

    open fun accept() = Unit

    open fun discard() = Unit
}

/** Claims each declaration in its owner's namespace before splicing its children into the chain. */
internal class ExpandedChain(
    private val holder: SwingNodeHolder<*>,
    private val state: SwingModifierState,
    val outer: ModifierPartition,
    allowResume: Boolean = false,
    deferredWriters: Set<NodeRecord<*, *>>? = null,
    private val partitions: Lazy<DelegatePartitions>? = null,
) {
    var entries: List<ChainEntry> = emptyList()
        private set
    val resume: DeclarationResume?
    private val reuseStandingDemand = !outer.reask && !state.hasIdleRetiring()
    private var completions: MutableIntObjectMap<MutableList<DelegatedEntry>>? = null
    var rejection: Throwable? = null
    var refusedOwner: DelegatingNode<*>? = null
    var hasDemand = outer.hasDemand
        private set

    init {
        var candidate: DeclarationResume? = null
        try {
            val ordered = outer.reconciliationElements
            val previous = state.records?.standing(null, null).orEmpty()
            withClaims(ordered, previous, owner = null) { matched, occurrences ->
                if (allowResume && matched != null) candidate = resumeAt(matched, occurrences, deferredWriters)
                if (candidate == null) expand(matched, occurrences)
            }
        } catch (failure: IllegalStateException) {
            discard()
            throw failure
        }
        resume = candidate
    }

    private fun expand(
        matched: Array<NodeRecord<*, *>?>?,
        occurrences: IntArray?,
    ) {
        rejection = outer.rejection
        if (outer.reconciliationElements.isEmpty()) return
        val expanded = ArrayList<ChainEntry>(outer.reconciliationElements.size)
        entries = expanded
        append(expanded, outer, null, matched, occurrences)
    }

    fun resolved(): ResolvedParentDeclarations {
        if (rejection == null) {
            var declarations: ResolvedParentDeclarations? = null
            // The old records still own resources until reconciliation runs their teardown.
            rejection = collectFailure(null) { declarations = entries.resolveChainParentDeclarations(outer.slots) }
            declarations?.let { return it }
        }
        return resolveParentDeclarations(emptyList())
    }

    fun recordDemand(records: List<NodeRecord<*, *>?>): ImplicitElementKeys? {
        val implicit = outer.implicit
        val outerSize = outer.reconciliationElements.size
        val outerRecords = if (implicit == null) null else arrayOfNulls<NodeRecord<*, *>>(outerSize)
        records.fastForEachIndexed { index, record ->
            val entry = entries[index]
            entry.partition.recordDemand(entry.partitionIndex, record)
            if (outerRecords != null && entry.owner == null) outerRecords[entry.partitionIndex] = record
        }
        return implicit?.retained(checkNotNull(outerRecords).asList())
    }

    fun accept() {
        entries.fastForEach { it.accept() }
    }

    fun discard(refusal: Throwable? = null) {
        if (refusal == null) {
            entries.fastForEach { it.discard() }
        } else {
            collectFailure(refusal) { holder.discardRefusedDeclarations(refusedOwner) }
        }
    }

    fun completeDeclarations(index: Int) {
        completions?.get(index)?.fastForEach { entry ->
            entry.record.completeDeclarations(
                holder,
                checkPlacement = entry.delegates.hasEffectiveElements,
                dependsOnPlacement = entry.dependsOnGroupPlacement,
            )
        }
    }

    private fun resumeAt(
        matched: Array<NodeRecord<*, *>?>,
        occurrences: IntArray?,
        deferredWriters: Set<NodeRecord<*, *>>?,
    ): DeclarationResume? {
        val records = state.records ?: return null
        return if (outer.keepsPlacement(holder, state)) {
            DeclarationResume.match(outer, records, matched.asList(), occurrences, deferredWriters)
        } else {
            null
        }
    }

    private fun append(
        expanded: MutableList<ChainEntry>,
        partition: ModifierPartition,
        parent: DelegatedEntry?,
        matched: Array<NodeRecord<*, *>?>?,
        occurrences: IntArray?,
    ) {
        if (rejection == null) {
            rejection = partition.rejection
            if (partition.rejectedTarget) refusedOwner = parent?.delegator
        }
        hasDemand = hasDemand || partition.hasDemand
        val ordered = partition.reconciliationElements
        if (ordered.isEmpty()) return
        val explicit = parent?.delegates?.explicit.orEmpty()
        val owner = parent?.delegator
        var explicitIndex = 0
        ordered.fastForEachIndexed { index, element ->
            val record =
                if (explicit.isNotEmpty() && element is SwingModifier.NodeElement<*, *>) {
                    explicit[explicitIndex++]
                } else {
                    matched?.get(index)
                }
            val occurrence = occurrences?.get(index) ?: 0
            val delegator = record?.node?.delegatingNode
            val delegates = delegator?.declarations?.forExpansion
            if (record != null && delegator != null && delegates != null) {
                val entry = DelegatedEntry(owner, record, occurrence, index, partition, delegates)
                expanded.add(entry)
                appendDelegates(expanded, entry)
            } else {
                expanded.add(ChainEntry(element, owner, record, occurrence, index, partition))
            }
        }
    }

    private fun appendDelegates(
        expanded: MutableList<ChainEntry>,
        entry: DelegatedEntry,
    ) {
        val list = entry.delegates
        val owner = entry.delegator
        val firstChild = expanded.size
        if (list.hasEffectiveElements) {
            val previous = state.records?.standing(null, owner).orEmpty()
            val accepted =
                owner.declarations.applied.demand
                    .takeIf { reuseStandingDemand }
                    .orEmpty()
            val child =
                if (partitions == null) {
                    partitionDelegates(list, accepted)
                } else {
                    partitions.value.take(owner, list) { partitionDelegates(list, accepted) }
                }
            if (child != null) {
                withClaims(child.reconciliationElements, previous, owner) { matched, occurrences ->
                    if (child.hasDemand) entry.demand = child.delegateDemand(occurrences, list.elements)
                    append(expanded, child, entry, matched, occurrences)
                }
            }
        }
        if (owner.declarations.hasCompletion) {
            entry.completesAfterChildren = true
            val groups = holder.owner?.updateBatch?.changedGroups
            if (groups?.waitsToPublishLayout(holder) == true) {
                val hasLayout =
                    run {
                        expanded.fastForEachIn(firstChild until expanded.size) {
                            if (it.element is ParentLayoutElement) return@run true
                        }
                        false
                    }
                entry.dependsOnGroupPlacement = hasLayout || hadDelegatedLayout(owner)
            }
            val map = completions ?: MutableIntObjectMap<MutableList<DelegatedEntry>>().also { completions = it }
            // A nested completion at the same position precedes the enclosing completion.
            map.getOrPut(expanded.lastIndex) { ArrayList() }.add(entry)
        }
    }

    private fun hadDelegatedLayout(owner: DelegatingNode<*>): Boolean {
        val applied = owner.declarations.applied
        if (applied.hasLayout) return true
        return applied.hasEffectiveElements && state.records?.fastAny { record ->
            record.isStandingFor(null, owner) && record.nodeOrNull?.delegatingNode?.let(::hadDelegatedLayout) == true
        } == true
    }

    private fun partitionDelegates(
        list: DelegateEntries,
        previousDemand: List<DemandProbe>,
    ): ModifierPartition? {
        var child: ModifierPartition? = null
        list.elements.fastForEach { element ->
            if (element is LayoutElements && element.values.isEmpty()) return@fastForEach
            val partition = child ?: ModifierPartition(list.elements.size, holder, outer.reask).also { child = it }
            // A conflict is a rejection, so the walk completes and the departed delegates detach before it throws.
            rejection =
                collectFailure(rejection) {
                    when {
                        element is LayoutElements -> element.values.fastForEach { partition.take(it) }
                        list.explicit.isNotEmpty() || element is UnneededElement -> partition.append(element)
                        else -> partition.take(element, previousDemand)
                    }
                }
        }
        return child
    }

    private class DelegatedEntry(
        owner: DelegatingNode<*>?,
        val record: NodeRecord<*, *>,
        occurrence: Int,
        index: Int,
        partition: ModifierPartition,
        val delegates: DelegateEntries,
    ) : ChainEntry(partition.reconciliationElements[index], owner, record, occurrence, index, partition) {
        val delegator: DelegatingNode<*> get() = checkNotNull(record.node.delegatingNode)
        override var completesAfterChildren = false
        var dependsOnGroupPlacement = false
        var demand: List<DemandProbe> = emptyList()

        override fun accept() {
            delegator.declarations.accept(delegates, demand)
        }

        override fun discard() {
            record.nodeOrNull
                ?.delegatingNode
                ?.declarations
                ?.discard()
        }
    }
}

/** Reuses attached records in order, starting writes at the first declaration that needs one. */
internal class DeclarationResume(
    val partition: ModifierPartition,
    val matches: List<NodeRecord<*, *>?>,
    val occurrences: IntArray?,
    val position: Int,
) {
    companion object {
        fun match(
            partition: ModifierPartition,
            records: NodeRecords,
            matched: List<NodeRecord<*, *>?>,
            occurrences: IntArray?,
            deferredWriters: Set<NodeRecord<*, *>>?,
        ): DeclarationResume? {
            val entries = partition.reconciliationElements
            var next = 0
            var position = entries.size
            val stable =
                run {
                    entries.fastForEachIndexed { index, element ->
                        val record = matched[index]
                        if (record == null && element is UnneededElement) return@fastForEachIndexed
                        if (record !is ComponentNodeRecord<*, *> || records.getOrNull(next++) !== record) {
                            return@run false
                        }
                        if (!record.keepsPosition(element)) return@run false
                        if (position == entries.size && !record.canSkipWrite(element, deferredWriters)) position = index
                    }
                    next == records.size
                }
            return if (stable) DeclarationResume(partition, matched, occurrences, position) else null
        }

        private fun ComponentNodeRecord<*, *>.keepsPosition(element: SwingModifier.Element): Boolean {
            val declarations = node.delegatingNode?.declarations
            return isAttached && !pendingAttach && demanded == (element !is UnneededElement) &&
                declarations?.applied?.hasEffectiveElements != true &&
                declarations?.incoming?.hasEffectiveElements != true
        }

        private fun ComponentNodeRecord<*, *>.canSkipWrite(
            entry: SwingModifier.Element,
            deferredWriters: Set<NodeRecord<*, *>>?,
        ): Boolean =
            !needsUpdate && !node.needsLocalRefresh && entry.declaredElement() === element &&
                !element.liveCallback && deferredWriters?.contains(this) != true &&
                node.delegatingNode?.declarations?.hasPending != true
    }
}

private fun ModifierPartition.keepsPlacement(
    holder: SwingNodeHolder<*>,
    state: SwingModifierState,
): Boolean {
    val layout = holder.declaration.own
    return rejection == null && !reask && !hasParentDeclarations &&
        implicit == null && state.implicitElements == null &&
        layout.orderedElements.isEmpty() && layout.parentProtocol == null && layout.parentData == null &&
        holder.declaredSlot == null && holder.declaration.modifierLayoutPass == null
}

private inline fun withClaims(
    ordered: List<SwingModifier.Element>,
    previous: List<NodeRecord<*, *>>,
    owner: DelegatingNode<*>?,
    consume: (Array<NodeRecord<*, *>?>?, IntArray?) -> Unit,
) {
    val occurrences = claimOccurrences(ordered)
    val matched =
        when {
            ordered.isEmpty() -> null
            owner == null && previous.isEmpty() && ordered.fastAll { it is ParentElement } -> null
            else -> RecordClaims(previous, ordered, occurrences).takeAll(matchLayoutByKey = owner != null)
        }
    consume(matched, occurrences)
}

/**
 * Flushes staged properties once the delegator's declarations are accepted. Returns `true` when the caller must
 * reconcile a pending declaration change.
 */
internal fun NodeRecord<*, *>.settleDeclarations(
    holder: SwingNodeHolder<*>,
    replay: WriterReplay,
    complete: Boolean = true,
): Boolean {
    val node = this.node.delegatingNode ?: return false
    val declarations = node.declarations
    declarations.acceptEmpty()
    declarations.flush(node, replay, null)
    if (complete && !declarations.applied.hasEffectiveElements) completeDeclarations(holder)
    return declarations.hasPending
}

internal inline fun NodeRecord<*, *>.completeDeclarations(
    holder: SwingNodeHolder<*>,
    checkPlacement: Boolean = false,
    dependsOnPlacement: Boolean = false,
    beforeCompletion: () -> Unit = {},
) {
    if (!isStanding || !isAttached) return
    val delegator = node.delegatingNode ?: return
    delegator.declarations.complete(flushLayout = {
        holder.declaration.flushLayout()
        if (checkPlacement) holder.checkPendingPlacement()
        beforeCompletion()
    }) { blocks ->
        val groups = holder.owner?.updateBatch?.changedGroups
        val queue = groups?.completionQueue(holder, dependsOnPlacement)
        if (queue == null) {
            blocks.fastForEach { runReportingUncaught(it) }
        } else {
            queue.enqueue(holder, delegator) {
                blocks.fastForEach { block ->
                    if (isStanding && isAttached && nodeOrNull === delegator) block()
                }
            }
        }
    }
}

/** Reuses each owner's partition result for the same [DelegateEntries] instance within one modifier application. */
internal class DelegatePartitions {
    private val byOwner = IdentityHashMap<DelegatingNode<*>, Pair<DelegateEntries, ModifierPartition?>>()

    fun take(
        owner: DelegatingNode<*>,
        entries: DelegateEntries,
        partition: () -> ModifierPartition?,
    ): ModifierPartition? {
        val previous = byOwner[owner]
        return if (previous?.first === entries) {
            previous.second
        } else {
            partition().also { byOwner[owner] = entries to it }
        }
    }
}

/** Resolves parent elements in expanded chain order, with the supplied slot declarations following the chain. */
internal fun List<ChainEntry>.resolveChainParentDeclarations(slots: List<ParentElement>): ResolvedParentDeclarations =
    resolveParentDeclarations(
        buildList {
            this@resolveChainParentDeclarations.fastForEach { if (it.element is ParentElement) add(it.element) }
            addAll(slots)
        },
    )

/** Counts repeated declarations, including those that need no node, in one owner's namespace. */
internal fun claimOccurrences(elements: List<SwingModifier.Element>): IntArray? {
    var counter: OccurrenceCounter? = null
    var ordinals: IntArray? = null
    elements.fastForEachIndexed { index, entry ->
        val element = (entry as? UnneededElement)?.element ?: entry as? SwingModifier.NodeElement<*, *>
        if (element != null && element.repeats && !element.additive) {
            val repeats = counter ?: OccurrenceCounter().also { counter = it }
            val occurrence = if (!element.repeats || element.additive) 0 else repeats.next(element.key)
            if (occurrence != 0) {
                val recorded = ordinals ?: IntArray(elements.size).also { ordinals = it }
                recorded[index] = occurrence
            }
        }
    }
    return ordinals
}

internal fun <T> identitySet(): MutableSet<T> = Collections.newSetFromMap(IdentityHashMap(2))
