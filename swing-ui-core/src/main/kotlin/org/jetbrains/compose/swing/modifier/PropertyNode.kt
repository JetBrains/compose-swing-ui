// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.beans.PropertyChangeEvent
import java.beans.PropertyChangeListener

/**
 * A [SwingModifier.ComponentNode] for a single component property. On [onAttach] it captures the property's
 * pre-modifier value; on each apply it writes the latest value; on [onDetach] it
 * restores the captured value. [read] reads the current value (for capture) and [write] applies a value.
 *
 * This is the shape every appearance/layout/metadata/accessibility property element shares: capture
 * once, write the new value, restore on removal. The typed capture retains the original
 * value without casting it back through erasure. [SwingModifier.property] builds one of
 * these per declaration; a client property keyed by something other than a [ComponentPropertyDescriptor] (see
 * `clientProperty`) builds one directly, with no [rewriteOn] or [alsoOverwrites].
 *
 * For a property a component inherits from its parent when it declares none of its own - cursor, font,
 * background, foreground - [read] must return the component's *own* value, and `null` where the matching
 * `isXSet` is false.
 *
 * [rewriteOn] names a bean property whose announced change means the declared value may have been
 * overwritten; the node listens for it and writes the declared value again, unless a [rewriteOn] declaration
 * applied after this one made the change (see [PropertyRewrites]). [alsoOverwrites] names
 * properties this [write] lands on besides the one this node declares; each is captured beside the declared
 * one and put back after it, so its restore is the last write to reach it. Without that, a removal
 * leaves it wherever the declared property's restore left it, with no declaration naming it.
 *
 * Both are captured through the modifier's [PropertyCaptures], under [name] and under each overwritten
 * property's own [ComponentPropertyDescriptor.name] - which is what lets two different
 * [ComponentPropertyDescriptor] handles of one name, declared through two different records, share one capture.
 */
internal class PropertyNode<T : Component, V>(
    private val name: Any,
    private var read: (component: T) -> V,
    private var write: (component: T, value: V) -> Unit,
    private val rewriteOn: String? = null,
    private val alsoOverwrites: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
) : SwingModifier.ComponentNode<T>(),
    PropertyChangeListener {
    /** This declaration's shared original value. */
    private var capture: PropertyCaptures.Capture<*, *>? = null

    /** This record's captures of the properties [write] overwrites besides the one it declares. */
    private var overwrittenCaptures: List<PropertyCaptures.Capture<*, *>>? = null

    /** Write ordering shared by this component's property declarations, when [rewriteOn] is set. */
    private var rewrites: PropertyRewrites? = null

    /** This declaration's order in its most recent apply. Zero means it has not been applied. */
    private var sequence = 0L

    /** Repeats the most recent apply with its original value and declaration order. */
    private var reapply: (() -> Unit)? = null

    fun rebind(
        read: (component: T) -> V,
        write: (component: T, value: V) -> Unit,
    ) {
        this.read = read
        this.write = write
    }

    override fun onAttach() {
        val component = component
        // A node built outside the modifier machinery holds no state, which this refuses rather than
        // capturing nothing.
        val holder = checkNotNull(holder) { "A property node is attached by the modifier it belongs to" }
        val state = checkNotNull(holder.modifierState) { "A property node is attached by the modifier it belongs to" }
        val captures = state.captures()
        capture = captures.capture(name, component, read, write)
        overwrittenCaptures =
            if (alsoOverwrites.isEmpty()) {
                null
            } else {
                ArrayList<PropertyCaptures.Capture<*, *>>(alsoOverwrites.size).also { taken ->
                    alsoOverwrites.fastForEach { taken.add(it.captureOn(captures, component)) }
                }
            }
        rewriteOn?.let {
            rewrites = state.rewrites()
            sequence = 0L
            reapply = null
            component.addPropertyChangeListener(it, this)
        }
    }

    /**
     * Writes [value]; call from the owning element's `update` with its latest data. A listener on the
     * component that throws from the write is reported to the uncaught-exception handler instead of ending the
     * apply.
     */
    fun apply(value: V) {
        val component = component
        val rewrites = rewrites
        if (rewrites == null) {
            runReportingUncaught { write(component, value) }
            return
        }
        sequence = rewrites.sequenceForWrite(sequence)
        val written = {
            rewrites.enter(sequence)
            try {
                runReportingUncaught { write(component, value) }
            } finally {
                rewrites.exit()
            }
        }
        reapply = written
        written()
    }

    fun positionRewrite(ordering: PropertyRewrites) {
        if (sequence != 0L) sequence = ordering.next()
    }

    override fun propertyChange(event: PropertyChangeEvent) {
        val rewrites = rewrites ?: return
        if (rewrites.mayReapply(sequence)) reapply?.invoke()
    }

    override fun onDetach() {
        rewriteOn?.let { component.removePropertyChangeListener(it, this) }
        var first = collectFailure(null) { capture?.release() }
        overwrittenCaptures?.fastForEach { overwritten -> first = collectFailure(first) { overwritten.release() } }
        first?.let { throw it }
    }
}

