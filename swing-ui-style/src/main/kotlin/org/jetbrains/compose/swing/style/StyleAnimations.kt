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
 *
 * Adapted from androidx.compose.foundation.style.StyleAnimations in AndroidX's foundation; see this module's
 * META-INF/NOTICE for the synced version.
 */

package org.jetbrains.compose.swing.style

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.swing.animation.core.Animatable
import org.jetbrains.compose.swing.animation.core.AnimationSpec
import org.jetbrains.compose.swing.animation.core.spring
import org.jetbrains.compose.swing.core.MotionDurationScale
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.util.fastForEach

internal val DefaultSpringSpec: AnimationSpec<Float> = spring()

/** The progress at which a declaration that cannot interpolate gives way to the next. */
private const val HALF = 0.5f

/** What a style node offers its animations: the scope their progress runs in, and and its frame signal. */
internal interface AnimationHost {
    /** The scope the progress runs in; cancelled once the node detaches. */
    val scope: CoroutineScope

    /** Shows the values of the animations after a frame. */
    fun frame()
}

/** The specs of an `animate` block. */
internal class AnimationSpecs(
    val to: AnimationSpec<Float>,
    val from: AnimationSpec<Float>,
)

/** An interpolator that decides whether its particular endpoints can transition. */
internal interface SelectiveInterpolation {
    fun canInterpolate(
        from: Any,
        to: Any,
    ): Boolean
}

/**
 * Where an [AnimationEntry] stands. An entry has a new target ([Changed]), has been launched toward it and waits for
 * its run to start ([Interrupted]), or advances it ([Running]); the variants ending in `Below` have shown nothing
 * but the value below the node so far. It ends [KeepsShown] where an exit has nothing to animate, [Finished] where
 * its run completed, or [Closed] where it was stopped. A new target takes any state back to [Changed].
 */
private enum class EntryState {
    Changed,
    ChangedBelow,
    Interrupted,
    InterruptedBelow,
    Running,
    RunningBelow,
    KeepsShown,
    Finished,
    Closed,
    ;

    /** Whether nothing but the value below the node was shown for the key, which the component already holds. */
    val isBelow: Boolean get() = this == ChangedBelow || this == InterruptedBelow || this == RunningBelow

    /** Whether the entry has a target no run was launched toward. */
    val awaitsLaunch: Boolean get() = this == Changed || this == ChangedBelow

    /** Whether the run launched toward the target has not started, so the progress still holds an earlier run's. */
    val awaitsStart: Boolean get() = this == Interrupted || this == InterruptedBelow

    /** The state after a new target, keeping what was shown so far. */
    fun retargeted(): EntryState = if (isBelow) ChangedBelow else Changed

    /** The state after launching a run toward the target. */
    fun launched(): EntryState = if (isBelow) InterruptedBelow else Interrupted

    /** The state once the launched run has started. */
    fun started(): EntryState =
        when (this) {
            Interrupted -> Running
            InterruptedBelow -> RunningBelow
            else -> this
        }

    /** The state after a frame showed something other than the value below the node. */
    fun shownOther(): EntryState =
        when (this) {
            ChangedBelow -> Changed
            InterruptedBelow -> Interrupted
            RunningBelow -> Running
            else -> this
        }
}

/**
 * One animated key, a property slot or an element: its start and end, the progress between them and the job that runs
 * it. An unknown [start] is the value the node's property holds without it, read when the entry is first shown; an
 * unknown [end] is the same value read at each frame, as the key no longer is declared.
 */
