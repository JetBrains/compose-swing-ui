// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.hasIdleRetiring
import org.jetbrains.compose.swing.node.recheckDemand

/**
 * Diffs [modifier] onto this node unless the slots take it in place, which is what [linearDiff] answers -
 * and, for the part of a modifier that is read live rather than applied, is what hands the pass's own over.
 *
 * The two questions are not the same one asked twice. A modifier reaching here is one the caller declared
 * anew - a callback rebuilt for this pass is enough to make it that - and what this asks is whether applying
 * it takes more than writing each changed slot its new element.
 *
 * A node with no modifier state yet has applied no modifier, so its first declaration diffs; a node
 * whose state was reset - released, reused, parked - is in that same position and rebuilds from scratch. A node
 * whose last diff threw partway diffs its next declaration too. A node whose use of its
 * component ended, such as one another node took the component from, writes nothing.
 */
internal fun SwingNodeHolder<*>.applyDeclaredModifier(modifier: SwingModifier) {
    val state = modifierState
    if (usedUp || (state == null && applyFirstEmptyModifier(modifier))) return
    var probe: DemandProbe? = null
    if (state != null) {
        val demand = ModifierDemand(this)
        var success = false
        var needsDeclaredNodes = false
        val handed =
            state.writeModifier { before ->
                if (before == null) return@writeModifier null
                val plan = linearDiff(before, modifier, LinearDiff.Checking, demand)
                if (plan.aborted) return@writeModifier null
                if (plan.hasWrites) {
                    declaration.duringLayoutPass {
                        needsDeclaredNodes =
                            linearDiff(before, modifier, LinearDiff.Writing, ModifierDemand(this)).needsDeclaredNodes
                    }
                }
                success = true
                modifier
            }
        probe = demand.probe
        if (success) {
            if (state.hasIdleRetiring()) recheckDemand()
            settleDelegateDeclarations(demandProbe = probe)
            notifyDeclaredNodes(needsDeclaredNodes, handed)
            return
        }
    }
    applyModifierDiff(modifier, demandProbe = probe)
}

private fun SwingNodeHolder<*>.applyFirstEmptyModifier(modifier: SwingModifier): Boolean {
    val empty = modifier === SwingModifier && declaredSlot == null && declaration.hasEmptyModifierLayout
    if (!empty || owner?.implicitProvidersOrNull?.isEmpty == false) return false
    val state = SwingModifierState()
    modifierState = state
    state.writeModifier { modifier }
    return true
}

/**
 * What [linearDiff] has paired so far: the next physical record position [nextRecordIndex], whether the diff
 * [aborted], so no slot past that point is asked, and whether a slot it wrote holds a node the holder's
 * [DeclaredNodesListener] needs ([needsDeclaredNodes]), which hands the nodes over once the walk ends.
 */
@JvmInline
private value class LinearDiff private constructor(
    private val bits: Int,
) {
    inline val nextRecordIndex: Int get() = (bits and Int.MAX_VALUE) ushr RECORD_INDEX_SHIFT

    inline val needsDeclaredNodes: Boolean get() = bits and NEEDS_DECLARED_NODES != 0

    inline val aborted: Boolean get() = bits < 0

    inline val hasWrites: Boolean get() = bits and HAS_WRITES != 0

    inline val checking: Boolean get() = bits and CHECKING != 0

    /**
     * One more record matched; [needsDeclaredNodes] where its write holds a node the listener needs, and from then
     * on.
     */
    fun next(
        nextRecordIndex: Int,
        needsDeclaredNodes: Boolean = false,
    ): LinearDiff =
        LinearDiff(
            (nextRecordIndex shl RECORD_INDEX_SHIFT) or
                (bits and (NEEDS_DECLARED_NODES or HAS_WRITES or CHECKING)) or
                (if (needsDeclaredNodes) NEEDS_DECLARED_NODES else 0),
        )

    fun withWrite(): LinearDiff = LinearDiff(bits or HAS_WRITES)

    /** The walk parting ways here, keeping [needsDeclaredNodes]. */
    fun abort(): LinearDiff = LinearDiff(bits or Int.MIN_VALUE)

    companion object {
        private const val NEEDS_DECLARED_NODES: Int = 1
        private const val HAS_WRITES: Int = 2
        private const val CHECKING: Int = 4
        private const val RECORD_INDEX_SHIFT: Int = 3

        /** The walk that only checks that every write can be made in place. */
        inline val Checking: LinearDiff get() = LinearDiff(CHECKING)

        /** The walk that writes. */
        inline val Writing: LinearDiff get() = LinearDiff(0)
    }
}

/**
 * Walks [applied] and [next] in lockstep from [diff], handing the slot behind each element of [applied] the
 * element [next] declares in its place, and answers how far it paired them, [aborted][LinearDiff.aborted] as soon as
 * the two modifiers differ in a way only the diff can apply. The diff that follows pairs every element with its slot
 * by key and by position, reusing as it goes.
 *
 * An element holding a record is paired with the next standing positional or repeated record. This walk follows
 * [SwingModifier.foldIn], so the records it reaches in order are the chain's. The full diff replays later
 * property writers after a changed writer. A repeated component record at the end of the chain can write
 * in place when it follows an unchanged prefix and has no later records to replay.
 *
 * The checking walk adopts equal value elements without writing their nodes. Writes wait until the entire walk
 * succeeds. An aborted walk leaves departures and writes to the full diff, including the target check before
 * any new node is created.
 */
