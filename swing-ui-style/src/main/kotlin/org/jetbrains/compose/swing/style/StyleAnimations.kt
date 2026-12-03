/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Adapted from androidx.compose.foundation.style.StyleAnimations (androidx.compose.foundation:foundation).
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.swing.animation.core.Animatable
import org.jetbrains.compose.swing.animation.core.AnimationSpec
import org.jetbrains.compose.swing.animation.core.spring
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import java.awt.Color
import java.awt.Component
import java.awt.Font
import javax.swing.plaf.ColorUIResource
import javax.swing.plaf.UIResource

internal val DefaultSpringSpec: AnimationSpec<Float> = spring()

/** What a style node offers its animation table: its scope, the value below it, and its frame and idle signals. */
internal interface AnimationHost {
    var animations: StyleAnimations?

    /** The scope the progress runs in; cancelled once the node detaches. */
    val scope: CoroutineScope

    /** The value [descriptor] shows without the node, or `null` where it is not known. */
    fun <V> valueBelow(descriptor: ComponentPropertyDescriptor<*, V>): V?

    /** Applies the frame and replaces any custom or layout declarations that settled. */
    fun frame(
        settled: Boolean,
        refreshElements: Boolean,
        refreshLayout: Boolean,
    )

    /** Releases the settled controller so the node can be removed if its demand ended. */
    fun animationsSettled(animations: StyleAnimations)
}

/** The value of a property that has no declaration at all, as opposed to a declaration of `null`. */
internal object Undeclared

/** The specs of an `animate` block. */
internal class AnimationSpecs(
    val to: AnimationSpec<Float>,
    val from: AnimationSpec<Float>,
)

/** The values of one interpolating property, erased. */
internal typealias ErasedInterpolation = (start: Any, stop: Any, fraction: Float) -> Any

/**
 * The animated keys and the non-default specs of one resolve. The outgoing resolve's spec takes precedence
 * over a default spring.
 */
internal class AnimationWrites {
    // Each buffer is a shared empty collection until its first write replaces it with a mutable one.
    var animating: Set<Any> = emptySet()
        private set
    var singlePropertyKey: String? = null
        private set
    var toSpecs: Map<Any, AnimationSpec<Float>> = emptyMap()
        private set
    var fromSpecs: Map<Any, AnimationSpec<Float>> = emptyMap()
        private set
    var interpolations: Map<String, ErasedInterpolation> = emptyMap()
        private set

    fun writeInterpolation(
        key: String,
        interpolate: ErasedInterpolation?,
    ) {
        val written =
            interpolations as? MutableMap ?: HashMap<String, ErasedInterpolation>().also { interpolations = it }
        if (interpolate == null) written -= key else written[key] = interpolate
    }

    fun write(
        key: Any,
        specs: AnimationSpecs,
    ) {
        val keys = animating as? MutableSet ?: LinkedHashSet<Any>().also { animating = it }
        if (keys.add(key)) singlePropertyKey = if (keys.size == 1) key as? String else null
        if (specs.to == DefaultSpringSpec) {
            (toSpecs as? MutableMap)?.remove(key)
        } else {
            val to = toSpecs as? MutableMap ?: HashMap<Any, AnimationSpec<Float>>().also { toSpecs = it }
            to[key] = specs.to
        }
        if (specs.from == DefaultSpringSpec) {
            (fromSpecs as? MutableMap)?.remove(key)
        } else {
            val from = fromSpecs as? MutableMap ?: HashMap<Any, AnimationSpec<Float>>().also { fromSpecs = it }
            from[key] = specs.from
        }
    }
}

/** Whether a run is advancing, has a new target, or is waiting to start that target. */
internal enum class EntryState { Running, Changed, Interrupted }

/**
 * One animated property: its start and end, the progress between them and the job that runs it. The values are those
 * of a [ComponentProperty], or the element of a custom property, or [Undeclared].
 */
