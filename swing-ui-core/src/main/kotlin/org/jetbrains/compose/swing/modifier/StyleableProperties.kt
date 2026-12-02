// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component

/**
 * The slots retained by a component while its modifier contributes properties, linked in the order the last resolve
 * wrote them. What one resolve needs lives in its [Resolution], so a component keeps only its slots between resolves.
 */
internal class StyleableProperties {
    private var head: Slot<*>? = null
    private var phase = Phase.Clean

    /** The resolve running, which contributing nodes write through; null between resolves. */
    private var resolution: Resolution? = null

    val isDirty: Boolean get() = phase == Phase.Dirty || phase == Phase.ResolvingDirty

    fun invalidate() {
        phase =
            when (phase) {
                Phase.Clean, Phase.Dirty -> Phase.Dirty
                Phase.Resolving, Phase.ResolvingDirty -> Phase.ResolvingDirty
            }
    }

    fun resolve(
        state: SwingModifierState,
        holder: SwingNodeHolder<*>,
    ) {
        if (phase != Phase.Dirty) return
        val resolution = Resolution(holder, holder.owner?.diagnostics).also { resolution = it }
        var finished = false
        try {
            do {
                phase = Phase.Resolving
                resolveOnce(state, resolution)
            } while (phase == Phase.ResolvingDirty)
            finished = true
        } finally {
            this.resolution = null
            // A failed resolve leaves its remaining writes undone, so the next one must run them.
            phase = if (finished) Phase.Clean else Phase.Dirty
        }
    }

    private fun resolveOnce(
        state: SwingModifierState,
        resolution: Resolution,
    ) {
        val current = state.current
        val holder = resolution.holder
        val component = resolution.component
        val diagnostics = resolution.diagnostics
        if (current.size == 0 || holder.modifierState !== state) {
            Snapshot.withoutReadObservation { resolution.releaseAll() }
            return
        }
        try {
            val collectProperties = resolution::collectNodeProperties
            current.forEachNode { element, node ->
                if (node.isAttached) {
                    // A delegate's writes are attributed to its delegator's node.
                    resolution.writer =
                        if (diagnostics != null) {
                            PropertyInfo.Writer(node, element.declaredElement, component)
                        } else {
                            null
                        }
                    node.visitInPlace(collectProperties)
                }
            }
            // A contributor that throws ends the resolve before the write.
            Snapshot.withoutReadObservation { resolution.write() }
        } catch (failure: StyleDelegateFailure) {
            Snapshot.withoutReadObservation { resolution.writeCollected(failure.original) }
            throw failure.original
        } finally {
            resolution.writer = null
            resolution.candidates.clear()
        }
    }

    /** Takes [slot] out of the list. */
    private fun remove(slot: Slot<*>) {
        if (head === slot) {
            head = slot.next
            return
        }
        var previous = head
        while (previous != null && previous.next !== slot) previous = previous.next
        previous?.next = slot.next
    }

    /** Links the slots in the order [written] wrote them, ahead of the slots no candidate reached. */
    private fun relink(written: List<Candidate<*>>) {
        val retained = ArrayList<Slot<*>>(0)
        head.forEachSlot { slot -> if (!written.fastAny { it.slot === slot }) retained.add(slot) }
        var newHead: Slot<*>? = null
        retained.fastForEachReversed {
            it.next = newHead
            newHead = it
        }
        written.fastForEachReversed {
            it.slot.next = newHead
            newHead = it.slot
        }
        this.head = newHead
    }

    private enum class Phase { Clean, Dirty, Resolving, ResolvingDirty }