/**
 * What each property a modifier writes held before any record of that modifier wrote it, captured once for
 * every record that writes it: the record declaring it, and each record whose own write lands on it besides
 * the property that record declares.
 *
 * The first of those records to attach captures the value. Capturing per record instead would read whatever
 * a sibling had already written wherever a record joins the modifier on a later pass, and put that back as if
 * it were the value the component came with.
 *
 * A property is named the way its record is keyed - a [ComponentPropertyDescriptor]'s
 * [ComponentPropertyDescriptor.name] for a bean property, including one declared through `alsoOverwrites`.
 * Client-property captures have a separate key type. The modifier's state holds the captures for one component.
 */
internal class PropertyCaptures {
    /** Captures shared by property key across all records of this component. */
    private val held = ArrayList<Capture<*, *>>(1)

    /**
     * Captures on first use, otherwise shares the existing capture without reading again.
     *
     * @param name the property identity the capture is shared under.
     * @param component the component whose property is captured.
     * @param read reads the property from [component].
     * @param write writes the property onto [component].
     */
    fun <T : Component, V> capture(
        name: Any,
        component: T,
        read: (component: T) -> V,
        write: (component: T, value: V) -> Unit,
    ): Capture<*, *> {
        val shared = held.fastFirstOrNull { it.name == name }
        if (shared != null) {
            shared.share()
            return shared
        }
        val live = read(component)
        val original = if (name is String) withHeldAxes(name, live) else live
        return Capture(this, name, component, original, write).also { held.add(it) }
    }

    fun find(name: String): Capture<*, *>? = held.fastFirstOrNull { it.name == name }

    /**
     * Takes each axis of a geometry composite - `size`, `location` or `bounds` - from the first capture of that
     * axis (`width`, `height`, `x`, `y`) where one is held, and from [live] otherwise. A composite read while
     * an axis declaration holds that axis's original would otherwise carry the value a sibling already wrote
     * there. Returns [live] itself when no axis changes, and any other property as it is.
     */
    fun <V> withHeldAxes(
        name: String,
        live: V,
    ): V =
        when {
            name == "size" && live is Dimension -> heldSize(live)
            name == "location" && live is Point -> heldLocation(live)
            name == "bounds" && live is Rectangle -> heldBounds(live)
            else -> live
        }

    private fun <S : Dimension> heldSize(live: S): S {
        val width = heldAxis("width", live.width)
        val height = heldAxis("height", live.height)
        if (width == live.width && height == live.height) return live
        return live.javaClass.cast(live.clone()).apply {
            this.width = width
            this.height = height
        }
    }

    private fun <P : Point> heldLocation(live: P): P {
        val x = heldAxis("x", live.x)
        val y = heldAxis("y", live.y)
        if (x == live.x && y == live.y) return live
        return live.javaClass.cast(live.clone()).apply {
            this.x = x
            this.y = y
        }
    }

    private fun <R : Rectangle> heldBounds(live: R): R {
        val x = heldAxis("x", live.x)
        val y = heldAxis("y", live.y)
        val width = heldAxis("width", live.width)
        val height = heldAxis("height", live.height)
        val moved = x != live.x || y != live.y
        val resized = width != live.width || height != live.height
        if (!moved && !resized) return live
        return live.javaClass.cast(live.clone()).apply {
            this.x = x
            this.y = y
            this.width = width
            this.height = height
        }
    }

    private fun heldAxis(
        name: String,
        live: Int,
    ): Int = find(name)?.original as? Int ?: live

