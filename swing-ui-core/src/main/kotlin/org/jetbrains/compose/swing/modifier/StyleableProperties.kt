// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.watchRestore
import org.jetbrains.compose.swing.core.watchWrite
import org.jetbrains.compose.swing.util.fastAll
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component
import java.beans.PropertyChangeEvent
import java.beans.PropertyChangeListener

/** Retains descriptor declarations in their current write order. */
internal class StyleableProperties(
    private val owner: SwingModifier.ComponentNode<*>,
) {
    var activeUpdate: DeclaredPropertyUpdate? = null

    val heldProperties: Set<String>
        get() =
            buildSet {
                entries?.fastForEach { if (it.attached) addAll(it.element.heldProperties) }
            }

    private val held = HeldEntries()

    val entries: List<PropertyEntry>? get() = held.list
    private val size: Int get() = held.size

    fun resolve(
        incoming: List<PropertyElement<*, *>>,
        mode: WriteMode,
        within: PropertyFootprint? = null,
        affected: MutableSet<String>? = null,
        firstSequence: Long = 0L,
    ): Boolean {
        val previous = entries
        val released = releaseCaptures(incoming)
        if (within != null && released.isNotEmpty()) within.add(released)
        val replayFrom = replayAfterRelease(incoming, released, affected, within)
        var written = released.isNotEmpty()
        var rewriting = mode.rewritesEqual
        incoming.fastForEachIndexed { i, element ->
            val previousEntry = previous?.getOrNull(i)
            val entry = placeEntry(i, element)
            if (i == replayFrom || previousEntry !== entry) rewriting = true
            val writes = rewriting || entry.mustWrite(element, mode)
            val replays = within?.overlaps(element.heldProperties) == true
            val registrationChanged = entry.rebind(element)
            val changed = writes || registrationChanged
            if (changed || replays) {
                affected?.addAll(element.heldProperties)
                val sequence = if (firstSequence == 0L) 0L else firstSequence + i
                if (entry.attached) entry.write(sequence) else entry.attach(sequence)
                if (changed) within?.add(element.heldProperties)
            }
            if (changed) {
                written = true
                rewriting = true
            }
        }
        return written
    }

    fun resolveProperties(
        incoming: List<ComponentProperty<*>>,
        mode: WriteMode,
        within: PropertyFootprint? = null,
    ): Boolean = resolve(incoming.toElements(null), mode, within)

    private fun replayAfterRelease(
        incoming: List<PropertyElement<*, *>>,
        released: Set<String>,
        affected: MutableSet<String>?,
        footprint: PropertyFootprint?,
    ): Int {
        affected?.addAll(released)
        return when {
            released.isEmpty() -> {
                -1
            }

            owner.reassertReleased(released, affected, footprint) -> {
                0
            }

            else -> {
                incoming.fastForEachIndexed { index, element ->
                    if (element.heldProperties.any { it in released }) return index
                }
                -1
            }
        }
    }

    private fun releaseCaptures(incoming: List<PropertyElement<*, *>>): Set<String> {
        val departed = detachDeparted(incoming)
        val released = reconcileCaptures(incoming)
        return if (released.isEmpty()) departed else departed + released
    }

    fun findEntry(
        from: Int,
        element: PropertyElement<*, *>,
    ): Int {
        var found = from
        while (found < size && held[found].element.key != element.key) found++
        return found
    }

    private fun placeEntry(
        index: Int,
        element: PropertyElement<*, *>,
    ): PropertyEntry {
        if (index == size) return PropertyEntry(owner, element).also(held::append)
        val found = findEntry(index, element)
        val appended = found == size
        val entry = if (appended) PropertyEntry(owner, element) else held[found]
        if (appended || found != index) {
            val standing = entries.orEmpty()
            held.store(
                ArrayList<PropertyEntry>(standing.size + 1).apply {
                    standing.fastForEach { add(it) }
                    if (!appended) removeAt(found)
                    add(index, entry)
                },
            )
        }
        return entry
    }

    private fun reconcileCaptures(incoming: List<PropertyElement<*, *>>): Set<String> {
        val standing = entries ?: return emptySet()
        var released = emptySet<String>()
        incoming.fastForEachIndexed { index, element ->
            val found = if (standing.getOrNull(index)?.element?.name == element.name) index else findEntry(0, element)
            val names = standing.getOrNull(found)?.reconcileCaptures(element).orEmpty()
            if (names.isNotEmpty()) released += names
        }
        return released
    }

    private fun detachDeparted(incoming: List<PropertyElement<*, *>>): Set<String> {
        val standing = entries ?: return emptySet()
        var released: Set<String>? = null
        var failure: Throwable? = null
        var index = standing.size
        standing.fastForEachReversed { entry ->
            val i = --index
            // An unchanged restyle keeps each entry at its index, so the same-position key skips the search.
            val key = entry.element.key
            if ((i < incoming.size && incoming[i].key == key) || incoming.any { it.key == key }) {
                return@fastForEachReversed
            }
            released = released?.plus(entry.element.heldProperties) ?: entry.element.heldProperties
            failure = collectFailure(failure) { entry.detach() }
            held.store(entries.orEmpty().toMutableList().also { it.removeAt(i) })
        }
        failure?.let { thrown ->
            collectFailure(thrown) { owner.reassertReleased(released.orEmpty()) }
            throw thrown
        }
        return released.orEmpty()
    }

    /**
     * Writes the attached entries again where [mode] rewrites equal declarations. With a [footprint], only the
     * entries holding one of its properties are written, in declared order, each adding its own.
     */
    inline fun refresh(
        mode: WriteMode,
        footprint: PropertyFootprint? = null,
        onWrite: (PropertyElement<*, *>) -> Unit = {},
    ) {
        val entries = entries ?: return
        if (!mode.rewritesEqual) return
        entries.fastForEach { entry ->
            if (entry.attached) {
                val element = entry.element
                if (footprint == null || footprint.overlaps(element.heldProperties)) {
                    entry.write()
                    onWrite(element)
                }
            }
        }
    }

    /** Whether an attached entry holds one of [names]. */
    fun holdsAny(names: Set<String>): Boolean =
        entries?.fastAny { entry -> entry.attached && entry.element.heldProperties.any { it in names } } == true

    fun detach() {
        val entries = entries ?: return
        var failure: Throwable? = null
        entries.fastForEachReversed { entry -> failure = collectFailure(failure) { entry.detach() } }
        failure?.let { throw it }
    }
}