    /** The scope one resolve gives its contributing nodes, dropped when the resolve ends. */
    private inner class Resolution(
        val holder: SwingNodeHolder<*>,
        val diagnostics: SwingCompositionDiagnostics?,
    ) : ComponentPropertyScope {
        val component: Component = holder.component
        var writer: PropertyInfo.Writer? = null
        val candidates = Candidates()

        /** Where each slot's last write is attributed; null while no diagnostics are installed. */
        val infos = diagnostics?.let { checkNotNull(holder.owner).propertyInfos }

        fun collectNodeProperties(node: SwingModifier.Node) {
            if (node !is PropertyModifierNode) return
            if (node is PropertyElement.Node) {
                // A descriptor declaration holds a constant value, so it reads no observable state.
                Snapshot.withoutReadObservation { with(node) { applyProperties() } }
                return
            }
            node.requireOwner().snapshotObserver.observeReadsIgnoringLocalMap(node, OnPropertyReadChanged) {
                with(node) { applyProperties() }
            }
        }

        override fun <V> set(
            property: ComponentPropertyDescriptor<*, V>,
            value: V,
        ) {
            candidates.contribute(slotFor(property), property, value, writer)
            holder.markDeclaredNodesChanged()
            property.overwritten.fastForEach { effect ->
                if (effect.handlesComponent(component.javaClass)) slotFor(effect)
            }
        }

        override fun <V> get(property: ComponentPropertyDescriptor<*, V>): V {
            property.checkTarget(component)
            return Snapshot.withoutReadObservation {
                val slot = existingSlot(property) ?: return@withoutReadObservation property.readOriginal(component)
                val candidate = candidates.candidateFor(slot)
                if (candidate != null) candidate.value else slot.original
            }
        }

        private fun <V> existingSlot(property: ComponentPropertyDescriptor<*, V>): Slot<V>? {
            // A slot is only ever stored under the descriptor it was created from.
            // Client-property descriptors for the same key share one value type.
            val slot =
                @Suppress("UNCHECKED_CAST")
                (head.findSlot(property.slotKey) as Slot<V>?)
            return slot
        }

        private fun <V> slotFor(property: ComponentPropertyDescriptor<*, V>): Slot<V> {
            property.checkTarget(component)
            return Snapshot.withoutReadObservation {
                existingSlot(property)
                    ?: Slot(property, property.readOriginal(component), head).also { head = it }
            }
        }

        /** Restores every slot, as no declaration contributes any more. */
        fun releaseAll() {
            val all = ArrayList<Slot<*>>(0)
            head.forEachSlot { all.add(it) }
            val failure = all.overwritersFirst().releaseEach()
            head = null
            failure?.let { throw it }
        }

        /**
         * Writes the candidates collected before a style's delegate failed with [failure], which the caller rethrows.
         * The walk stopped there, so no slot is known to have departed and none is released. A failing write is
         * suppressed on [failure].
         */
        fun writeCollected(failure: Throwable) {
            if (candidates.isEmpty()) return
            collectFailure(null) {
                candidates.write()
                relink(candidates)
            }?.let { failure.addSuppressed(it) }
        }

        /** Writes the candidates, once the slots no candidate holds any more are released. */
        fun write() {
            if (candidates.isEmpty()) {
                releaseAll()
                return
            }
            releaseDeparted()
            candidates.write()
            relink(candidates)
        }

        private fun releaseDeparted() {
            val departed = ArrayList<Slot<*>>(0)
            head.forEachSlot { if (!candidates.contributes(it) && it.hasDeparted(candidates)) departed.add(it) }
            val failure =
                departed.overwritersFirst().releaseEach { slot ->
                    // A contributing overwriter keeps the slot, holding the original, so its own departure restores it.
                    if (!candidates.fastAny { it.slot.overwrites(slot) }) remove(slot)
                    if (slot.owesRestore) {
                        candidates.fastForEach { if (slot.overlaps(it.slot)) it.forcesWrite = true }
                    }
                }
            if (failure != null) {
                candidates.fastForEach { if (it.forcesWrite) it.slot.forgetWrite() }
                throw failure
            }
        }

        private inline fun List<Slot<*>>.releaseEach(beforeRelease: (Slot<*>) -> Unit = {}): Throwable? {
            var failure: Throwable? = null
            fastForEach { slot ->
                beforeRelease(slot)
                if (slot.owesRestore) holder.markDeclaredNodesChanged()
                val released = collectFailure(null) { slot.release(component, diagnostics, infos?.get(slot)) }
                if (failure == null) failure = released
                infos?.remove(slot)
            }
            return failure
        }

        /** The values this resolve's declarations asked for, in the order they asked, written in that order. */
        inner class Candidates : ArrayList<Candidate<*>>(1) {
            fun <V> contribute(
                slot: Slot<V>,
                descriptor: ComponentPropertyDescriptor<*, V>,
                value: V,
                writer: PropertyInfo.Writer?,
            ) {
                val forcesWrite = slot.adopt(descriptor) || fastAny { it.slot === slot && it.forcesWrite }
                removeAll { it.slot === slot }
                add(Candidate(slot, value, writer).also { it.forcesWrite = forcesWrite })
            }

            fun contributes(slot: Slot<*>): Boolean = fastAny { it.slot === slot }

            fun <V> candidateFor(slot: Slot<V>): Candidate<V>? {
                val candidate = fastFirstOrNull { it.slot === slot }
                // A candidate is only ever made for its own slot, so it shares the slot's value type.
                val typed =
                    @Suppress("UNCHECKED_CAST")
                    (candidate as Candidate<V>?)
                return typed
            }

            fun write() {
                val failure =
                    collectFailure(null) {
                        if (markDue()) {
                            // The candidates no write makes due only engage; the rest follow their dependencies.
                            fastForEach { if (!it.forcesWrite) writeCandidate(it) }
                            dueInWriteOrder().fastForEach { writeCandidate(it) }
                        } else {
                            fastForEach { writeCandidate(it) }
                        }
                    }
                if (failure != null) {
                    // The next resolve starts without these candidates, so the slots must owe the write.
                    fastForEach { if (it.forcesWrite) it.slot.forgetWrite() }
                    throw failure
                }
            }

            /**
             * Marks for rewrite every candidate this resolve's writes make due, before any setter runs, and says
             * whether one of them is made due by another.
             */
            private fun markDue(): Boolean {
                var linked = false
                if (fastAny { with(it.slot.descriptor) { resets.isNotEmpty() || alsoOverwrites.isNotEmpty() } }) {
                    fastForEachIndexed { index, candidate ->
                        if (candidate.forcesWrite || candidate.needsWrite) {
                            candidate.forcesWrite = true
                        } else {
                            // Rewrites the later candidates this one now precedes, which it did not last resolve.
                            fastForEachIn(index + 1 until size) { later ->
                                val contends = candidate.slot.descriptor.contends(later.slot.descriptor)
                                if (contends && head.precedes(later.slot, candidate.slot)) later.forcesWrite = true
                            }
                        }
                    }
                    var grew = true
                    while (grew) {
                        grew = false
                        fastForEach { from ->
                            if (from.forcesWrite) {
                                fastForEach { to ->
                                    if (reach(from, to) != null) {
                                        linked = true
                                        grew = grew || !to.forcesWrite
                                        to.forcesWrite = true
                                    }
                                }
                            }
                        }
                    }
                }
                return linked
            }

            private fun <V> writeCandidate(candidate: Candidate<V>) {
                val slot = candidate.slot
                val failure =
                    collectFailure(null) {
                        val changed = slot.engage(candidate.value)
                        attribute(slot, candidate.writer)
                        if (changed || candidate.forcesWrite) {
                            slot.descriptor.overwritten.fastForEach { effect ->
                                val reached = head.findSlot(effect.slotKey)
                                if (reached != null && !contributes(reached) && reached.reach()) {
                                    attribute(reached, candidate.writer)
                                }
                            }
                            slot.write(component, candidate.value, diagnostics, infos?.get(slot))
                            candidate.forcesWrite = false
                        }
                    }
                if (failure != null) {
                    slot.descriptor.overwritten.fastForEach { head.findSlot(it.slotKey)?.forgetWrite() }
                    throw failure
                }
            }

            private fun attribute(
                slot: Slot<*>,
                writer: PropertyInfo.Writer?,
            ) {
                if (writer != null && infos != null) writer.attribute(slot, infos)
            }
        }
    }
}