private fun SwingNodeHolder<*>.linearDiff(
    applied: SwingModifier,
    next: SwingModifier,
    diff: LinearDiff,
    demand: ModifierDemand,
    last: Boolean = true,
): LinearDiff {
    demand.encounter(next)
    return when {
        applied is CombinedSwingModifier && next is CombinedSwingModifier -> {
            val outer = linearDiff(applied.outer, next.outer, diff, demand, last = false)
            if (outer.aborted) outer else linearDiff(applied.inner, next.inner, outer, demand, last)
        }

        applied is SwingModifier.Element && applied.matchesInOrder && next is SwingModifier.Element -> {
            diffElement(applied, next, diff, demand, last)
        }

        else -> {
            if (applied == next) diff else diff.abort()
        }
    }
}

/**
 * Hands [next] to the next positional or repeated record from [LinearDiff.nextRecordIndex]. The record must hold
 * [applied] and match the incoming slot and occurrence. The write flushes pending layout changes before
 * calling the node.
 */
private fun SwingNodeHolder<*>.diffElement(
    applied: SwingModifier.Element,
    next: SwingModifier.Element,
    diff: LinearDiff,
    demand: ModifierDemand,
    last: Boolean,
): LinearDiff {
    val records = modifierState?.records
    val repeated = applied.repeatsByOccurrence
    val nextRecordIndex = records.nextIndexFrom(diff.nextRecordIndex, repeated)
    val record = records?.getOrNull(nextRecordIndex)
    return when {
        record == null -> {
            if (demand.canReuseDormant(applied, next, diff.checking, last)) diff else diff.abort()
        }

        !diff.checking && record.element === next -> {
            diff.next(nextRecordIndex + 1)
        }

        !record.declares(applied, next) -> {
            diff.abort()
        }

        repeated && record is ComponentNodeRecord<*, *> && record.occurrence != demand.occurrence -> {
            diff.abort()
        }

        applied === next -> {
            diff.next(nextRecordIndex + 1)
        }

        diff.checking -> {
            val lastRecordAfterUnchangedPrefix = last && !diff.hasWrites && nextRecordIndex == records.lastIndex
            checkRecord(record, next, diff.next(nextRecordIndex + 1), demand, lastRecordAfterUnchangedPrefix)
        }

        else -> {
            val changes = writeInPlace(record, next)
            diff.next(checkNotNull(records).indexAfter(record, nextRecordIndex), changes.needsDeclaredNodes)
        }
    }
}

/** Answers [advanced], with the layout write it needs, where [record] can take [next] in the checking walk. */
private fun SwingNodeHolder<*>.checkRecord(
    record: NodeRecord<*, *>,
    next: SwingModifier.Element,
    advanced: LinearDiff,
    demand: ModifierDemand,
    lastRecordAfterUnchangedPrefix: Boolean,
): LinearDiff {
    val canWriteLastRepeatedRecord =
        lastRecordAfterUnchangedPrefix && record is ComponentNodeRecord<*, *> && record.repeated && record.demanded
    val liveCallback =
        if (next is SwingModifier.NodeElement<*, *>) {
            if (!next.targetType.isInstance(component)) return advanced.abort()
            next.liveCallback
        } else {
            false
        }
    return when {
        !liveCallback && record.reuse(next) -> {
            advanced
        }

        (canWriteLastRepeatedRecord || canWriteInPlace(record, next)) && demand.keepsDemand(record, next) -> {
            advanced.withWrite()
        }

        else -> {
            advanced.abort()
        }
    }
}

private val SwingModifier.Element.matchesInOrder: Boolean
    get() = isPositionalElement || (this is SwingModifier.NodeElement<*, *> && repeats)

private val SwingModifier.repeatsByOccurrence: Boolean
    get() = this is SwingModifier.NodeElement<*, *> && !additive && repeats

private fun NodeRecords?.nextIndexFrom(
    from: Int,
    repeated: Boolean,
): Int =
    when {
        this == null -> 0
        repeated -> nextRepeatedIndex(from)
        else -> nextPositionalIndex(from)
    }

private fun NodeRecords.nextRepeatedIndex(from: Int): Int {
    val end = size
    repeat(end - from) { offset ->
        val index = from + offset
        val record = this[index]
        if (record.repeated && record.isStandingFor(ComponentNodeType, null)) return index
    }
    return end
}

/** Whether this record holds [applied] and can take [next] in the same slot. */
private fun NodeRecord<*, *>.declares(
    applied: SwingModifier.Element,
    next: SwingModifier.Element,
): Boolean =
    element === applied && next.matchesInOrder && NodeRecord.canUpdate(this, next) &&
        (next !is SwingModifier.NodeElement<*, *> || next.sharesSlotWith(this))

private fun SwingNodeHolder<*>.writeInPlace(
    record: NodeRecord<*, *>,
    next: SwingModifier.Element,
): ModifierChanges {
    if (record.reuse(next)) return ModifierChanges.None
    val invalidates = record.updateTo(next, owner?.diagnostics, WriteMode.ReuseEqual)
    return record.updateChanges(this, invalidates)
}

private fun SwingNodeHolder<*>.canWriteInPlace(
    record: NodeRecord<*, *>,
    next: SwingModifier.Element,
): Boolean =
    when (next) {
        is SwingModifier.NodeElement<*, *> -> {
            // An empty list can start writing when its element changes.
            val canDeclareList = record is ComponentNodeRecord<*, *> && record.managesPropertyList
            !record.writesProperties && !next.writesComponentProperties && !canDeclareList &&
                record.node.delegatingNode == null
        }

        is ParentLayoutNodeElement<*> -> {
            record is ParentLayoutNodeRecord && declaration.own.canWriteInPlace(record, next)
        }

        else -> {
            false
        }
    }