    /** Removes a capture before its final restore can capture the property again. */
    private fun remove(capture: Capture<*, *>) {
        val index = held.indexOfFirst { it === capture }
        if (index >= 0) held.removeAt(index)
    }

    /** Retains a typed original value and the accessor that first captured it. */
    internal class Capture<T : Component, V>(
        /** The captures that remove this capture on its final release. */
        private val captures: PropertyCaptures,
        /** The shared property identity. */
        val name: Any,
        /** The component captured on first use. */
        private val component: T,
        /** The original value, including a legitimate null. */
        val original: V,
        /** The writer belonging to the first capture. */
        private val write: (T, V) -> Unit,
    ) {
        /** The number of declarations still sharing this original value. */
        private var users: Int = 1

        /** Adds another declaration without recapturing the property. */
        fun share() {
            users++
        }

        /** Removes the capture and restores the original once its last declaration releases it. */
        fun release() {
            if (--users != 0) return
            captures.remove(this)
            write(component, original)
        }
    }
}

/**
 * Tracks the application order of one component's `rewriteOn` declarations.
 *
 * During a `rewriteOn` declaration's write and any nested writes, only declarations applied after the latest
 * `rewriteOn` declaration that wrote may reapply their values. This order remains in effect until all nested writes
 * return because the component may deliver an earlier write's event after a later write returns. All declarations
 * may reapply their values for changes made outside these writes.
 */
internal class PropertyRewrites {
    /** The order assigned to the most recent apply. */
    private var last = 0L

    /** The number of active nested writes. */
    private var depth = 0

    /** The greatest declaration order written during active writes, or zero when no write is active. */
    private var latest = 0L

    private var preservingOrder = false

    /** Keeps installed positions during callback writes and their replays. */
    fun preservingOrder(write: (reposition: Boolean) -> Unit) {
        val previous = preservingOrder
        preservingOrder = true
        try {
            write(!previous && depth == 0)
        } finally {
            preservingOrder = previous
        }
    }

    fun sequenceForWrite(sequence: Long): Long = if (preservingOrder && sequence != 0L) sequence else next()

    fun reserve(count: Int): Long {
        val first = last + 1
        last += count
        return first
    }

    /** Assigns the next order to a declaration being applied. */
    fun next(): Long = ++last

    /**
     * Returns whether the declaration at [sequence] may reapply its value for the current change.
     * External changes qualify. During active writes, the declaration must have been applied after
     * the latest declaration that wrote; that declaration and earlier declarations do not qualify.
     *
     * @param sequence the order assigned to the declaration by [next].
     */
    fun mayReapply(sequence: Long): Boolean = latest < sequence

    /**
     * Begins a write for the declaration at [sequence]; every call is paired with [exit] in a `finally`. This
     * declaration and earlier declarations cannot reapply their values for synchronous change events. Later
     * declarations can reapply their values.
     *
     * @param sequence the order assigned to the declaration by [next].
     */
    fun enter(sequence: Long) {
        depth++
        if (sequence > latest) latest = sequence
    }

    /**
     * Ends a write begun by [enter]. The greatest order written remains in effect until this write and all
     * enclosing writes have exited.
     */
    fun exit() {
        if (--depth == 0) latest = 0L
    }
}