internal class AnimationEntry(
    val key: Any,
    var spec: AnimationSpec<Float>,
    var start: Any?,
    var end: Any?,
) {
    /** The declaration the property is written as, or `null` for an element. */
    var template: ComponentProperty<Any?>? = null

    /** How the property interpolates, or `null` where it does not. */
    var interpolate: ErasedInterpolation? = null

    /** The style property behind a local, or `null` where the entry is no local. */
    var localProperty: SwingStyleProperty<*>? = null

    var state = EntryState.Changed
    var slot = -1
    var finished = false
        private set
    var failure: Throwable? = null
        private set
    private var job: Job? = null
    private val progress = Animatable(0f)
    private var continuous = false

    /** Whether the property is no longer declared by the style, so it leaves toward the value below the node. */
    var exiting = false

    val customElement: Boolean
        get() = start is ElementEndpoint || end is ElementEndpoint
    val layoutElement: Boolean get() = start is ParentLayoutElement || end is ParentLayoutElement

    /** Restarts the entry from [shownNow] toward [target], as a change continues from the value on screen. */
    fun retarget(
        shownNow: Any?,
        target: Any?,
    ) {
        start = shownNow
        end = target
        continuous = canInterpolate(shownNow, target)
        finished = false
        failure = null
    }

    /** The value at the current progress, or the start for a discrete change. */
    fun shown(host: AnimationHost): Any? = shownValue(target(host))

    private fun shownValue(to: Any?): Any? {
        val from = start
        val interpolation = if (continuous) interpolate else null
        if (interpolation == null || from == null || to == null) return from
        val fraction = if (state == EntryState.Interrupted) 0f else progress.value
        val value = interpolation(from, to, fraction)
        return if (from is Color && value is Color && (from is UIResource) != (value is UIResource)) {
            value.withOwnershipOf(from, to.javaClass)
        } else {
            value
        }
    }

    private fun target(host: AnimationHost) =
        if (exiting) {
            val to = template?.let { host.valueBelow(it.descriptor) } ?: Undeclared
            if (!sameValue(end, to)) {
                end = to
                continuous = canInterpolate(start, to)
            }
            to
        } else {
            end
        }

    private fun canInterpolate(
        from: Any?,
        to: Any?,
    ): Boolean =
        when {
            from == null || to == null || from === Undeclared || to === Undeclared -> false
            customElement || interpolate == null -> false
            from is Font && to is Font && interpolate === FontInterpolation -> from.deriveFont(to.size2D) == to
            else -> from != to
        }

    /** Keeps the existing declaration when its value is equal to this frame's. */
    fun shownProperty(
        host: AnimationHost,
        current: ComponentProperty<*>?,
    ): ComponentProperty<*>? {
        val to = target(host)
        if (!continuous) return current
        return template?.let { declared ->
            val value = shownValue(to)
            if (current?.let { declared.sameOptions(it) && sameValue(value, it.value) } == true) {
                current
            } else {
                ComponentProperty(
                    declared.descriptor,
                    value,
                    declared.restores,
                    declared.rewriteOn,
                    declared.alsoOverwrites,
                )
            }
        }
    }

    /** Runs the progress under [spec] on the node's frame clock, carrying the velocity of the run it replaces. */
    fun launch(
        scope: CoroutineScope,
        clock: BroadcastFrameClock,
        onFinished: (AnimationEntry) -> Unit,
    ) {
        val velocity = progress.velocity
        job?.cancel()
        job =
            scope.launch(clock) {
                if (state == EntryState.Interrupted) state = EntryState.Running
                val failed =
                    runCatching {
                        progress.snapTo(0f)
                        progress.animateTo(1f, animationSpec = spec, initialVelocity = velocity)
                    }.exceptionOrNull()
                if (failed is CancellationException) throw failed
                finish(failed)
                onFinished(this@AnimationEntry)
            }
    }

    fun finish(failed: Throwable? = null) {
        failure = failed
        finished = true
    }

    /** Stops the run. */
    fun close() {
        job?.cancel()
        job = null
    }
}

private fun Color.withOwnershipOf(
    from: Color,
    targetType: Class<*>,
): Color {
    val resource = from is UIResource
    val colorType = if (resource) ColorUIResource::class.java else Color::class.java
    // A custom color may only accept its own subtype. Use a frame this property can write.
    val canRetainOwnership =
        from.javaClass.isAssignableFrom(colorType) ||
            targetType.isAssignableFrom(colorType) ||
            javaClass.isAssignableFrom(colorType)
    return when {
        !canRetainOwnership -> from
        resource -> ColorUIResource(this)
        else -> Color(rgb, true)
    }
}