/** Holds a single entry bare; a list exists only for two or more. */
private class HeldEntries {
    private var sole: PropertyEntry? = null
    private var several: EntryList? = null

    val list: List<PropertyEntry>? get() = several?.entries ?: sole?.let(::listOf)
    val size: Int get() = several?.entries?.size ?: if (sole != null) 1 else 0

    operator fun get(index: Int): PropertyEntry = several?.entries?.get(index) ?: checkNotNull(sole)

    fun append(entry: PropertyEntry) {
        val list = several?.entries
        val first = sole
        if (list != null) {
            list.add(entry)
        } else if (first == null) {
            sole = entry
        } else {
            several = EntryList(arrayListOf(first, entry))
            sole = null
        }
    }

    fun store(list: MutableList<PropertyEntry>) {
        sole = list.singleOrNull()
        several = if (list.size > 1) EntryList(list) else null
    }

    @JvmInline
    private value class EntryList(
        val entries: MutableList<PropertyEntry>,
    )
}

/** Carries replay requirements through a node's update or a standalone declaration. */
internal class DeclaredPropertyUpdate(
    private val table: StyleableProperties,
) {
    private var replayFootprint: PropertyFootprint? = null

    private var pendingMode: WriteMode? = null
    private var declaring = false
    private var queuedFootprint: PropertyFootprint? = null
    private var pendingDeclarations: ArrayDeque<List<PropertyElement<*, *>>>? = null
    var isUpdating: Boolean = false
        private set

    inline fun during(
        mode: WriteMode,
        footprint: PropertyFootprint?,
        block: () -> Boolean,
    ): Boolean {
        val previous = pendingMode
        val wasUpdating = isUpdating
        val previousFootprint = replayFootprint
        pendingMode = mode
        isUpdating = true
        replayFootprint = footprint
        try {
            val changed = block()
            if (pendingMode != null) replay(mode)
            return changed
        } finally {
            pendingMode = previous
            isUpdating = wasUpdating
            replayFootprint = previousFootprint
        }
    }

    private fun replay(mode: WriteMode) {
        val footprint = replayFootprint
        replayFootprint = null
        table.refresh(mode, footprint)
    }

    /** Takes the write mode and footprint a declaration made now carries, which the caller applies later. */
    fun stage(elements: List<PropertyElement<*, *>>): StagedProperties {
        val staged = StagedProperties(elements, pendingMode ?: WriteMode.ReuseEqual, replayFootprint)
        pendingMode = null
        replayFootprint = null
        return staged
    }

    /** A declaration made during a replacement is queued and applied after the current replacement succeeds. */
    fun declare(
        elements: List<PropertyElement<*, *>>,
        callbacks: CallbackPropertyWrites?,
    ) {
        if (declaring) {
            val pending =
                pendingDeclarations ?: ArrayDeque<List<PropertyElement<*, *>>>().also {
                    pendingDeclarations = it
                }
            pending.addLast(elements)
            return
        }
        replacing(callbacks) {
            replace(elements, callbacks)
        }
    }

    fun resolveStaged(
        elements: List<PropertyElement<*, *>>,
        mode: WriteMode,
        footprint: PropertyFootprint?,
    ): Boolean =
        replacing(null) {
            queuedFootprint = footprint
            table.resolve(elements, mode, footprint)
        }

    private inline fun <R> replacing(
        callbacks: CallbackPropertyWrites?,
        replaceFirst: () -> R,
    ): R {
        declaring = true
        try {
            val result = replaceFirst()
            val pending = pendingDeclarations
            while (pending?.isNotEmpty() == true) {
                replace(pending.removeFirst(), callbacks)
            }
            return result
        } finally {
            pendingDeclarations = null
            queuedFootprint = null
            declaring = false
        }
    }

    private fun replace(
        elements: List<PropertyElement<*, *>>,
        callbacks: CallbackPropertyWrites?,
    ) {
        val mode = pendingMode ?: WriteMode.ReuseEqual
        pendingMode = null
        // A replacement queued during an event replay writes under that event's footprint and adds to it.
        val footprint = replayFootprint ?: queuedFootprint
        replayFootprint = null
        queuedFootprint = footprint
        if (callbacks == null) {
            val writeMode = if (footprint == null) mode else WriteMode.ReuseEqual
            table.resolve(elements, writeMode, footprint)
        } else {
            callbacks.write(table, elements, mode)
        }
    }

    companion object {
        inline fun <R> withTable(
            table: StyleableProperties,
            block: (DeclaredPropertyUpdate) -> R,
        ): R {
            val active = table.activeUpdate
            if (active != null) return block(active)
            val update = DeclaredPropertyUpdate(table)
            table.activeUpdate = update
            try {
                return block(update)
            } finally {
                table.activeUpdate = null
            }
        }
    }
}