internal class AnimationEntry(
    val key: AnimationKey,
    var spec: AnimationSpec<Float>,
    var start: AnimatedDeclaration?,
    var end: AnimatedDeclaration?,
    /** The declaration that gives the entry its type and interpolation. */
    var anchor: AnimatedDeclaration,
) {
    /** The style property behind a local, or `null` where the entry is no local. */
    var localProperty: SwingStyleProperty<*>? = null

    private var state = if (start == null) EntryState.ChangedBelow else EntryState.Changed

    /** Where the declaration stood among the style's values, which an exit keeps for the order of contributions. */
    var position = 0

    /** What the node showed for the property last. */
    var lastShown: AnimatedDeclaration? = null
        private set

    /** Whether a new target is waiting for [launch]. */
    val awaitsLaunch: Boolean get() = state.awaitsLaunch

    /** Whether the exit found the property already at the value it keeps, so there is nothing to animate. */
    val keepsShown: Boolean get() = state == EntryState.KeepsShown

    /** Whether the run completed, whether it succeeded or failed. */
    val isFinished: Boolean get() = state == EntryState.Finished

    var failure: Throwable? = null
        private set
    private var job: Job? = null
    private val progress = Animatable(0f)

    /** Whether the property is no longer declared by the style, so it leaves toward the value below the node. */
    val exiting: Boolean get() = end == null

    /**
     * What the entry shows for a property: the values between [start] and the end at this progress, or where they do
     * not interpolate, [start] until half the progress and the end after it. `null` where that is the value below the
     * node, which the component holds.
     */
    fun shown(scope: ComponentPropertyScope): AnimatedDeclaration? =
        Snapshot.withoutReadObservation {
            val target = end ?: anchor.fallback(scope)
            val from = start ?: target.below(scope).also { start = it }
            if (end == null && target == from) {
                state = EntryState.KeepsShown
                lastShown = from
                return@withoutReadObservation null
            }
            val value = pick(target, from, progressFraction())
            if (value !== from) state = state.shownOther()
            lastShown = value
            // A declaration of the value below the node is what the component holds once nothing contributes.
            value.takeUnless { state.isBelow || (end == null && value === target) }
        }

    /** What the entry shows for an element: [start] until half the progress and the end after it. */
    fun shownDeclaration(): ElementDeclaration {
        val none = ElementDeclaration(key as DelegateKey, null)
        val value = if (progressFraction() >= HALF) end ?: none else start ?: none
        lastShown = value
        return value as ElementDeclaration
    }

    /** Reads the progress where the caller observes reads, so that its next frame asks the caller again. */
    fun observeProgress(): Float = progress.value

    private fun progressFraction(): Float = if (state.awaitsStart) 0f else progress.value

    private fun pick(
        target: AnimatedDeclaration,
        from: AnimatedDeclaration,
        fraction: Float,
    ): AnimatedDeclaration {
        val frame = if (target.canInterpolateFrom(from)) target.frameFrom(from, fraction) else null
        return frame ?: if (fraction >= HALF) target else from
    }

    /** What the node shows for the key without asking the component. */
    fun displayed(): AnimatedDeclaration = lastShown ?: start ?: end ?: anchor

    /** Restarts the entry from [shownNow] toward [target], as a change continues from the value on screen. */
    fun retarget(
        shownNow: AnimatedDeclaration?,
        target: AnimatedDeclaration?,
    ) {
        start = shownNow
        end = target
        state = state.retargeted()
        failure = null
    }

    /**
     * Runs the progress under [spec] in [scope], on the frame clock its context carries, carrying the velocity of
     * the run it replaces. [onFinished] runs once the run completes. The progress is state, so a node that read it
     * in [shown] or [observeProgress] is asked again after each frame.
     */
    fun launch(
        scope: CoroutineScope,
        onFinished: (AnimationEntry) -> Unit,
    ) {
        val velocity = progress.velocity
        job?.cancel()
        state = state.launched()
        job =
            scope.launch {
                state = state.started()
                val failed =
                    runCatching {
                        progress.snapTo(0f)
                        progress.animateTo(1f, animationSpec = spec, initialVelocity = velocity)
                    }.exceptionOrNull()
                if (failed is CancellationException) throw failed
                failure = failed
                state = EntryState.Finished
                onFinished(this@AnimationEntry)
            }
    }

    /** Stops the run. */
    fun close() {
        job?.cancel()
        job = null
        state = EntryState.Closed
    }
}

/**
 * The animations of one style node, as androidx's `StyleAnimations` holds the ones of a style resolver, keyed by the
 * property they animate. It confines itself to the EDT with its node.
 *
 * Each resolve starts, restarts and finishes the entries; the node then asks for the values it shows, in which an
 * animated entry shows its frame value and an entry whose property left the style stays among them.
 */