/**
 * Carries the [original] failure of a style's delegate out of the property walk after the style collected its values,
 * so the resolve writes what it collected before the original failure propagates.
 */
internal class StyleDelegateFailure(
    original: Throwable,
) : RuntimeException(null, original, false, false) {
    val original: Throwable get() = checkNotNull(cause)
}

private val OnPropertyReadChanged: (SwingModifier.Node) -> Unit = { node ->
    node.holder?.let { holder ->
        checkNotNull(holder.modifierState).propertySlots().invalidate()
        holder.owner?.onRequestPropertyUpdate(holder)
    }
}

private inline fun Slot<*>?.forEachSlot(action: (Slot<*>) -> Unit) {
    var slot = this
    while (slot != null) {
        val next = slot.next
        action(slot)
        slot = next
    }
}

private fun Slot<*>?.findSlot(key: PropertySlotKey): Slot<*>? {
    var slot = this
    while (slot != null && slot.descriptor.slotKey != key) slot = slot.next
    return slot
}

/** Whether the list this heads holds [earlier] before [later]. */
private fun Slot<*>?.precedes(
    earlier: Slot<*>,
    later: Slot<*>,
): Boolean {
    var slot = this
    while (slot != null && slot !== earlier && slot !== later) slot = slot.next
    return slot === earlier
}