/** A declared list a delegating node applies once its departing delegates have detached. */
internal class StagedProperties(
    val elements: List<PropertyElement<*, *>>,
    val mode: WriteMode,
    val footprint: PropertyFootprint?,
) {
    /** The list [later] declares, applied under the mode and footprint this declaration took first. */
    fun replacedBy(later: StagedProperties): StagedProperties = StagedProperties(later.elements, mode, footprint)
}

/**
 * Builds the elements this list declares, refusing a repeated name, and an unsupported [component] where one is
 * given.
 */
internal fun List<ComponentProperty<*>>.toElements(
    component: Component?,
    standing: List<PropertyEntry>? = null,
): List<PropertyElement<*, *>> {
    val elements = ArrayList<PropertyElement<*, *>>(size)
    if (standing != null) elements.addStandingPrefix(this, standing, component)
    if (elements.isEmpty() && isNotEmpty()) elements.addElementOf(first(), component)
    if (elements.size == size) return elements

    val names = HashSet<String>(size)
    elements.fastForEach { names.add(it.name) }
    fastForEachIn(elements.size until size) { property ->
        require(names.add(property.descriptor.name)) {
            "Property ${property.descriptor.name} is declared more than once. Declare each property once."
        }
        elements.addElementOf(property, component)
    }
    return elements
}

/** Standing names are unique, so a prefix that keeps the standing order needs no name check. */
private fun MutableList<PropertyElement<*, *>>.addStandingPrefix(
    incoming: List<ComponentProperty<*>>,
    standing: List<PropertyEntry>,
    component: Component?,
) {
    incoming.fastForEachIndexed { index, property ->
        val previous = standing.getOrNull(index)?.element
        if (previous == null || previous.name != property.descriptor.name) return
        if (previous.matches(property)) {
            if (component != null) previous.checkTarget(component)
            add(previous)
        } else {
            addElementOf(property, component)
        }
    }
}

private fun PropertyElement<*, *>.matches(property: ComponentProperty<*>): Boolean {
    val sameWriter = descriptor === property.descriptor && rewriteEvent == property.rewriteOn
    val sameRestores = restores == property.restores && alsoOverwrites == property.alsoOverwrites
    return sameWriter && sameRestores && value === property.value
}

private fun <V> MutableList<PropertyElement<*, *>>.addElementOf(
    property: ComponentProperty<V>,
    component: Component?,
) {
    addTyped(property.descriptor, property, component)
}

