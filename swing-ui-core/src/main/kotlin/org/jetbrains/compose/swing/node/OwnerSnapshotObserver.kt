// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.identitySet
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The snapshot observer of one composition, which every attached node records its reads with, under a
 * scope of its own: a modifier node, or a component node.
 *
 * @param onChangedExecutor runs the observer's change notifications, each through [deliver].
 */
internal class OwnerSnapshotObserver(
    onChangedExecutor: (callback: () -> Unit) -> Unit,
) {
    private val lazyObserver = lazy { SnapshotStateObserver(onChangedExecutor) }

    val observer: SnapshotStateObserver
        get() = lazyObserver.value.also { startObserver(it) }

    /** Whether the observer is registered for snapshot apply notifications. */
    var isStarted = false
        private set

    private fun startObserver(observer: SnapshotStateObserver) {
        if (!isStarted) {
            observer.start()
            isStarted = true
        }
    }

    /** The modifier nodes' read scopes and forwarders. */
    private var modifiers: ScopeRegistry<SwingModifier.Node>? = null

    /**
     * The component nodes' read scopes and forwarders, which one `onChanged` may share with [modifiers]. Style
     * slots register here beside a caller, on the one scope the component has.
     */
    private var components: ScopeRegistry<SwingComponentNode<*>>? = null

    private val componentRegistry: ScopeRegistry<SwingComponentNode<*>>
        get() = components ?: ScopeRegistry(observer, SwingComponentNode<*>::isAttached).also { components = it }

    private var queue: ObservedChanges? = null
    private var localReads: ObservedCompositionLocalReads? = null

    /** Whether the observer is delivering changes, during which a cleared scope waits in [deferredClears]. */
    internal var isDelivering = false
        private set

    /** The scopes cleared during a delivery, cleared from the observer when that delivery ends. */
    private var deferredClears: DeferredClears? = null

    private val guardedReads = GuardedSnapshotReads(lazyObserver)

    /** Runs [block], recording its reads under the modifier [node] and [onChanged]. */
    fun <T : SwingModifier.Node> observeReads(
        node: T,
        onChanged: (T) -> Unit,
        block: () -> Unit,
    ) {
        val registry = modifiers ?: ScopeRegistry(observer, SwingModifier.Node::isAttached).also { modifiers = it }
        observeScopeReads(registry, node, onChanged, block)
    }

    /** Runs [block], recording its reads under the component [node] and [onChanged]. */
    fun <N : SwingComponentNode<*>> observeReads(
        node: N,
        onChanged: (N) -> Unit,
        block: () -> Unit,
    ) {
        observeScopeReads(componentRegistry, node, onChanged, block)
    }

    /** Runs [block], recording its reads under [registry]'s scope for [node] and [onChanged]. */
    private fun <T : Any> observeScopeReads(
        registry: ScopeRegistry<in T>,
        node: T,
        onChanged: (T) -> Unit,
        block: () -> Unit,
    ) {
        val forwarder =
            registry.forwarders.getOrPut(onChanged) {
                Forwarder(onChanged, registry.isAttached, guardedReads) { checkNotNull(queue) }
            }
        val scope = registry.scopes.getOrPut(node) { ReadScope(node) }
        forwarder.scopes += scope
        val reads = recordingLocalReads { guardedReads.observe(scope, forwarder, block) }
        forwarder.observeLocalValues(scope, reads)
    }

    /** Runs [block] so a composition local it reads is recorded, and returns the reads, or `null` if it read none. */
    private inline fun recordingLocalReads(block: () -> Unit): ObservedCompositionLocalReads? {
        val outer = activeObservation.get()
        val outerReads = localReads
        activeObservation.set(this)
        localReads = null
        return try {
            block()
            localReads
        } finally {
            localReads?.finishRecording()
            localReads = outerReads
            activeObservation.set(outer)
        }
    }

    /** Drops every read recorded under the modifier [node], without creating the observer where none was created. */
    fun clear(node: SwingModifier.Node) = clearScope(modifiers, node)

    /** Drops every read recorded under the component [node]. */
    fun clear(node: SwingComponentNode<*>) = clearScope(components, node)

    private fun <T> clearScope(
        registry: ScopeRegistry<T>?,
        node: T,
    ) {
        val scope = registry?.scopes?.remove(node) ?: return
        val deferred =
            if (isDelivering) {
                (deferredClears ?: DeferredClears().also { deferredClears = it }).scopes
            } else {
                null
            }
        registry.clear(scope, deferred)
    }

    /**
     * Runs [callback], deferring read removal until the outermost delivery ends, even if a callback throws.
     * Empty forwarders are retained during delivery so a node observing again can reuse its callback group.
     */
    fun deliver(
        queuedChanges: ObservedChanges,
        callback: () -> Unit,
    ) {
        val outer = isDelivering
        val outerQueue = queue
        isDelivering = true
        queue = queuedChanges
        try {
            callback()
        } finally {
            queue = outerQueue
            isDelivering = outer
            val clears = deferredClears?.scopes
            if (!outer && clears != null && clears.isNotEmpty()) {
                lazyObserver.value.clearIf { it in clears }
                clears.clear()
                modifiers?.dropEmptyForwarders()
                components?.dropEmptyForwarders()
            }
        }
    }

    /** Stops the observer and drops its reads, if it was created. */
    fun dispose() {
        if (lazyObserver.isInitialized()) {
            val snapshotObserver = lazyObserver.value
            if (isStarted) snapshotObserver.stop()
            snapshotObserver.clear()
            modifiers?.clearAll()
            components?.clearAll()
            deferredClears?.scopes?.clear()
        }
    }

    private class DeferredClears {
        val scopes = identitySet<ReadScope>()
    }

    companion object {
        private val activeObservation = ThreadLocal<OwnerSnapshotObserver>()

        fun <T> readLocal(
            node: SwingModifier.Node,
            holder: SwingNodeHolder<*>,
            local: CompositionLocal<T>,
        ): T {
            val observation = activeObservation.get()
            node.localReadMode = node.localReadMode.afterRead(observed = observation != null)
            if (observation == null) return holder.compositionLocalMap[local]
            val reads = observation.localReads ?: ObservedCompositionLocalReads().also { observation.localReads = it }
            return reads.read(holder, local)
        }
    }
}

