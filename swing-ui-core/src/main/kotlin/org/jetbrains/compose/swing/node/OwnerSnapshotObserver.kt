// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.snapshots.SnapshotStateObserver
import org.jetbrains.compose.swing.modifier.SwingModifier
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The snapshot observer of one composition, which every attached node records its reads with, under a
 * scope of its own: a modifier node, or a component node. Created and started on first use, so a
 * composition that never observes holds none.
 *
 * A node's change callback can detach another node. Clearing that node's reads while [SnapshotStateObserver]
 * delivers changes can remove the group of reads it is iterating. Further callbacks for the detached node are
 * skipped immediately, and its reads are cleared when delivery ends. A node that observes again during delivery
 * records its reads under a new scope.
 *
 * @param onChangedExecutor runs the observer's change notifications, each through [deliver].
 */
internal class OwnerSnapshotObserver(
    onChangedExecutor: (callback: () -> Unit) -> Unit,
) {
    private val lazyObserver = lazy { SnapshotStateObserver(onChangedExecutor).apply { start() } }

    val observer: SnapshotStateObserver by lazyObserver

    /** Whether [observer] was created. */
    val isStarted: Boolean get() = lazyObserver.isInitialized()

    /**
     * The scope each node records its reads under, from its first read until [clear] drops them. The observer
     * keeps a change it queued for a scope after [clear], so a node that observes again gets a new scope, and
     * that change reaches no forwarder.
     */
    private val readScopes = IdentityHashMap<Any, ReadScope>()

    /**
     * One forwarder per distinct `onChanged` instance, by identity as the observer groups reads, kept while any
     * modifier node observes under it: it drops a change reported for a node that is no longer attached or that
     * [clear] has since dropped, which [clear] cannot withdraw once the observer has queued it.
     */
    private val modifierForwarders = IdentityHashMap<(Nothing) -> Unit, Forwarder<*>>()

    /** The forwarders of component nodes, kept apart since one `onChanged` may serve both kinds. */
    private val componentForwarders = IdentityHashMap<(Nothing) -> Unit, Forwarder<*>>()

    /** Whether the observer is delivering changes, during which a cleared scope waits in [deferredClears]. */
    internal var isDelivering = false
        private set

    /** The scopes cleared during a delivery, cleared from the observer when that delivery ends. */
    private val deferredClears: MutableSet<ReadScope> = Collections.newSetFromMap(IdentityHashMap())

    /** The block [guardedBlock] runs next; read at its start, so a nested observation may replace it. */
    private var pendingBlock: (() -> Unit)? = null

    /** What [guardedBlock] caught, rethrown once the observer has restored its read state. */
    private var failure: Throwable? = null

    /** Created once so an observation allocates nothing; catches inside the observer's read scope. */
    private val guardedBlock: () -> Unit = {
        failure = runCatching { pendingBlock?.invoke() }.exceptionOrNull()
    }

    /** Runs [block], recording its reads under the modifier [node] and [onChanged]. */
    fun <T : SwingModifier.Node> observeReads(
        node: T,
        onChanged: (T) -> Unit,
        block: () -> Unit,
    ) = observeScopeReads(modifierForwarders, node, onChanged, SwingModifier.Node::isAttached, block)

    /** Runs [block], recording its reads under the component [node] and [onChanged]. */
    fun <N : SwingComponentNode<*>> observeReads(
        node: N,
        onChanged: (N) -> Unit,
        block: () -> Unit,
    ) = observeScopeReads(componentForwarders, node, onChanged, SwingComponentNode<*>::isAttached, block)

    private fun <T : Any> observeScopeReads(
        forwarders: IdentityHashMap<(Nothing) -> Unit, Forwarder<*>>,
        node: T,
        onChanged: (T) -> Unit,
        isAttached: (T) -> Boolean,
        block: () -> Unit,
    ) {
        @Suppress("UNCHECKED_CAST") // Each forwarder is stored under its onChanged, in its kind's map.
        val forwarder = forwarders.getOrPut(onChanged) { Forwarder(onChanged, isAttached) } as Forwarder<T>
        val scope = readScopes.getOrPut(node) { ReadScope(node) }
        forwarder.scopes += scope
        pendingBlock = block
        try {
            observer.observeReads(scope, forwarder, guardedBlock)
        } finally {
            pendingBlock = null
        }
        failure?.let {
            failure = null
            throw it
        }
    }

    /** Drops every read recorded under the modifier [node], without creating the observer where none was created. */
    fun clear(node: SwingModifier.Node) = clearScope(modifierForwarders, node)

    /** Drops every read recorded under the component [node], without creating the observer where none was created. */
    fun clear(node: SwingComponentNode<*>) = clearScope(componentForwarders, node)

    private fun clearScope(
        forwarders: IdentityHashMap<(Nothing) -> Unit, Forwarder<*>>,
        node: Any,
    ) {
        val scope = readScopes.remove(node) ?: return
        if (isDelivering) {
            // A forwarder left empty stays, so a node observing again before the delivery ends reuses its group.
            forwarders.values.forEach { it.scopes.remove(scope) }
            deferredClears += scope
            return
        }
        observer.clear(scope)
        forwarders.values.removeIf { forwarder ->
            forwarder.scopes.remove(scope)
            forwarder.scopes.isEmpty()
        }
    }

    /**
     * Runs [callback], deferring read removal until the outermost delivery ends, even if a callback throws.
     * Empty forwarders are retained during delivery so a node observing again can reuse its callback group.
     */
    fun deliver(callback: () -> Unit) {
        val outer = isDelivering
        isDelivering = true
        try {
            callback()
        } finally {
            isDelivering = outer
            if (!outer && deferredClears.isNotEmpty()) {
                observer.clearIf { it in deferredClears }
                deferredClears.clear()
                modifierForwarders.values.removeIf { it.scopes.isEmpty() }
                componentForwarders.values.removeIf { it.scopes.isEmpty() }
            }
        }
    }

    /** Stops the observer and drops its reads, if it was created. */
    fun dispose() {
        if (isStarted) {
            observer.stop()
            observer.clear()
            modifierForwarders.clear()
            componentForwarders.clear()
            readScopes.clear()
            deferredClears.clear()
        }
    }
}

/** The reads of one [node] from its first read until they are cleared. */
private class ReadScope(
    val node: Any,
)

/**
 * Calls [onChanged] with the node of a scope that is still attached and still observes under it, recording the scopes
 * that do.
 */
private class Forwarder<T : Any>(
    private val onChanged: (T) -> Unit,
    private val isAttached: (T) -> Boolean,
) : (ReadScope) -> Unit {
    val scopes: MutableSet<ReadScope> = Collections.newSetFromMap(IdentityHashMap())

    override fun invoke(scope: ReadScope) {
        if (scope !in scopes) return
        @Suppress("UNCHECKED_CAST") // Only this forwarder's own observeReads records a scope under it, for a T.
        val target = scope.node as T
        if (isAttached(target)) runReportingUncaught { onChanged(target) }
    }
}
