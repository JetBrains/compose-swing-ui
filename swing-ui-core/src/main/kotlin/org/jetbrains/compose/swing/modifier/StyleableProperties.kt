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
import java.awt.Component

/** The slots retained by a component while its modifier contributes properties. */
internal class StyleableProperties : ComponentPropertyScope {
    private val slots = Slots()
    var isDirty = false
        private set
    private var resolving = false
    private var state: SwingModifierState? = null
    private var component: Component? = null
    private var collectingNode: PropertyModifierNode? = null
    private var writer: PropertyInfo.Writer? = null

    fun invalidate() {
        isDirty = true
    }

    fun invalidateFromContributor() {
        check(collectingNode == null) { "Call invalidateProperties after applyProperties returns" }
        invalidate()
    }

    fun resolve(
        state: SwingModifierState,
        holder: SwingNodeHolder<*>,
    ) {
        if (resolving || !isDirty) return
        val diagnostics = holder.owner?.diagnostics
        resolving = true
        var finished = false
        try {
            while (isDirty) {
                isDirty = false
                resolveOnce(state, holder, diagnostics)
            }
            finished = true
        } finally {
            resolving = false
            // A failed resolve leaves its remaining writes undone, so the next one must run them.
            if (!finished) isDirty = true
        }
    }

    private fun resolveOnce(
        state: SwingModifierState,
        holder: SwingNodeHolder<*>,
        diagnostics: SwingCompositionDiagnostics?,
    ) {
        val records = state.records
        val component = holder.component
        if (records.isNullOrEmpty() || holder.modifierState !== state) {
            Snapshot.withoutReadObservation {
                val failure = slots.overwritersFirst().releaseEach(component, diagnostics, state)
                slots.clear()
                failure?.let { throw it }
            }
            return
        }
        this.state = state
        this.component = component
        try {
            records.visitAttachedRecords { collect(it, diagnostics) }
            Snapshot.withoutReadObservation { slots.write(component, diagnostics, state) }
        } finally {
            this.state = null
            this.component = null
            slots.clearContributions()
        }
    }

    private fun collect(
        record: NodeRecord<*, *>,
        diagnostics: SwingCompositionDiagnostics?,
    ) {
        val node = record.node
        if (node !is PropertyModifierNode) return
        if (diagnostics != null) writer = PropertyInfo.Writer(record, checkNotNull(component))
        collectingNode = node
        try {
            if (node is PropertyElement.Node) {
                // A descriptor declaration holds a constant value, so it reads no observable state.
                Snapshot.withoutReadObservation { with(node) { applyProperties() } }
            } else {
                node.requireOwner().snapshotObserver.observeReadsIgnoringLocalMap(
                    node,
                    OnPropertyReadChanged,
                    { with(node) { applyProperties() } },
                )
            }
        } finally {
            collectingNode = null
            writer = null
        }
    }

    override fun <V> set(
        property: ComponentPropertyDescriptor<*, V>,
        value: V,
    ) {
        checkNotNull(collectingNode) { "A property can only be contributed from applyProperties" }
        slots.contribute(checkNotNull(component), checkNotNull(state), property, value, writer)
    }

    override fun <V> get(property: ComponentPropertyDescriptor<*, V>): V {
        checkNotNull(collectingNode) { "A property can only be read from applyProperties" }
        return slots.read(checkNotNull(component), property)
    }
}

private val OnPropertyReadChanged: (SwingModifier.Node) -> Unit = { node ->
    node.holder?.let { holder ->
        checkNotNull(holder.modifierState).propertySlots().invalidate()
        holder.owner?.onRequestPropertyUpdate(holder)
    }
}

private class Slots : ArrayList<Slot<*>>(1) {
    private var nextPosition = 0
    private val slotWriter = SlotWriter(this)

    fun <V> contribute(
        component: Component,
        state: SwingModifierState,
        property: ComponentPropertyDescriptor<*, V>,
        value: V,
        writer: PropertyInfo.Writer?,
    ) {
        val slot = slotForContribution(component, property)
        slot.contribute(property, nextPosition++, value, writer)
        state.propertyUpdates.markDeclaredNodesChanged()
        property.overwritten.fastForEach { effect ->
            if (effect.handlesComponent(component.javaClass)) slotForContribution(component, effect)
        }
    }