/**
 * The scope each node of one kind records its reads under, from its first read until [clear] drops them, and the
 * forwarders of that kind. The observer keeps a change it queued for a scope after [clear], so a node that observes
 * again gets a new scope, and that change reaches no forwarder.
 *
 * Forwarders are one per distinct `onChanged` instance, by identity as the observer groups reads, kept while any node
 * observes under it: one drops a change reported for a node that is no longer attached or that [clear] has since
 * dropped, which [clear] cannot withdraw once the observer has queued it.
 */
private class ScopeRegistry<T>(
    val observer: SnapshotStateObserver,
    val isAttached: (T) -> Boolean,
) {
    val scopes = IdentityHashMap<T, ReadScope>()
    val forwarders = IdentityHashMap<(Nothing) -> Unit, Forwarder<*>>()

    /**
     * Clears a withdrawn [scope]. With [deferred] set, the scope waits there to be cleared from the observer, and
     * a forwarder left empty stays, so a node observing again before then reuses its group.
     */
    fun clear(
        scope: ReadScope,
        deferred: MutableSet<ReadScope>?,
    ) {
        if (deferred == null) observer.clear(scope)
        forwarders.values.removeIf { forwarder ->
            forwarder.remove(scope)
            deferred == null && forwarder.scopes.isEmpty()
        }
        deferred?.add(scope)
    }

    fun dropEmptyForwarders() {
        forwarders.values.removeIf { it.scopes.isEmpty() }
    }

    fun clearAll() {
        forwarders.clear()
        scopes.clear()
    }
}