/** How a write by one candidate makes another due. */
private enum class Reach(
    val verb: String,
) {
    Resets("resets"),
    Overwrites("overwrites"),
}

/** How a write by [from] makes [to] due: by resetting it, or by overwriting it while [to] is declared later. */
private fun List<Candidate<*>>.reach(
    from: Candidate<*>,
    to: Candidate<*>,
): Reach? {
    val source = from.slot.descriptor
    val target = to.slot.descriptor
    return when {
        // Checked before the self-pair exclusion, so a candidate resetting its own slot reaches the cycle check.
        source.resets.fastAny { it.slotKey == target.slotKey } -> Reach.Resets

        from === to || indexOf(from) >= indexOf(to) -> null

        source.alsoOverwrites.fastAny { it.slotKey == target.slotKey } ||
            target.alsoOverwrites.fastAny { it.slotKey == source.slotKey } -> Reach.Overwrites

        else -> null
    }
}

/** The candidates marked for rewrite, each after every one that resets or overwrites it; ties by declaration order. */
private fun List<Candidate<*>>.dueInWriteOrder(): List<Candidate<*>> {
    val pending = ArrayList<Candidate<*>>(2)
    fastForEach { if (it.forcesWrite) pending.add(it) }
    val ordered = ArrayList<Candidate<*>>(pending.size)
    while (pending.isNotEmpty()) {
        val next = pending.fastFirstOrNull { candidate -> !pending.fastAny { reach(it, candidate) != null } }
        val due = checkNotNull(next) { cycleMessage(pending) }
        pending.remove(due)
        ordered.add(due)
    }
    return ordered
}

/** Names two properties of a cycle among [pending], each of which another of them makes due. */
private fun List<Candidate<*>>.cycleMessage(pending: List<Candidate<*>>): String {
    val walked = ArrayList<Candidate<*>>(2)
    var origin = pending[0]
    var target = origin
    while (!walked.contains(origin)) {
        walked.add(origin)
        target = origin
        origin = pending.first { reach(it, target) != null }
    }
    val forward = reach(origin, target)
    val backward = reach(target, origin)
    val bothReset = forward == Reach.Resets && backward == Reach.Resets
    val fix = if (bothReset) "one of the two resets" else "the reset or the overwrite"
    return "Property ${origin.slot.descriptor.name} ${forward?.verb} ${target.slot.descriptor.name}, which " +
        "${backward?.verb ?: "rewrites"} ${origin.slot.descriptor.name} back, so each rewrite would trigger the " +
        "other. Remove $fix."
}

/** The value one declaration asked a slot for in the running resolve. */
private class Candidate<V>(
    val slot: Slot<V>,
    val value: V,
    val writer: PropertyInfo.Writer?,
) {
    var forcesWrite = false

    val needsWrite: Boolean get() = slot.needsWrite(value)
}

/**
 * Orders every slot before the slots it overwrites, however many hops apart, so its restore cannot clobber theirs;
 * slots no other overwrites keep their order. Returns the receiver when no slot overwrites another.
 */
private fun List<Slot<*>>.overwritersFirst(): List<Slot<*>> {
    if (!fastAny { slot -> fastAny { slot !== it && slot.overwrites(it) } }) return this
    val pending = ArrayList(this)
    val ordered = ArrayList<Slot<*>>(size)
    while (pending.isNotEmpty()) {
        val next = pending.fastFirstOrNull { slot -> !pending.fastAny { it !== slot && it.overwrites(slot) } }
        // Slots that overwrite each other have no order to keep, so the earliest goes first.
        val due = next ?: pending[0]
        pending.remove(due)
        ordered.add(due)
    }
    return ordered
}