    fun <V> read(
        component: Component,
        property: ComponentPropertyDescriptor<*, V>,
    ): V {
        property.checkTarget(component)
        return Snapshot.withoutReadObservation {
            val slot = existingSlot(property) ?: return@withoutReadObservation property.readOriginal(component)
            if (slot.isStanding) slot.pendingValue else slot.original
        }
    }

    fun findSlot(key: PropertySlotKey): Slot<*>? = fastFirstOrNull { it.descriptor.slotKey == key }

    private fun <V> existingSlot(property: ComponentPropertyDescriptor<*, V>): Slot<V>? {
        // A slot is only ever stored under the descriptor it was created from.
        // Client-property descriptors for the same key share one value type.
        val slot =
            @Suppress("UNCHECKED_CAST")
            (findSlot(property.slotKey) as Slot<V>?)
        return slot
    }

    private fun <V> slotForContribution(
        component: Component,
        property: ComponentPropertyDescriptor<*, V>,
    ): Slot<V> {
        property.checkTarget(component)
        return Snapshot.withoutReadObservation {
            existingSlot(property) ?: Slot(property, property.readOriginal(component)).also { add(it) }
        }
    }

    fun write(
        component: Component,
        diagnostics: SwingCompositionDiagnostics?,
        state: SwingModifierState,
    ) {
        if (nextPosition == 0) {
            val failure = overwritersFirst().releaseEach(component, diagnostics, state)
            clear()
            failure?.let { throw it }
            return
        }
        releaseDeparted(component, diagnostics, state)

        val standing = inContributionOrder()
        val hasOverwrites = standing.fastAny { it.isStanding && it.descriptor.alsoOverwrites.isNotEmpty() }
        standing.fastForEachIndexed { index, slot ->
            if (slot.isStanding) {
                val written = slotWriter.writeWithResets(component, diagnostics, standing, index)
                if (hasOverwrites) {
                    if (written) {
                        markLaterOverlapsAfterWrite(standing, index)
                    } else {
                        markLaterOverlapsAfterMove(standing, index)
                    }
                }
            }
        }
        standing.fastForEach { if (it.isStanding) it.keepPosition() }
    }

    private fun inContributionOrder(): List<Slot<*>> {
        // The original capture order also breaks ties between independent restores.
        var previous = -1
        fastForEach { slot ->
            if (slot.isStanding) {
                if (slot.pendingPosition < previous) {
                    val ordered = ArrayList<Slot<*>>(size)
                    fastForEach { if (it.isStanding) ordered.add(it) }
                    ordered.sortBy { it.pendingPosition }
                    return ordered
                }
                previous = slot.pendingPosition
            }
        }
        return this
    }

    /** Rewrites the later slots the write of the slot at [index] reached. */
    fun markLaterOverlapsAfterWrite(
        standing: List<Slot<*>>,
        index: Int,
    ) {
        val slot = standing[index]
        standing.fastForEachIn(index + 1 until standing.size) { later ->
            if (later.isStanding && slot.descriptor.contends(later.descriptor)) later.requireRewrite()
        }
    }

    /** Rewrites the later slots the slot at [index] now precedes, which it did not before this pass. */
    fun markLaterOverlapsAfterMove(
        standing: List<Slot<*>>,
        index: Int,
    ) {
        val slot = standing[index]
        standing.fastForEachIn(index + 1 until standing.size) { later ->
            val moved = slot.previousPosition > later.previousPosition
            if (later.isStanding && moved && slot.descriptor.contends(later.descriptor)) later.requireRewrite()
        }
    }