/** Catches inside the read scope so the observer restores it before a failure leaves. */
private class GuardedSnapshotReads(
    private val observer: Lazy<SnapshotStateObserver>,
) : () -> Unit {
    private var block: (() -> Unit)? = null
    private var failure: Throwable? = null

    override fun invoke() {
        failure = runCatching { checkNotNull(block).invoke() }.exceptionOrNull()
    }

    fun observe(
        scope: ReadScope,
        onChanged: (ReadScope) -> Unit,
        block: () -> Unit,
    ) {
        val previous = this.block
        this.block = block
        try {
            observer.value.observeReads(scope, onChanged, this)
        } finally {
            this.block = previous
        }
        failure?.let {
            failure = null
            throw it
        }
    }
}

/** The reads of one [node] from its first read until they are cleared. */
private class ReadScope(
    val node: Any,
) {
    val holder: SwingNodeHolder<*>?
        get() =
            when (node) {
                is SwingModifier.Node -> node.holder
                is SwingNodeHolder<*> -> node
                else -> null
            }
}

/**
 * Calls [onChanged] with the node of a scope that is still attached and still observes under it, recording the scopes
 * that do.
 */
private class Forwarder<T : Any>(
    private val onChanged: (T) -> Unit,
    private val isAttached: (T) -> Boolean,
    private val guardedReads: GuardedSnapshotReads,
    private val queue: () -> ObservedChanges,
) : (ReadScope) -> Unit {
    val scopes: MutableSet<ReadScope> = Collections.newSetFromMap(IdentityHashMap())
    private var localObservations: LocalObservations? = null

    fun observeLocalValues(
        scope: ReadScope,
        reads: ObservedCompositionLocalReads?,
    ) {
        val previous = localObservations
        if ((reads == null && previous == null) || scope !in scopes) return
        val observations = previous ?: LocalObservations(guardedReads, this).also { localObservations = it }
        observations.observe(scope, reads)
    }

    fun remove(scope: ReadScope) {
        scopes.remove(scope)
        localObservations?.remove(scope)
    }

    override fun invoke(scope: ReadScope) {
        queue().enqueue(SnapshotNotification(scope, this))
    }

    private fun notify(scope: ReadScope) {
        if (scope !in scopes) return
        @Suppress("UNCHECKED_CAST") // Only this forwarder's own observeReads records a scope under it, for a T.
        val target = scope.node as T
        if (isAttached(target)) onChanged(target)
    }

    private data class SnapshotNotification(
        private val scope: ReadScope,
        private val forwarder: Forwarder<*>,
    ) : ObservedChange {
        override val holder: SwingNodeHolder<*>? get() = scope.holder

        override fun run() = forwarder.notify(scope)
    }
}

/** Watches local values separately so map-only updates can be filtered without masking other snapshot reads. */
private class LocalObservations(
    private val guardedReads: GuardedSnapshotReads,
    private val onChanged: (ReadScope) -> Unit,
) : (ReadScope) -> Unit {
    private val readsByScope = mutableMapOf<ReadScope, ObservedCompositionLocalReads>()

    fun observe(
        scope: ReadScope,
        reads: ObservedCompositionLocalReads?,
    ) {
        if (reads == null) {
            if (readsByScope.remove(scope) != null) guardedReads.observe(scope, this) {}
        } else {
            readsByScope[scope] = reads
            guardedReads.observe(scope, this) { reads.observeValues() }
        }
    }

    fun remove(scope: ReadScope) {
        readsByScope.remove(scope)
    }

    override fun invoke(scope: ReadScope) {
        val reads = readsByScope[scope] ?: return
        var changed = false
        // A new map can give a local a new state source while its value stays the same.
        guardedReads.observe(scope, this) { changed = reads.observeValues() }
        if (changed) onChanged(scope)
    }
}