/** Applies a standalone list replacement at its position among the modifier's rewrite listeners. */
internal class CallbackPropertyWrites(
    private val state: SwingModifierState,
    private val source: SwingModifier.ComponentNode<*>,
) {
    fun write(
        table: StyleableProperties,
        elements: List<PropertyElement<*, *>>,
        mode: WriteMode,
    ) {
        val ordering =
            state.existingRewrites ?: if (elements.fastAny { it.rewriteEvent != null }) state.rewrites() else null

        fun apply(firstSequence: Long) {
            val affected = mutableSetOf<String>()
            if (table.resolve(elements, mode, affected = affected, firstSequence = firstSequence)) {
                state.refreshLocalConsumer(source, affected, updateSource = false)
            }
        }
        if (ordering == null) {
            apply(0L)
        } else {
            ordering.preservingOrder { reposition ->
                val records = state.records
                val first = if (reposition && records != null) position(records, ordering, elements) else 0L
                apply(first)
            }
        }
    }

    private fun position(
        records: NodeRecords,
        ordering: PropertyRewrites,
        elements: List<PropertyElement<*, *>>,
        style: StyleNode? = null,
    ): Long {
        var first = 0L
        (style?.applyingComponentRecords ?: records).fastForEach { record ->
            if (record is ComponentNodeRecord<*, *> && record.isAttached &&
                record.isStandingFor(ComponentNodeType, style)
            ) {
                val node = record.node
                node.declared?.positionRewrite(ordering)
                (node as? PropertyNode<*, *>)?.positionRewrite(ordering)
                val table = node.propertyDeclarations
                if (node === source) {
                    first = positionReplacement(checkNotNull(table), ordering, elements)
                } else {
                    table?.entries?.fastForEach { it.positionRewrite(ordering) }
                }
                if (node is StyleNode) {
                    val nested = position(records, ordering, elements, node)
                    if (nested != 0L) first = nested
                }
            }
        }
        return first
    }

    private fun positionReplacement(
        table: StyleableProperties,
        ordering: PropertyRewrites,
        incoming: List<PropertyElement<*, *>>,
    ): Long {
        val first = ordering.reserve(incoming.size)
        incoming.fastForEachIndexed { index, element ->
            table.entries?.getOrNull(table.findEntry(0, element))?.sequence = first + index
        }
        return first
    }
}

/** Resolves the value in effect immediately before a node's own property write. */
internal class PropertyLookup<V>(
    private val source: SwingModifier.ComponentNode<*>,
    private val descriptor: ComponentPropertyDescriptor<*, V>,
) {
    private var writer: ComponentNodeRecord<*, *>? = null
    private var listedWriter: PropertyElement<*, *>? = null

    fun read(): V? {
        val holder = checkNotNull(source.holder) { "Node is not attached" }
        val state = checkNotNull(holder.modifierState)
        state.visitComponentRecords(holder) { record ->
            if (record.node === source) return@visitComponentRecords true
            recordWriter(record)
            false
        }
        val name = descriptor.name
        val record = writer
        val value =
            when {
                record != null -> {
                    (listedWriter ?: record.element).declaredPropertyValue(name)
                }

                hasDirectWriterAtOrAfterSource(state, holder) -> {
                    null
                }

                else -> {
                    val captures = state.capturedProperties
                    val capture = captures?.find(name)
                    if (capture == null) {
                        val live = descriptor.readFrom(holder.component)
                        return captures?.withHeldAxes(name, live) ?: live
                    }
                    capture.original
                }
            }
        // The writer or capture stores the value under the descriptor's name, which fixes its type.
        @Suppress("UNCHECKED_CAST")
        return value as V?
    }

    private fun hasDirectWriterAtOrAfterSource(state: SwingModifierState, holder: SwingNodeHolder<*>): Boolean {
        var reachedSource = false
        state.visitComponentRecords(holder) { record ->
            if (record.node === source) reachedSource = true
            if (!reachedSource || record.pendingAttach || record.element.isClientProperty) {
                return@visitComponentRecords false
            }
            if (record.node !is PropertyNode<*, *> && descriptor.name in record.elementHeldProperties) return true
            false
        }
        return false
    }

    private fun recordWriter(record: ComponentNodeRecord<*, *>) {
        if (record.element.isClientProperty) return
        val listed = lastWriter(record.node.propertyDeclarations)
        if (listed != null || descriptor.name in record.elementHeldProperties) {
            writer = record
            listedWriter = listed?.element
        }
    }

    /** Finds the last attached declaration holding the name, including declarations that hold it as a companion. */
    private fun lastWriter(declarations: StyleableProperties?): PropertyEntry? {
        declarations?.entries?.fastForEachReversed { entry ->
            if (entry.attached && descriptor.name in entry.element.heldProperties) return entry
        }
        return null
    }
}

internal fun SwingModifierState.isDiffing(holder: SwingNodeHolder<*>): Boolean =
    holder.owner?.updateBatch?.diffingState === this

internal val ComponentNodeRecord<*, *>.managesPropertyList: Boolean
    get() = node !is StyleNode && node.propertyDeclarations != null

private val ComponentNodeRecord<*, *>.replaysListOnly: Boolean
    get() = managesPropertyList && !node.localReadChanged && elementHeldProperties.isEmpty()

internal val NodeRecord<*, *>?.declaresPropertyList: Boolean
    get() = this is ComponentNodeRecord<*, *> && node.propertyDeclarations?.hasEntries == true