    private fun releaseDeparted(
        component: Component,
        diagnostics: SwingCompositionDiagnostics?,
        state: SwingModifierState,
    ) {
        val released = ArrayList<Slot<*>>(0)
        fastForEach { if (it.hasDeparted(this)) released.add(it) }
        val failure =
            released.overwritersFirst().releaseEach(component, diagnostics, state) { slot ->
                // A standing overwriter keeps the slot, holding the original, so its own departure restores it.
                if (!fastAny { it.isStanding && it.overwrites(slot) }) remove(slot)
                if (slot.owesRestore) {
                    fastForEach { standing ->
                        if (standing.isStanding && slot.overlaps(standing)) standing.requireRewrite()
                    }
                }
            }
        if (failure != null) {
            fastForEach { if (it.needsRewrite) it.forgetWrite() }
            throw failure
        }
    }

    fun clearContributions() {
        fastForEach { it.clearContribution() }
        nextPosition = 0
    }
}

/** Writes the contributions of one [Slots], and with each write the resets its setter names. */
private class SlotWriter(
    private val slots: Slots,
) {
    // A reset rewrite counts as a write of the reset slot, so the passed slots it now touches are rewritten too.
    fun writeWithResets(
        component: Component,
        diagnostics: SwingCompositionDiagnostics?,
        standing: List<Slot<*>>,
        index: Int,
    ): Boolean {
        val slot = standing[index]
        val written = writeContribution(component, diagnostics, slot)
        if (written) {
            slot.descriptor.resets.fastForEach { reset ->
                val resetIndex = standing.indexOfFirst { it.descriptor.slotKey == reset.slotKey }
                val resetSlot = standing.getOrNull(resetIndex)
                if (resetSlot != null && resetSlot.isStanding) {
                    resetSlot.requireRewrite()
                    writeContribution(component, diagnostics, resetSlot)
                    slots.markLaterOverlapsAfterWrite(standing, resetIndex)
                    for (passed in resetIndex + 1..index) {
                        val later = standing[passed]
                        if (later.isStanding && later.needsRewrite) {
                            writeContribution(component, diagnostics, later)
                            slots.markLaterOverlapsAfterWrite(standing, passed)
                        }
                    }
                }
            }
        }
        return written
    }

    private fun <V> writeContribution(
        component: Component,
        diagnostics: SwingCompositionDiagnostics?,
        slot: Slot<V>,
    ): Boolean {
        var written = false
        val failure =
            collectFailure(null) {
                if (slot.beginContribution()) {
                    slot.descriptor.overwritten.fastForEach { effect ->
                        slots.findSlot(effect.slotKey)?.attributeRestore(slot.pendingWriter)
                    }
                    slot.write(component, slot.pendingValue, diagnostics)
                    written = true
                }
            }
        if (failure != null) {
            slot.descriptor.overwritten.fastForEach { slots.findSlot(it.slotKey)?.forgetWrite() }
            throw failure
        }
        return written
    }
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

private inline fun List<Slot<*>>.releaseEach(
    component: Component,
    diagnostics: SwingCompositionDiagnostics?,
    state: SwingModifierState,
    beforeRelease: (Slot<*>) -> Unit = {},
): Throwable? {
    var failure: Throwable? = null
    fastForEach { slot ->
        beforeRelease(slot)
        if (slot.owesRestore) state.propertyUpdates.markDeclaredNodesChanged()
        failure = collectFailure(failure) { slot.release(component, diagnostics) }
    }
    return failure
}

/** Holds the original through contributions and failed writes. */
private class Slot<V>(
    descriptor: ComponentPropertyDescriptor<*, V>,
    val original: V,
) {
    /** The descriptor that contributed last, which writes and restores the shared property. */
    var descriptor: ComponentPropertyDescriptor<*, V> = descriptor
        private set
    private var lastInfo: PropertyInfo? = null
    private var hasWriter = false
    private var lastWritten: V = original
    private var hasWritten = false

    var pendingValue: V = original
        private set
    var pendingWriter: PropertyInfo.Writer? = null
        private set
    var pendingPosition = -1
        private set
    var needsRewrite = false
        private set
    val isStanding: Boolean get() = pendingPosition >= 0
    var previousPosition = -1
        private set

    fun contribute(
        contributor: ComponentPropertyDescriptor<*, V>,
        position: Int,
        value: V,
        writer: PropertyInfo.Writer?,
    ) {
        // A client-property descriptor is built from its key on each declaration and is the same property every time.
        if (descriptor !== contributor && contributor.slotKey is PropertySlotKey.Descriptor) {
            descriptor = contributor
            needsRewrite = true
        }
        pendingPosition = position
        pendingValue = value
        pendingWriter = writer
    }

    /** Remembers the position this pass contributed at, which the next pass compares its own against. */
    fun keepPosition() {
        previousPosition = pendingPosition
    }

    /** Makes the next write of a standing contribution run even where its value is unchanged. */
    fun requireRewrite() {
        needsRewrite = true
    }

    val restorePolicy: RestorePolicy get() = descriptor.restorePolicy

    val owesRestore: Boolean get() = hasWriter && restorePolicy != RestorePolicy.None

    fun forgetWrite() {
        hasWritten = false
    }

    fun beginContribution(): Boolean {
        hasWriter = true
        lastInfo = pendingWriter?.infoReusing(lastInfo)
        return needsRewrite || !hasWritten || !samePropertyValue(lastWritten, pendingValue)
    }

    fun clearContribution() {
        pendingValue = original
        pendingWriter = null
        pendingPosition = -1
        needsRewrite = false
    }

    fun attributeRestore(writer: PropertyInfo.Writer?) {
        if (!isStanding && restorePolicy != RestorePolicy.None) {
            hasWriter = true
            lastInfo = writer?.infoReusing(lastInfo)
        }
    }

    fun write(
        component: Component,
        value: V,
        diagnostics: SwingCompositionDiagnostics?,
    ) {
        forgetWrite()
        if (diagnostics == null) {
            descriptor.writeTo(component, value)
        } else {
            diagnostics.declaringProperty(checkNotNull(lastInfo), descriptor) {
                descriptor.writeTo(component, value)
            }
        }
        lastWritten = value
        hasWritten = true
        needsRewrite = false
    }

    private fun restore(
        component: Component,
        diagnostics: SwingCompositionDiagnostics?,
    ) {
        if (diagnostics == null) {
            descriptor.writeTo(component, original)
        } else {
            diagnostics.restoringProperty(
                checkNotNull(lastInfo),
                descriptor,
                original,
                { descriptor.readAfterRestore(component, original) },
            ) { descriptor.writeTo(component, original) }
        }
    }

    fun release(
        component: Component,
        diagnostics: SwingCompositionDiagnostics?,
    ) {
        try {
            if (owesRestore) {
                restore(component, diagnostics)
            } else if (diagnostics != null && hasWriter && restorePolicy == RestorePolicy.None) {
                diagnostics.releasingProperty(checkNotNull(lastInfo), descriptor)
            }
        } finally {
            previousPosition = -1
            hasWriter = false
            lastInfo = null
            forgetWrite()
        }
    }
}

/** Whether this slot's setter writes [other]'s property too. */
private fun Slot<*>.overwrites(other: Slot<*>): Boolean =
    descriptor.overwritten.fastAny { it.slotKey == other.descriptor.slotKey }

private fun Slot<*>.overlaps(other: Slot<*>): Boolean = overwrites(other) || other.overwrites(this)

// A slot only an overwriting contribution's write reached keeps its original while that contribution stands.
private fun Slot<*>.hasDeparted(among: List<Slot<*>>): Boolean =
    !isStanding && (previousPosition >= 0 || !among.fastAny { it.isStanding && it.overwrites(this) })

/** Identifies one installed declaration, even when its slots outlive its node record. */
internal class PropertyInfo(
    override val component: Component,
    private val record: NodeRecord<*, *>,
) : ModifierInfo {
    /** The record's current element, or the one it held when it was removed. */
    override val modifier: SwingModifier.Element get() = record.declaration

    /** Names the record a contribution is attributed to; a slot keeps the first [PropertyInfo] built from it. */
    class Writer(
        private val record: NodeRecord<*, *>,
        private val component: Component,
    ) {
        fun infoReusing(previous: PropertyInfo?): PropertyInfo =
            if (previous != null && previous.isFor(record, component)) previous else PropertyInfo(component, record)
    }

    private fun isFor(
        record: NodeRecord<*, *>,
        component: Component,
    ): Boolean = this.record === record && this.component === component
}