internal class StyleAnimations(
    private val host: AnimationHost,
) {
    private val entries = LinkedHashMap<AnimationKey, AnimationEntry>()

    /** Whether no entry is running or waiting to finish. */
    val isIdle: Boolean get() = entries.isEmpty()

    /** Starts, retargets and ends the runs the change from [before] to [after] calls for. */
    fun record(
        before: StyleCollection,
        after: StyleCollection,
    ) {
        if (host.scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            close()
            return
        }
        val keys = LinkedHashSet<AnimationKey>()
        keys.addAll(after.animations.keys)
        keys.addAll(before.animations.keys)
        keys.addAll(entries.keys)
        keys.forEach { record(it, before, after) }
        if (entries.isNotEmpty()) startRuns()
    }

    private fun record(
        key: AnimationKey,
        before: StyleCollection,
        after: StyleCollection,
    ) {
        val from = before.declarationOf(key)
        val to = after.declarationOf(key)
        val entry = entries[key]
        val anchor = to ?: from
        if (anchor == null || (entry?.exiting == true && to == null)) return
        val changed = from != to
        val spec = specFor(entry, key, changed, before, after)
        val local = after.localDeclaring(key) ?: before.localDeclaring(key)
        val position = if (to == null) before.positionOf(key) else 0
        if (entry == null) {
            if (changed) {
                entries[key] =
                    AnimationEntry(key, spec, from, to, anchor).also {
                        it.position = position
                        it.localProperty = local
                    }
            }
        } else {
            entry.localProperty = local
            if (changed || entry.spec != spec || entry.anchor.interpolator !== anchor.interpolator) {
                entry.position = position
                entry.spec = spec
                entry.anchor = anchor
                entry.retarget(entry.displayed(), to)
            }
        }
    }

    private fun startRuns() {
        entries.values.forEach { entry ->
            if (entry.awaitsLaunch) entry.launch(host.scope, ::finished)
        }
    }

    /**
     * Contributes the values of [values] the node shows, an entry's frame value in place of its target and an entry
     * whose property left the style at the place it left, so each value reads what the contributions before it hold.
     */
    fun contributeShown(
        values: List<StyleValue<*>>,
        scope: ComponentPropertyScope,
        contribute: (StyleValue<*>) -> Unit,
    ) {
        if (entries.isEmpty()) {
            values.fastForEach(contribute)
            return
        }
        // The node reads each progress, so every frame of an animation asks it again, once for all that advance.
        entries.values.forEach { it.observeProgress() }
        val exiting =
            entries.values.filter { it.exiting && it.key is SlotKey }.sortedBy { it.position }
        var nextExit = 0

        fun contributeExitsBefore(index: Int) {
            while (nextExit < exiting.size && exiting[nextExit].position <= index) {
                (exiting[nextExit++].shown(scope) as? StyleValue<*>)?.let(contribute)
            }
        }
        for (index in values.indices) {
            contributeExitsBefore(index)
            val value = values[index]
            val entry = entries[SlotKey(value.slot)]
            if (entry == null) contribute(value) else (entry.shown(scope) as? StyleValue<*>)?.let(contribute)
        }
        contributeExitsBefore(Int.MAX_VALUE)
        val kept = exiting.filter { it.keepsShown }
        if (kept.isNotEmpty()) endKeptExits(kept)
    }

    /** Ends the exits of [kept], whose properties hold the value they keep, so no frame runs for them. */
    private fun endKeptExits(kept: List<AnimationEntry>) {
        kept.fastForEach { entry ->
            if (entries[entry.key] === entry) {
                entry.close()
                entries.remove(entry.key)
            }
        }
    }

    /** [declared] node elements with what each animated one shows, an element that left staying while it exits. */
    fun shownNodeElements(declared: List<SwingModifier.NodeElement<*, *>>): List<SwingModifier.NodeElement<*, *>> =
        shownElements(declared, { StyleTarget(it) }, { it is StyleTarget })
            .filterIsInstance<SwingModifier.NodeElement<*, *>>()

    /** [declared] layout elements with what each animated one shows, an element that left staying while it exits. */
    fun shownLayoutElements(declared: List<ParentLayoutElement>): List<ParentLayoutElement> =
        shownElements(declared, { LayoutElementKey(it.key) }, { it is LayoutElementKey })
            .filterIsInstance<ParentLayoutElement>()

    private fun <E : SwingModifier.Element> shownElements(
        declared: List<E>,
        keyOf: (E) -> AnimationKey,
        isOfKind: (AnimationKey) -> Boolean,
    ): List<SwingModifier.Element> {
        if (entries.isEmpty()) return declared
        val result = ArrayList<SwingModifier.Element>(declared.size + entries.size)
        val exiting = entries.values.filter { it.exiting && isOfKind(it.key) }.sortedBy { it.position }
        var nextExit = 0

        fun addExitsBefore(index: Int) {
            while (nextExit < exiting.size && exiting[nextExit].position <= index) {
                exiting[nextExit++].shownDeclaration().element?.let(result::add)
            }
        }
        for (index in declared.indices) {
            addExitsBefore(index)
            val element = declared[index]
            val entry = entries[keyOf(element)]
            if (entry == null) result.add(element) else entry.shownDeclaration().element?.let(result::add)
        }
        addExitsBefore(Int.MAX_VALUE)
        return result
    }

    /** [locals] with the displayed value of each local an entry animates, which descendants take as they restyle. */
    fun published(locals: Map<String, ProvidedLocal>): Map<String, ProvidedLocal> {
        val result = LinkedHashMap(locals)
        entries.values.forEach { entry ->
            val property = entry.localProperty ?: return@forEach
            val slot = (entry.key as? SlotKey)?.slot ?: return@forEach
            // A local the style withdrew is no longer published; only the property it backs finishes its exit.
            if (slot !in locals) return@forEach
            val displayed = entry.displayed() as? StyleValue<*> ?: return@forEach
            if (displayed.raw == null) return@forEach
            val published = ProvidedLocal(property, displayed)
            result[slot] = published
        }
        return if (result == locals) locals else result
    }

    /** Removes the entry whose run completed, shows what the node holds without it, and reports its failure. */
    private fun finished(entry: AnimationEntry) {
        if (!entry.isFinished || entries[entry.key] !== entry) return
        entries.remove(entry.key)
        host.frame()
        entry.failure?.let(::reportUncaught)
    }

    /** Stops every run at its displayed value. */
    fun close() {
        entries.values.forEach { it.close() }
        entries.clear()
    }
}