/** Whether [element] equals the one this record holds and [mode] only asks its declared list to write again. */
internal fun NodeRecord<*, *>.replaysInPlace(
    element: SwingModifier.Element,
    mode: WriteMode,
): Boolean {
    val replays = mode.rewritesEqual && this is ComponentNodeRecord<*, *> && replaysListOnly
    val unchanged = !needsUpdate && this.element == element
    return replays && unchanged && reuse(element)
}

internal fun NodeRecord<*, *>.refreshOrReplay(
    target: Component,
    diagnostics: SwingCompositionDiagnostics?,
    mode: WriteMode,
    footprint: PropertyFootprint? = null,
): Boolean {
    if (mode.rewritesEqual && this is ComponentNodeRecord<*, *> && replaysListOnly) {
        node.propertyDeclarations?.refresh(mode, footprint)
        return false
    }
    return refresh(target, diagnostics, mode, footprint)
}

/** Replays the suffix before [source] starting at the first declaration holding a released name. */
internal fun SwingModifierState.reassertPropertiesBefore(
    source: SwingModifier.ComponentNode<*>,
    names: Set<String>,
    affected: MutableSet<String>? = null,
    footprint: PropertyFootprint? = null,
): Boolean {
    val holder = source.holder
    val standing = records?.fastFirstOrNull { it.isStanding && it.node === source }
    if (holder == null || standing == null) return false
    val diagnostics = holder.owner?.diagnostics
    var replaying = false
    visitComponentRecords(holder) { record ->
        val node = record.node
        if (node === source) return@visitComponentRecords true
        if (!replaying) {
            replaying =
                record.elementHeldProperties.any { it in names } ||
                node.propertyDeclarations?.holdsAny(names) == true
        }
        if (replaying && record.writesProperties) {
            if (node is StyleNode) {
                node.propertyDeclarations?.refresh(WriteMode.RewriteEqual)
            } else {
                record.refreshOrReplay(holder.component, diagnostics, WriteMode.RewriteEqual)
            }
            affected?.addAll(record.heldProperties)
            footprint?.add(record.heldProperties)
        }
        false
    }
    return replaying
}

private fun SwingModifierState.visitComponentRecords(
    holder: SwingNodeHolder<*>,
    stopAt: (ComponentNodeRecord<*, *>) -> Boolean,
) {
    val records = records ?: return
    val batch = holder.owner?.updateBatch
    val ordered = batch?.takeIf { it.diffingState === this }?.diffingRecords
    records.visitComponentRecords(ordered ?: records, null, stopAt)
}

private fun NodeRecords.visitComponentRecords(
    order: List<NodeRecord<*, *>?>,
    declaringNode: StyleNode?,
    stopAt: (ComponentNodeRecord<*, *>) -> Boolean,
): Boolean {
    order.fastForEach { record ->
        if (record is ComponentNodeRecord<*, *> && record.isAttached &&
            record.isStandingFor(ComponentNodeType, declaringNode)
        ) {
            val shouldStop =
                stopAt(record) ||
                    (record.node as? StyleNode)?.let { style ->
                        visitComponentRecords(style.applyingComponentRecords ?: this, style, stopAt)
                    } == true
            if (shouldStop) return true
        }
    }
    return false
}

/** Restores values a later modifier declaration still owns after a style's release of a property failed. */
internal fun SwingModifierState.reassertPropertiesAfter(source: SwingModifier.ComponentNode<*>) {
    val records = records ?: return
    val owner = source.holder?.owner
    val batch = owner?.updateBatch
    val ordered = batch?.takeIf { it.diffingState === this }?.diffingRecords
    val sourceRecord = records.fastFirstOrNull { it.isStanding && it.node === source } ?: return
    val declaringNode = sourceRecord.declaringNode
    val style = declaringNode as? StyleNode
    var passed = false
    val order = if (style == null) ordered else style.applyingComponentRecords
    (order ?: records).fastForEach { record ->
        if (record is ComponentNodeRecord<*, *> && record.isAttached &&
            record.isStandingFor(ComponentNodeType, declaringNode)
        ) {
            if (record === sourceRecord) {
                passed = true
            } else if (passed && record.writesProperties) {
                record.refreshOrReplay(source.component, owner?.diagnostics, WriteMode.RewriteEqual)
            }
        }
    }
}