/**
 * The animations of one style node, as androidx's `StyleAnimations` holds the ones of a style resolver, keyed by the
 * name of the property or the key of the element. It confines itself to the EDT with its node.
 *
 * A record per resolve starts, restarts and settles the entries; the node then asks for the lists it declares, in
 * which an animated entry shows its frame value and an entry whose property left the style stays at its old position.
 */
internal class StyleAnimations private constructor(
    private val host: AnimationHost,
) {
    private val entries = LinkedHashMap<Any, AnimationEntry>()
    var slots: AnimationSlots? = null
        private set
    private var frames: AnimationFrames? = null

    /** Whether no entry is running or waiting to settle. */
    fun isEmpty(): Boolean = entries.isEmpty()

    private fun startRuns(
        before: StyleCollection,
        active: Map<*, AnimationEntry>,
    ) {
        if (slots == null) slots = AnimationSlots(active, host, before)
        val driver = frames ?: AnimationFrames(host, ::showFrame).also { frames = it }
        active.values.forEach { entry ->
            if (entry.state == EntryState.Changed) {
                entry.state = EntryState.Interrupted
                entry.launch(host.scope, driver.clock, driver::finished)
            }
        }
        driver.start()
    }

    private class Recording(
        private val host: AnimationHost,
        private val component: Component,
        private val beforeTargets: AnimationTargets,
        private val targets: AnimationTargets,
    ) {
        private val before = beforeTargets.collection
        private val collected = targets.collection
        private val beforeWrites = before.animation
        private val writes = collected.animation

        fun record() {
            val animating = writes?.animating.orEmpty()
            val beforeAnimating = beforeWrites?.animating.orEmpty()
            animating.forEach { record(it) }
            beforeAnimating.forEach { if (it !in animating) record(it) }
            val controller = host.animations ?: return
            val active = controller.entries
            active.values.forEach {
                if (it.key !in animating && it.key !in beforeAnimating) record(it.key)
            }
            if (active.isNotEmpty()) controller.startRuns(before, active)
        }

        private fun record(key: Any) {
            val from = beforeTargets.target(key)
            val to = targets.target(key)
            val entry = host.animations?.entries?.get(key)
            if (entry?.exiting == true && to === Undeclared) return
            val changed = !sameValue(from, to)
            val interpolationSource = if (to === Undeclared) before else collected
            val interpolation = (key as? String)?.let { interpolationSource.interpolation(it) }
            val respecified = isRespecified(key)
            val carried = entry?.spec?.takeUnless { changed || respecified }
            val spec = carried ?: resolveSpec(key)
            if (entry == null) {
                if (changed) insert(key, spec, from, to, interpolation)
            } else if (changed || entry.spec != spec || entry.interpolate !== interpolation) {
                restart(entry, spec, to, interpolation)
            }
        }

        /** Takes [spec], [interpolation] and the target [to] for a running [entry], from what is on screen now. */
        private fun restart(
            entry: AnimationEntry,
            spec: AnimationSpec<Float>,
            to: Any?,
            interpolation: ErasedInterpolation?,
        ) {
            val key = entry.key
            val template = templateOf(key)
            val shownNow =
                if (template != null && entry.start !is ElementEndpoint) {
                    template.descriptor.readFrom(component)
                } else {
                    entry.shown(host)
                }
            entry.spec = spec
            entry.state = EntryState.Changed
            entry.template = template
            entry.interpolate = interpolation
            entry.exiting = to === Undeclared
            entry.localProperty = collected.localOf(key) ?: before.localOf(key) ?: entry.localProperty
            entry.retarget(shownNow, if (entry.exiting) below(entry.template) else to)
        }

        private fun isRespecified(key: Any): Boolean {
            val specified = key in writes?.animating.orEmpty() || key in beforeWrites?.animating.orEmpty()
            val stillWritten = key in writes?.animating.orEmpty() && key in beforeWrites?.animating.orEmpty()
            val toSpecChanged = beforeWrites?.toSpecs?.get(key) != writes?.toSpecs?.get(key)
            return specified && !(stillWritten && !toSpecChanged)
        }

        private fun resolveSpec(key: Any): AnimationSpec<Float> =
            writes?.toSpecs?.get(key) ?: beforeWrites?.fromSpecs?.get(key) ?: writes?.fromSpecs?.get(key)
                ?: DefaultSpringSpec

        private fun templateOf(key: Any) = collected.template(key) ?: before.template(key)

        private fun below(template: ComponentProperty<*>?) =
            template?.let { host.valueBelow(it.descriptor) } ?: Undeclared

        private fun insert(
            key: Any,
            spec: AnimationSpec<Float>,
            from: Any?,
            to: Any?,
            interpolation: ErasedInterpolation?,
        ) {
            val template = templateOf(key)
            val start =
                if (template != null && from !is ElementEndpoint) {
                    template.descriptor.readFrom(component)
                } else {
                    from
                }
            val exiting = to === Undeclared
            val end = if (exiting) below(template) else to
            if (sameValue(start, end)) return
            val entry = AnimationEntry(key, spec, start, end)
            entry.template = template
            entry.interpolate = interpolation
            entry.localProperty = collected.localOf(key) ?: before.localOf(key)
            entry.exiting = exiting
            entry.retarget(start, end)
            val controller = host.animations ?: StyleAnimations(host).also { host.animations = it }
            controller.entries[key] = entry
        }
    }

    private fun showFrame(completed: List<AnimationEntry>): Boolean {
        val active = entries
        var settled = false
        var refreshElements = false
        var refreshLayout = false
        var failure: Throwable? = null
        completed.fastForEach { entry ->
            if (!entry.finished || active[entry.key] !== entry) return@fastForEach
            active.remove(entry.key)
            settled = true
            refreshElements = refreshElements || entry.customElement
            refreshLayout = refreshLayout || entry.layoutElement
            entry.failure?.let { failed ->
                val first = failure
                if (first == null) {
                    failure = failed
                } else if (first !== failed) {
                    first.addSuppressed(failed)
                }
            }
        }
        val failed = runCatching { host.frame(settled, refreshElements, refreshLayout) }.exceptionOrNull()
        if (failed is CancellationException) {
            close()
            host.animationsSettled(this)
            throw failed
        }
        if (failed != null) {
            failure?.let { if (it !== failed) failed.addSuppressed(it) }
            failure = failed
            settleFailedWrite(active, failed, refreshElements, refreshLayout)
        }
        val running = !isEmpty()
        if (!running) {
            frames = null
            slots = null
            host.animationsSettled(this)
        }
        failure?.let { failed ->
            val thread = Thread.currentThread()
            thread.uncaughtExceptionHandler.uncaughtException(thread, failed)
        }
        return running
    }

    private fun settleFailedWrite(
        active: MutableMap<*, AnimationEntry>,
        failure: Throwable,
        refreshElements: Boolean,
        refreshLayout: Boolean,
    ) {
        if (active.isEmpty()) return
        var settleElements = refreshElements
        var settleLayout = refreshLayout
        active.values.forEach { entry ->
            entry.close()
            settleElements = settleElements || entry.customElement
            settleLayout = settleLayout || entry.layoutElement
        }
        active.clear()
        val settleFailure =
            runCatching {
                host.frame(
                    settled = true,
                    refreshElements = settleElements,
                    refreshLayout = settleLayout,
                )
            }.exceptionOrNull()
        if (settleFailure != null && settleFailure !== failure) failure.addSuppressed(settleFailure)
    }

    /** Stops every run at its displayed value. */
    fun close() {
        frames?.close()
        frames = null
        entries.values.forEach { it.close() }
        entries.clear()
        slots = null
    }

    companion object {
        fun record(
            host: AnimationHost,
            component: Component,
            before: StyleCollection,
            collected: StyleCollection,
        ) {
            val idle = host.animations == null
            val propertyChanged = if (idle) singlePropertyTargetChanged(before, collected) else null
            if (propertyChanged == false) return
            val beforeTargets = AnimationTargets(before)
            val targets = AnimationTargets(collected)
            if (idle && propertyChanged == null && !targets.hasChangedTargetFrom(beforeTargets)) return
            Recording(host, component, beforeTargets, targets).record()
        }

        private fun singlePropertyTargetChanged(
            before: StyleCollection,
            collected: StyleCollection,
        ): Boolean? {
            val key = collected.animation?.singlePropertyKey?.takeIf { it == before.animation?.singlePropertyKey }
            val from = key?.let(before::declaration)
            val to = key?.let(collected::declaration)
            return if (from == null || to == null) null else !sameValue(from.value, to.value)
        }
    }
}

