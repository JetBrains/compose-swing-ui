// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.snapshots.SnapshotStateObserver
import org.jetbrains.compose.swing.modifier.SwingModifier
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The snapshot observer of one composition, which every attached node records its reads with, using the node
 * itself as the scope: a modifier node, or a component node. Created and started on first use, so a composition that
 * never observes holds none.
 *
 * The observer keeps a change it queued for a node before [clear] dropped the node's reads, so a callback can run for
 * a node that has since detached or moved to another composition.
 *
 * A node's change callback can detach another node. Clearing that node's reads while [SnapshotStateObserver]
 * delivers changes can remove the group of reads it is iterating, so the outermost delivery instead drops, when it
 * ends, the reads of every node cleared during it. A node that observes again after being cleared during a delivery
 * drops its old reads at that observation, whatever callback they were recorded with; the reads it records then
 * belong to its new attachment and are kept.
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

    /** Whether the observer is delivering changes, during which a cleared node keeps its reads until the end. */
    internal var isDelivering = false
        private set

    /** Whether the current observation reads local-map replacements as well as local value state. */
    var observingLocals: Boolean = false
        private set

    /** The nodes cleared during the delivery running, whose reads its end drops unless they observed again since. */
    private val clearedNodes: MutableSet<SwingModifier.Node> = Collections.newSetFromMap(IdentityHashMap())

    /** As [clearedNodes], for component nodes. */
    private val clearedComponents: MutableSet<SwingComponentNode<*>> = Collections.newSetFromMap(IdentityHashMap())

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
    ) {
        if (clearedNodes.remove(node)) observer.clear(node)
        observeScopeReadsWithLocals(node, onChanged, block)
    }

    /** As [observeReads], but a replaced local map does not invalidate the observation. */
    fun <T : SwingModifier.Node> observeReadsIgnoringLocalMap(
        node: T,
        onChanged: (T) -> Unit,
        block: () -> Unit,
    ) {
        if (clearedNodes.remove(node)) observer.clear(node)
        observeScopeReadsWithoutLocals(node, onChanged, block)
    }

    /** Runs [block], recording its reads under the component [node] and [onChanged]. */
    fun <N : SwingComponentNode<*>> observeReads(
        node: N,
        onChanged: (N) -> Unit,
        block: () -> Unit,
    ) {
        if (clearedComponents.remove(node)) observer.clear(node)
        observeScopeReadsWithLocals(node, onChanged, block)
    }

    private fun <T : Any> observeScopeReadsWithLocals(
        node: T,
        onChanged: (T) -> Unit,
        block: () -> Unit,
    ) {
        val previous = observingLocals
        observingLocals = true
        try {
            observeScopeReads(node, onChanged, block)
        } finally {
            observingLocals = previous
        }
    }

    private fun <T : Any> observeScopeReadsWithoutLocals(
        node: T,
        onChanged: (T) -> Unit,
        block: () -> Unit,
    ) {
        val previous = observingLocals
        observingLocals = false
        try {
            observeScopeReads(node, onChanged, block)
        } finally {
            observingLocals = previous
        }
    }

    private fun <T : Any> observeScopeReads(
        node: T,
        onChanged: (T) -> Unit,
        block: () -> Unit,
    ) {
        pendingBlock = block
        try {
            observer.observeReads(node, onChanged, guardedBlock)
        } finally {
            pendingBlock = null
        }
        failure?.let {
            failure = null
            throw it
        }
    }

    /** Drops every read recorded under the modifier [node], without creating the observer where none was created. */
    fun clear(node: SwingModifier.Node) {
        if (!isStarted) return
        if (isDelivering) clearedNodes += node else observer.clear(node)
    }

    /** Drops every read recorded under the component [node], without creating the observer where none was created. */
    fun clear(node: SwingComponentNode<*>) {
        if (!isStarted) return
        if (isDelivering) clearedComponents += node else observer.clear(node)
    }

    /**
     * Runs [callback]. The outermost delivery then drops the reads of every node cleared during it that has not
     * observed since, even if a callback throws.
     */
    fun deliver(callback: () -> Unit) {
        val outer = isDelivering
        isDelivering = true
        try {
            callback()
        } finally {
            isDelivering = outer
            if (!outer && (clearedNodes.isNotEmpty() || clearedComponents.isNotEmpty())) {
                observer.clearIf { scope ->
                    when (scope) {
                        is SwingModifier.Node -> scope in clearedNodes
                        is SwingComponentNode<*> -> scope in clearedComponents
                        else -> error("Reads are recorded only under modifier and component nodes: $scope")
                    }
                }
                clearedNodes.clear()
                clearedComponents.clear()
            }
        }
    }

    /** Stops the observer and drops its reads, if it was created. */
    fun dispose() {
        if (isStarted) {
            observer.stop()
            observer.clear()
            clearedNodes.clear()
            clearedComponents.clear()
        }
    }
}