private fun reportUncaught(failure: Throwable) {
    val thread = Thread.currentThread()
    thread.uncaughtExceptionHandler.uncaughtException(thread, failure)
}

/** The spec an entry runs under: the one it carries, unless the change or the block's specs replace it. */
private fun specFor(
    entry: AnimationEntry?,
    key: AnimationKey,
    changed: Boolean,
    before: StyleCollection,
    after: StyleCollection,
): AnimationSpec<Float> {
    val carried = entry?.spec?.takeUnless { changed || isRespecified(key, before, after) }
    return carried ?: after.toSpec(key) ?: before.fromSpec(key) ?: after.fromSpec(key) ?: DefaultSpringSpec
}

private fun isRespecified(
    key: AnimationKey,
    before: StyleCollection,
    after: StyleCollection,
): Boolean {
    val inAfter = key in after.animations
    val inBefore = key in before.animations
    val toSpecChanged = before.toSpec(key) != after.toSpec(key)
    return (inAfter || inBefore) && !(inAfter && inBefore && !toSpecChanged)
}

private fun StyleCollection.declarationOf(key: AnimationKey): AnimatedDeclaration? =
    when (key) {
        is SlotKey -> values.firstOrNull { it.slot == key.slot }
        is StyleTarget -> elements.firstOrNull { StyleTarget(it) == key }?.let { ElementDeclaration(key, it) }
        is LayoutElementKey -> layoutElements.firstOrNull { it.key == key.key }?.let { ElementDeclaration(key, it) }
    }

/** Where the declaration of [key] stands among the collection's declarations of its kind; 0 where it has none. */
private fun StyleCollection.positionOf(key: AnimationKey): Int =
    when (key) {
        is SlotKey -> values.indexOfFirst { it.slot == key.slot }
        is StyleTarget -> elements.indexOfFirst { StyleTarget(it) == key }
        is LayoutElementKey -> layoutElements.indexOfFirst { it.key == key.key }
    }.coerceAtLeast(0)

/** The property behind the local of [key] where the local is that key's declaration in this collection. */
private fun StyleCollection.localDeclaring(key: AnimationKey): SwingStyleProperty<*>? {
    val local = (key as? SlotKey)?.let { locals[it.slot] } ?: return null
    return local.property.takeIf { local.value == null || local.value === declarationOf(key) }
}

private fun StyleCollection.toSpec(key: AnimationKey): AnimationSpec<Float>? =
    animations[key]?.to?.takeUnless { it == DefaultSpringSpec }

private fun StyleCollection.fromSpec(key: AnimationKey): AnimationSpec<Float>? =
    animations[key]?.from?.takeUnless { it == DefaultSpringSpec }