/** Sends one clock tick to the entries before applying their values together on the node. */
private class AnimationFrames(
    private val host: AnimationHost,
    private val apply: (List<AnimationEntry>) -> Boolean,
) {
    private class CompletedEntries {
        val entries = ArrayList<AnimationEntry>()
    }

    val clock = BroadcastFrameClock()
    private var job: Job? = null
    private var completed: CompletedEntries? = null

    fun start() {
        if (job != null) return
        job =
            host.scope.launch {
                var running: Boolean
                do {
                    // The entries and this driver resume on the same dispatcher. Send their tick before
                    // resuming the driver so the entries can also report completions for this frame.
                    withFrameNanos { clock.sendFrame(it) }
                    val settled = completed?.entries.orEmpty()
                    completed = null
                    running = apply(settled)
                } while (running)
            }
    }

    fun finished(entry: AnimationEntry) {
        val pending = completed ?: CompletedEntries().also { completed = it }
        pending.entries.add(entry)
    }

    fun close() {
        job?.cancel()
    }
}

/** Holds the declarations shown by the node and indexes its active descriptor slots after structural changes. */
internal class AnimationSlots(
    private val entries: Map<*, AnimationEntry>,
    private val host: AnimationHost,
    before: StyleCollection,
) {
    private var shownProperties = before.declarations
    private val propertyFrame = ArrayList<ComponentProperty<*>>()
    private var framed = false
    private val propertySlots = ArrayList<AnimationEntry>()
    private val localSlots = ArrayList<AnimationEntry>()

    val hasLocalSlots: Boolean get() = localSlots.isNotEmpty()
    private var shownElements = before.properties
    private var shownLayout = before.layoutElements

    fun properties(resolved: List<ComponentProperty<*>>): List<ComponentProperty<*>> {
        val frame =
            if (entries.isEmpty()) {
                null
            } else {
                place(resolved, shownProperties, { it.descriptor.name }) { entry, current ->
                    entry.shownProperty(host, current)
                }
            }
        framed = frame != null
        propertyFrame.clear()
        if (frame != null) propertyFrame.addAll(frame)
        shownProperties = if (frame != null) propertyFrame else resolved
        propertySlots.clear()
        localSlots.clear()
        if (frame != null) {
            entries.values.forEach {
                it.slot = -1
                if (it.localProperty != null) localSlots.add(it)
            }
            frame.fastForEachIndexed { index, property ->
                entries[property.descriptor.name]?.let {
                    it.slot = index
                    propertySlots.add(it)
                }
            }
        }
        return shownProperties
    }

    /** Updates only the running slots, returning the list only where some value changed. */
    fun frameProperties(): List<ComponentProperty<*>>? {
        if (!framed) return null
        val properties = propertyFrame
        var changed = false
        propertySlots.fastForEach { entry ->
            val slot = entry.slot
            val current = properties[slot]
            val next = entry.shownProperty(host, current)
            if (next != null && next !== current) {
                properties[slot] = next
                changed = true
            }
        }
        return properties.takeIf { changed }
    }

    fun elements(resolved: List<SwingModifier.NodeElement<*, *>>): List<SwingModifier.NodeElement<*, *>> {
        shownElements =
            if (entries.isEmpty()) {
                resolved
            } else {
                place(resolved, shownElements, { it.key }) { entry, _ ->
                    (entry.shown(host) as? ElementEndpoint)?.element
                }
            }
        return shownElements
    }

    fun layout(resolved: List<ParentLayoutElement>): List<ParentLayoutElement> {
        shownLayout =
            if (entries.isEmpty()) {
                resolved
            } else {
                place(resolved, shownLayout, { LayoutAnimationKey(it.key) }) { entry, _ ->
                    entry.shown(host) as? ParentLayoutElement
                }
            }
        return shownLayout
    }

    /** Reuses published entries and copies the base map only when a local changes. */
    fun locals(
        base: Map<String, ProvidedLocal<*>>,
        previous: Map<String, ProvidedLocal<*>>,
        settled: Boolean = false,
    ): Map<String, ProvidedLocal<*>> {
        var nextSlot = 0
        val reused = if (settled) reuseSettledLocals(base, previous) else null
        val updated =
            reused ?: run {
                forEachChangedLocal(0, base, previous) { index, key, local ->
                    nextSlot = index + 1
                    val map = base.toMutableMap()
                    if (local == null) map.remove(key) else map[key] = local
                    return@run map
                }
                null
            }
        if (updated != null) {
            forEachChangedLocal(nextSlot, updated, previous) { _, key, local ->
                if (local == null) updated.remove(key) else updated[key] = local
            }
        }
        val locals = updated?.ifEmpty { emptyMap() } ?: base
        return if (settled && locals == previous) previous else locals
    }

    private inline fun forEachChangedLocal(
        fromIndex: Int,
        currentLocals: Map<String, ProvidedLocal<*>>,
        previous: Map<String, ProvidedLocal<*>>,
        action: (Int, String, ProvidedLocal<*>?) -> Unit,
    ) {
        localSlots.fastForEachFrom(fromIndex) { index, entry ->
            val property = entry.localProperty ?: return@fastForEachFrom
            val key = entry.template?.descriptor?.name ?: return@fastForEachFrom
            val current = currentLocals[key]
            val local = localAt(entry.slot, property, current, previous[key])
            if (local !== current) action(index, key, local)
        }
    }

    private fun localAt(
        slot: Int,
        property: SwingStyleProperty<*>,
        current: ProvidedLocal<*>?,
        previous: ProvidedLocal<*>?,
    ): ProvidedLocal<*>? {
        if (slot < 0) return null
        val result = shownProperties[slot]
        return when {
            current != null && current.property === property && current.matches(result) -> current
            previous != null && previous.property === property && previous.matches(result) -> previous
            else -> ProvidedLocal(property, result)
        }
    }

    private fun reuseSettledLocals(
        base: Map<String, ProvidedLocal<*>>,
        previous: Map<String, ProvidedLocal<*>>,
    ): MutableMap<String, ProvidedLocal<*>>? {
        if (base !== previous && previous.isNotEmpty()) {
            val remaining = base.entries.iterator()
            for ((key, local) in remaining) {
                val old = previous[key]
                if (old == null || old === local || old != local) continue
                val reused = base.toMutableMap()
                reused[key] = old
                for ((nextKey, nextLocal) in remaining) {
                    val nextOld = previous[nextKey]
                    if (nextOld != null && nextOld !== nextLocal && nextOld == nextLocal) reused[nextKey] = nextOld
                }
                return reused
            }
        }
        return null
    }

    private inline fun <T : Any, K> place(
        resolved: List<T>,
        remembered: List<T>,
        keyOf: (T) -> K,
        shown: (AnimationEntry, T?) -> T?,
    ): List<T> {
        if (resolved.isEmpty() && remembered.isEmpty()) return emptyList()
        val result = ArrayList<T>(resolved.size + entries.size)
        val present = HashSet<AnimationEntry>(resolved.size)
        var rememberedByKey: Map<K, T>? = null
        resolved.fastForEachIndexed { index, declaration ->
            val key = keyOf(declaration)
            val entry = entries[key]
            if (entry == null) {
                result.add(declaration)
            } else {
                present.add(entry)
                val current =
                    remembered.getOrNull(index)?.takeIf { keyOf(it) == key }
                        ?: (rememberedByKey ?: remembered.firstByKey(keyOf).also { rememberedByKey = it })[key]
                shown(entry, current)?.let(result::add)
            }
        }
        val exits = retainedExits(remembered, present, keyOf, shown)
        return if (exits == null) result.ifEmpty { emptyList() } else mergeExits(result, remembered, exits, keyOf)
    }

    private inline fun <T : Any, K> retainedExits(
        remembered: List<T>,
        present: Set<AnimationEntry>,
        keyOf: (T) -> K,
        shown: (AnimationEntry, T?) -> T?,
    ): Map<K, T>? {
        remembered.fastForEachIndexed { index, declaration ->
            val key = keyOf(declaration)
            val exit = retainedExit(key, declaration, present, shown)
            if (exit != null) {
                val exits = HashMap<K, T>()
                exits[key] = exit
                remembered.fastForEachFrom(index + 1) { _, next ->
                    val nextKey = keyOf(next)
                    val nextExit = retainedExit(nextKey, next, present, shown)
                    if (nextExit != null) exits[nextKey] = nextExit
                }
                return exits
            }
        }
        return null
    }

    private inline fun <T : Any, K> retainedExit(
        key: K,
        declaration: T,
        present: Set<AnimationEntry>,
        shown: (AnimationEntry, T?) -> T?,
    ): T? {
        val entry = entries[key]
        return if (entry != null && entry !in present) shown(entry, declaration) else null
    }
}