/** Holds the original through contributions and failed writes. */
internal class Slot<V>(
    descriptor: ComponentPropertyDescriptor<*, V>,
    val original: V,
    var next: Slot<*>?,
) {
    /** The descriptor that contributed last, which writes and restores the shared property. */
    var descriptor: ComponentPropertyDescriptor<*, V> = descriptor
        private set

    /** The value this library last asked the property to hold. The component's own value is never consulted. */
    private var lastWritten: V = original
    private var holding = Holding.Original

    private enum class Holding { Original, Reached, Unwritten, Written }

    val restorePolicy: RestorePolicy get() = descriptor.restorePolicy

    val owesRestore: Boolean get() = holding != Holding.Original && restorePolicy != RestorePolicy.None

    /** Whether this slot's last write was a declaration of its own, which its departure takes back. */
    val contributed: Boolean get() = holding == Holding.Unwritten || holding == Holding.Written

    /** Writes through [contributor] from now on, and says whether that changed the descriptor. */
    fun adopt(contributor: ComponentPropertyDescriptor<*, V>): Boolean {
        // A client-property descriptor is built from its key on each declaration and is the same property every time.
        if (descriptor === contributor || contributor.slotKey !is PropertySlotKey.Descriptor) return false
        descriptor = contributor
        return true
    }

    /** Whether a contribution of [value] differs from the last value written. */
    fun needsWrite(value: V): Boolean = holding != Holding.Written || !samePropertyValue(lastWritten, value)

    /** Takes a contribution of [value], and says whether it differs from the last value written. */
    fun engage(value: V): Boolean {
        if (holding == Holding.Original || holding == Holding.Reached) holding = Holding.Unwritten
        return needsWrite(value)
    }

    /** Notes that another setter wrote this property, and says whether that owes a restore. */
    fun reach(): Boolean {
        if (restorePolicy == RestorePolicy.None) return false
        if (holding == Holding.Original) holding = Holding.Reached
        return true
    }

    fun forgetWrite() {
        if (holding == Holding.Written) holding = Holding.Unwritten
    }

    fun write(
        component: Component,
        value: V,
        diagnostics: SwingCompositionDiagnostics?,
        info: PropertyInfo?,
    ) {
        forgetWrite()
        if (diagnostics == null) {
            descriptor.writeTo(component, value)
        } else {
            diagnostics.declaringProperty(checkNotNull(info), descriptor) {
                descriptor.writeTo(component, value)
            }
        }
        lastWritten = value
        holding = Holding.Written
    }

    private fun restore(
        component: Component,
        diagnostics: SwingCompositionDiagnostics?,
        info: PropertyInfo?,
    ) {
        if (diagnostics == null) {
            descriptor.writeTo(component, original)
        } else {
            diagnostics.restoringProperty(
                checkNotNull(info),
                descriptor,
                original,
                { descriptor.readAfterRestore(component, original) },
            ) { descriptor.writeTo(component, original) }
        }
    }

    fun release(
        component: Component,
        diagnostics: SwingCompositionDiagnostics?,
        info: PropertyInfo?,
    ) {
        try {
            if (owesRestore) {
                restore(component, diagnostics, info)
            } else if (diagnostics != null && holding != Holding.Original && restorePolicy == RestorePolicy.None) {
                diagnostics.releasingProperty(checkNotNull(info), descriptor)
            }
        } finally {
            holding = Holding.Original
        }
    }
}

/** Whether this slot's setter writes [other]'s property too. */
private fun Slot<*>.overwrites(other: Slot<*>): Boolean =
    descriptor.overwritten.fastAny { it.slotKey == other.descriptor.slotKey }

private fun Slot<*>.overlaps(other: Slot<*>): Boolean = overwrites(other) || other.overwrites(this)

// A slot only an overwriting contribution's write reached keeps its original while that contribution contributes.
private fun Slot<*>.hasDeparted(among: List<Candidate<*>>): Boolean =
    contributed || !among.fastAny { it.slot.overwrites(this) }

/** Identifies one installed declaration, even when its slots outlive its node. */
internal class PropertyInfo(
    override val component: Component,
    private val node: SwingModifier.Node,
    element: SwingModifier.Element,
) : ModifierInfo {
    /** The element the declaration last wrote with, which a departed node's declaration keeps. */
    override var modifier: SwingModifier.Element = element
        private set

    /** Names the declaration a contribution is attributed to; a slot keeps the first [PropertyInfo] built from it. */
    class Writer(
        private val node: SwingModifier.Node,
        private val element: SwingModifier.Element,
        private val component: Component,
    ) {
        fun attribute(
            slot: Slot<*>,
            infos: MutableMap<Slot<*>, PropertyInfo>,
        ) {
            val previous = infos[slot]
            if (previous != null && previous.isFor(node, component)) {
                previous.modifier = element
            } else {
                infos[slot] = PropertyInfo(component, node, element)
            }
        }
    }

    private fun isFor(
        node: SwingModifier.Node,
        component: Component,
    ): Boolean = this.node === node && this.component === component
}
