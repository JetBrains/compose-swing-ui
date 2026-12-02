// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.style.StyleElement
import org.jetbrains.compose.swing.style.collectsNothingUnder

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
    if (usedUp) return
    val state = modifierState
    if (state != null) {
        var success = false
        var needsDeclaredNodes = false
        val handed =
            state.writeModifier { before ->
                if (before == null) return@writeModifier null
                val plan = linearDiff(before, modifier, LinearDiff.Checking)
                if (plan.aborted) return@writeModifier null
                if (plan.hasWrites) {
                    declaration.duringLayoutPass {
                        needsDeclaredNodes = linearDiff(before, modifier, LinearDiff.Writing).needsDeclaredNodes
                    }
                }
                success = true
                modifier
            }
        if (success) {
            notifyDeclaredNodes(needsDeclaredNodes, handed)
            return
        }
    }
    applyModifierDiff(modifier)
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

    /** The same position, [needsDeclaredNodes] from here on where the last write holds a node the listener needs. */
    fun withNeedsDeclaredNodes(needsDeclaredNodes: Boolean): LinearDiff =
        LinearDiff(bits or (if (needsDeclaredNodes) NEEDS_DECLARED_NODES else 0))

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
 * An element holding a record is paired with the next standing positional record. This walk follows
 * [SwingModifier.foldIn], so the records it reaches in order are the chain's. A record that writes a property goes
 * through the full diff, which writes the later property writers again.
 *
 * The checking walk adopts equal value elements without writing their nodes. Writes wait until the entire walk
 * succeeds. An aborted walk leaves departures and writes to the full diff, including the target check before
 * any new node is created.
 */
private fun SwingNodeHolder<*>.linearDiff(
    applied: SwingModifier,
    next: SwingModifier,
    diff: LinearDiff,
    last: Boolean = true,
): LinearDiff =
    when {
        applied is CombinedSwingModifier && next is CombinedSwingModifier -> {
            val outer = linearDiff(applied.outer, next.outer, diff, last = false)
            if (outer.aborted) outer else linearDiff(applied.inner, next.inner, outer, last)
        }

        last && applied is StyleElement<*, *> && next is StyleElement<*, *> && applied != next -> {
            reuseLastStyle(applied, next, diff)
        }

        applied is SwingModifier.Element && applied.isPositionalElement && next is SwingModifier.Element -> {
            diffElement(applied, next, diff)
        }

        else -> {
            if (applied == next) diff else diff.abort()
        }
    }

/**
 * Hands [next] the slot of [applied], the last element of the chain, in place. Nothing keyed is written after the
 * last element, so the slot is written as the diff would write it. A declaration that held no slot because it could
 * collect nothing is reused while [next] can collect nothing either. Answers [LinearDiff.aborted] where the node
 * holds more than one style slot or the slot holds another element.
 */
private fun SwingNodeHolder<*>.reuseLastStyle(
    applied: StyleElement<*, *>,
    next: StyleElement<*, *>,
    diff: LinearDiff,
): LinearDiff {
    val state = modifierState
    val record = state?.records?.get(ComponentNodeType, null, applied.key)
    return when {
        state == null || next.key != applied.key || state.firstStyle?.nextStyle != null ||
            !next.kind.requiredType.isInstance(component) -> {
            diff.abort()
        }

        record == null -> {
            if (next.collectsNothingUnder(this)) diff else diff.abort()
        }

        record.element !== applied || !NodeRecord.canUpdate(record, next) -> {
            diff.abort()
        }

        diff.checking -> {
            diff.withWrite()
        }

        else -> {
            diff.withNeedsDeclaredNodes(record.updateTo(next, component, owner?.diagnostics, WriteMode.ReuseEqual))
        }
    }
}

/**
 * Hands [next] to the next positional record from [LinearDiff.nextRecordIndex], where [applied] is the element it
 * holds. The record reuses an element that declares what [applied] does, and is written in place with one of its own
 * class where it writes no property. Answers
 * [LinearDiff.aborted] where the record holds another element, or where [next] is of another class. A component
 * record flushes preceding layout changes when it writes. Reused records leave them pending. The holder's
 * [DeclaredNodesListener] receives its nodes once the walk ends.
 */
private fun SwingNodeHolder<*>.diffElement(
    applied: SwingModifier.Element,
    next: SwingModifier.Element,
    diff: LinearDiff,
): LinearDiff {
    val records = modifierState?.records
    val nextRecordIndex = records?.nextPositionalIndex(diff.nextRecordIndex) ?: 0
    val record = records?.getOrNull(nextRecordIndex)
    return when {
        record == null -> {
            diff.abort()
        }

        !diff.checking && record.element === next -> {
            diff.next(nextRecordIndex + 1)
        }

        !record.declares(applied, next) -> {
            diff.abort()
        }

        applied === next -> {
            diff.next(nextRecordIndex + 1)
        }

        diff.checking -> {
            checkRecord(record, next, diff.next(nextRecordIndex + 1))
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
): LinearDiff {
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

        canWriteInPlace(record, next) -> {
            advanced.withWrite()
        }

        else -> {
            advanced.abort()
        }
    }
}

/** Whether this record holds [applied] and can take [next], a positional element of its class. */
private fun NodeRecord<*, *>.declares(
    applied: SwingModifier.Element,
    next: SwingModifier.Element,
): Boolean = element === applied && next.isPositionalElement && NodeRecord.canUpdate(this, next)

private fun SwingNodeHolder<*>.writeInPlace(
    record: NodeRecord<*, *>,
    next: SwingModifier.Element,
): ModifierChanges {
    if (record.reuse(next)) return ModifierChanges.None
    val invalidates = record.updateTo(next, component, owner?.diagnostics, WriteMode.ReuseEqual)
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
            !record.writesProperties && !next.writesComponentProperties && !canDeclareList
        }

        is ParentLayoutNodeElement<*> -> {
            record is ParentLayoutNodeRecord && declaration.own.canWriteInPlace(record, next)
        }

        else -> {
            false
        }
    }