private inline fun <T> List<T>.fastForEachFrom(
    fromIndex: Int,
    action: (Int, T) -> Unit,
) {
    for (index in fromIndex until size) {
        action(index, get(index))
    }
}

private inline fun <T : Any, K> mergeExits(
    resolved: List<T>,
    remembered: List<T>,
    exits: Map<K, T>,
    keyOf: (T) -> K,
): List<T> {
    val positions = HashMap<K, Int>()
    resolved.fastForEachIndexed { index, declaration -> positions[keyOf(declaration)] = index }
    val merged = ArrayList<T>(resolved.size + exits.size)
    var emitted = 0
    var prefixEnd = 0
    // Each shown list has one declaration per key. A later exit follows all earlier exits and their predecessors.
    remembered.fastForEach { declaration ->
        val key = keyOf(declaration)
        exits[key]?.let { exit ->
            repeat(prefixEnd - emitted) { merged.add(resolved[emitted++]) }
            merged.add(exit)
        }
        prefixEnd = maxOf(prefixEnd, (positions[key] ?: -1) + 1)
    }
    repeat(resolved.size - emitted) { merged.add(resolved[emitted++]) }
    return merged
}

/** Keeps a parent-layout animation independent from a component animation with an equal key. */
internal data class LayoutAnimationKey<K>(
    val key: K,
)