private fun <T : Component, V> MutableList<PropertyElement<*, *>>.addTyped(
    descriptor: ComponentPropertyDescriptor<T, V>,
    property: ComponentProperty<V>,
    component: Component?,
) {
    val element =
        PropertyElement(
            descriptor,
            property.value,
            property.restores,
            property.rewriteOn,
            property.alsoOverwrites.toList(),
        )
    if (component != null) element.checkTarget(component)
    add(element)
}

/** Whether [incoming] must be written over the held element under [mode]; call before [PropertyEntry.rebind]. */
private fun PropertyEntry.mustWrite(
    incoming: PropertyElement<*, *>,
    mode: WriteMode,
): Boolean = !attached || needsWrite || mode.writes(element, incoming) || !element.hasSameOptions(incoming)

/** Holds a component declaration's original values until it leaves the component. */
internal class PropertyEntry(
    private val owner: SwingModifier.ComponentNode<*>,
    element: PropertyElement<*, *>,
) : PropertyChangeListener,
    ModifierInfo {
    var element: PropertyElement<*, *> = element
        private set
    override val component: Component get() = owner.component
    override val modifier: SwingModifier.NodeElement<*, *> get() = element
    private var capture: PropertyCaptures.Capture<*, *>? = null
    private var overwritten: Array<PropertyCaptures.Capture<*, *>?>? = null
    private val hasCaptures: Boolean get() = capture != null || overwritten != null
    var attached = false
        private set
    private var rewrites: PropertyRewrites? = null
    private var registeredEvent: String? = null
    var sequence = 0L
    var needsWrite = false
        private set

    fun rebind(element: PropertyElement<*, *>): Boolean {
        this.element = element
        return attached && updateRegistration(element.rewriteEvent)
    }

    fun reconcileCaptures(element: PropertyElement<*, *>): Set<String> {
        val released =
            if (attached && !PropertyCaptureMatching.declaresSameCaptures(this.element, element)) {
                reconcileOverwritten(element)
            } else {
                null
            } ?: return emptySet()
        var failure: Throwable? = null
        val names = mutableSetOf<String>()
        released.fastForEach { held ->
            val name = held.name
            if (name is String && PropertyCaptureMatching.retains(this.element, held)) names.add(name)
            failure = collectFailure(failure) { held.release() }
        }
        failure?.let { thrown ->
            collectFailure(thrown) { owner.reassertReleased(names) }
            throw thrown
        }
        return names
    }

    private fun reconcileOverwritten(element: PropertyElement<*, *>): List<PropertyCaptures.Capture<*, *>>? {
        val previous = overwritten
        val retainedCount = PropertyCaptureMatching.retainedCount(previous, element)
        val addedCount = PropertyCaptureMatching.addedCount(previous, element)
        if (retainedCount == (previous?.size ?: 0) && addedCount == 0) return null
        val additional =
            if (retainedCount + addedCount == 0) {
                null
            } else {
                arrayOfNulls<PropertyCaptures.Capture<*, *>>(retainedCount + addedCount)
            }
        var size = 0
        var released: List<PropertyCaptures.Capture<*, *>>? = null
        if (previous != null) {
            previous.asList().fastForEach { capture ->
                val held = capture ?: return@fastForEach
                if (PropertyCaptureMatching.retains(element, held)) {
                    checkNotNull(additional)[size++] = held
                } else {
                    released = released.orEmpty() + held
                }
            }
        }
        captureAdditional(element, previous, additional, size)
        overwritten = additional
        return released
    }

    private fun captureAdditional(
        element: PropertyElement<*, *>,
        previous: Array<PropertyCaptures.Capture<*, *>?>?,
        additional: Array<PropertyCaptures.Capture<*, *>?>?,
        retainedCount: Int,
    ) {
        val holder = checkNotNull(owner.holder)
        var size = retainedCount
        val failure =
            collectFailure(null) {
                element.alsoOverwrites.fastForEach { descriptor ->
                    if (!PropertyCaptureMatching.hasCapture(previous, descriptor.name)) {
                        checkNotNull(additional)[size++] =
                            descriptor.captureOn(checkNotNull(holder.modifierState).captures(), holder.component)
                    }
                }
            }
        if (failure != null) {
            additional?.asList()?.fastForEachIn(retainedCount until size) { held ->
                collectFailure(failure) { held?.release() }
            }
            throw failure
        }
    }

    private fun updateRegistration(name: String?): Boolean {
        if (registeredEvent == name) return false
        val holder = checkNotNull(owner.holder)
        registeredEvent?.let { holder.component.removePropertyChangeListener(it, this) }
        registeredEvent = null
        rewrites = null
        sequence = 0L
        name?.let {
            rewrites = checkNotNull(holder.modifierState).rewrites()
            holder.component.addPropertyChangeListener(it, this)
            registeredEvent = it
        }
        return true
    }

    fun positionRewrite(ordering: PropertyRewrites) {
        if (rewrites != null) sequence = ordering.next()
    }

    fun attach(position: Long) {
        val holder = checkNotNull(owner.holder)
        val component = holder.component
        val state = checkNotNull(holder.modifierState)
        val failure =
            collectFailure(null) {
                capture = element.capture(component, state.captures())
                val descriptors = element.alsoOverwrites
                if (descriptors.isNotEmpty()) {
                    val additional = arrayOfNulls<PropertyCaptures.Capture<*, *>>(descriptors.size)
                    overwritten = additional
                    descriptors.fastForEachIndexed { index, descriptor ->
                        additional[index] = descriptor.captureOn(state.captures(), component)
                    }
                }
                updateRegistration(element.rewriteEvent)
                attached = true
            }
        if (failure != null) {
            collectFailure(failure) { detach() }
            throw failure
        }
        write(position)
    }

    fun write(position: Long = 0L) {
        val holder = checkNotNull(owner.holder)
        holder.declaration.flushLayout()
        needsWrite = true
        holder.owner?.diagnostics.watchWrite(this) {
            val ordering = rewrites
            if (ordering == null) {
                element.writeTo(holder.component)
            } else {
                sequence = if (position == 0L) ordering.sequenceForWrite(sequence) else position
                writeOrdered(ordering, holder.component)
            }
        }
        needsWrite = false
    }

    /** Writes the element at [sequence] in [ordering]; a synchronous change event answers only a later declaration. */
    private fun writeOrdered(
        ordering: PropertyRewrites,
        component: Component,
    ) {
        ordering.enter(sequence)
        try {
            element.writeTo(component)
        } finally {
            ordering.exit()
        }
    }

    override fun propertyChange(event: PropertyChangeEvent) {
        val ordering = rewrites ?: return
        if (ordering.mayReapply(sequence)) {
            val holder = checkNotNull(owner.holder)
            writeOrdered(ordering, holder.component)
        }
    }

    fun detach() {
        if (!attached && !hasCaptures && rewrites == null) return
        val holder = checkNotNull(owner.holder)
        attached = false
        var failure: Throwable? = null
        val name = registeredEvent
        registeredEvent = null
        rewrites = null
        if (name != null) {
            failure = collectFailure(failure) { holder.component.removePropertyChangeListener(name, this) }
        }
        holder.owner?.diagnostics.watchRestore(this) {
            val primary = capture
            capture = null
            failure = collectFailure(failure) { primary?.release() }
            val additional = overwritten
            overwritten = null
            additional?.asList()?.fastForEach { held ->
                failure = collectFailure(failure) { held?.release() }
            }
            failure?.let { throw it }
        }
    }
}