@JvmInline
private value class ElementEndpoint(
    val element: SwingModifier.NodeElement<*, *>,
)

private class AnimationTargets(
    val collection: StyleCollection,
) {
    private var elementsByKey: Map<Any, SwingModifier.NodeElement<*, *>>? = null
    private var layoutByKey: Map<Any?, ParentLayoutElement>? = null

    fun hasChangedTargetFrom(before: AnimationTargets): Boolean {
        val animating = collection.animation?.animating.orEmpty()
        val beforeAnimating =
            before.collection.animation
                ?.animating
                .orEmpty()
        return animating.any { !sameValue(before.target(it), target(it)) } ||
            beforeAnimating.any { it !in animating && !sameValue(before.target(it), target(it)) }
    }

    fun target(key: Any): Any? {
        if (key is LayoutAnimationKey<*>) return layoutFor(key.key)
        val declared = (key as? String)?.let { collection.declaration(it) }
        return if (declared != null) declared.value else elementFor(key)
    }

    private fun elementFor(key: Any): Any {
        val elements = collection.properties
        val element =
            if (elements.size <= 1) {
                elements.fastFirstOrNull { it.key == key }
            } else {
                val index = elementsByKey ?: elements.firstByKey { it.key }.also { elementsByKey = it }
                index[key]
            }
        return element?.let(::ElementEndpoint) ?: Undeclared
    }

    private fun layoutFor(key: Any?): Any {
        val elements = collection.layoutElements
        if (elements.size <= 1) return elements.fastFirstOrNull { it.key == key } ?: Undeclared
        val index = layoutByKey ?: elements.firstByKey<ParentLayoutElement, Any?> { it.key }.also { layoutByKey = it }
        return index[key] ?: Undeclared
    }
}

private inline fun <T : Any, K> List<T>.firstByKey(keyOf: (T) -> K): Map<K, T> {
    if (isEmpty()) return emptyMap()
    val indexed = HashMap<K, T>(size)
    fastForEach { indexed.putIfAbsent(keyOf(it), it) }
    return indexed
}

private fun StyleCollection.localOf(key: Any): SwingStyleProperty<*>? = (key as? String)?.let { local(it)?.property }

// A declaration is read and rewritten only through its own descriptor, whose value type it shares.
@Suppress("UNCHECKED_CAST")
private fun StyleCollection.template(key: Any): ComponentProperty<Any?>? =
    (key as? String)?.let { declaration(it) } as ComponentProperty<Any?>?