/** Compares companion captures by property name. Declaration equality also requires the same order. */
private object PropertyCaptureMatching {
    fun declaresSameCaptures(
        held: PropertyElement<*, *>,
        element: PropertyElement<*, *>,
    ): Boolean {
        val previous = held.alsoOverwrites
        val incoming = element.alsoOverwrites
        var index = 0
        return previous.size == incoming.size && incoming.fastAll { previous[index++].name == it.name }
    }

    fun retains(
        element: PropertyElement<*, *>,
        held: PropertyCaptures.Capture<*, *>?,
    ): Boolean = held != null && element.alsoOverwrites.fastAny { it.name == held.name }

    fun hasCapture(
        previous: Array<PropertyCaptures.Capture<*, *>?>?,
        name: String,
    ): Boolean {
        var index = 0
        while (previous != null && index < previous.size) {
            if (previous[index++]?.name == name) return true
        }
        return false
    }

    fun retainedCount(
        previous: Array<PropertyCaptures.Capture<*, *>?>?,
        element: PropertyElement<*, *>,
    ): Int = previous?.count { retains(element, it) } ?: 0

    fun addedCount(
        previous: Array<PropertyCaptures.Capture<*, *>?>?,
        element: PropertyElement<*, *>,
    ): Int {
        var count = 0
        element.alsoOverwrites.fastForEach { descriptor ->
            if (!hasCapture(previous, descriptor.name)) count++
        }
        return count
    }
}

/** Begins replay at the first earlier declaration holding a released name. */
private fun SwingModifier.ComponentNode<*>.reassertReleased(
    names: Set<String>,
    affected: MutableSet<String>? = null,
    footprint: PropertyFootprint? = null,
): Boolean = holder?.modifierState?.reassertPropertiesBefore(this, names, affected, footprint) == true
