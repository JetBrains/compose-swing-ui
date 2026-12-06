// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalMap
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.modifier.ComponentNodeRecord
import org.jetbrains.compose.swing.modifier.DeclaredNodesListener
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeType
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.SwingModifierState
import org.jetbrains.compose.swing.modifier.WriteMode
import org.jetbrains.compose.swing.modifier.notifyDeclaredNodes
import org.jetbrains.compose.swing.modifier.refreshOrReplay
import org.jetbrains.compose.swing.modifier.settleDelegateDeclarations
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastForEach
import java.util.IdentityHashMap

/**
 * Opts a [SwingModifier.Node] subtype into reading a [CompositionLocal] the node's component was declared
 * under, through [currentValueOf]. The counterpart of AndroidX `CompositionLocalConsumerModifierNode`.
 *
 * A read inside [observeReads] invalidates its callback when the identity of the local's value changes.
 * If a node reads outside [observeReads] and the local map changes, the
 * [update][SwingModifier.NodeElement.update] of a [SwingModifier.ComponentNode]'s element runs again, and the parent
 * measures, places and paints the component of a
 * [ParentLayoutNode][org.jetbrains.compose.swing.layout.ParentLayoutNode] again. A dynamic local read in a
 * `ComponentNode` element's `update` runs that `update` again when its value changes; to follow a dynamic local's
 * value in a `ParentLayoutNode`, read it inside [observeReads]. A read in
 * [onAttach][SwingModifier.Node.onAttach] is taken once per attach. For a `ComponentNode`, that read also
 * qualifies its element for an update when the local map changes.
 * Automatic local refreshes on one component run together in modifier declaration order. If a refresh changes
 * the declared nodes, the component's [DeclaredNodesListener] receives the nodes that remain after the refresh.
 */
public interface CompositionLocalConsumerModifierNode

/** Local reads on one attachment. A read outside observation requires the map-change fallback. */
@JvmInline
internal value class LocalReadMode private constructor(
    private val value: Byte,
) {
    fun afterRead(observed: Boolean): LocalReadMode =
        when {
            !observed -> Unobserved
            this == Unread -> ObservedOnly
            else -> this
        }

    companion object {
        val Unread = LocalReadMode(0)
        val ObservedOnly = LocalReadMode(1)
        val Unobserved = LocalReadMode(2)
    }
}

/**
 * The value [local] resolves to in the composition scope where this node's component was declared.
 * Answers for every [CompositionLocal] in scope there.
 *
 * @throws IllegalStateException if the node is not attached.
 */
public fun <T, N> N.currentValueOf(
    local: CompositionLocal<T>,
): T where N : SwingModifier.Node, N : CompositionLocalConsumerModifierNode {
    val holder = checkNotNull(holder) { "Node is not attached" }
    return OwnerSnapshotObserver.readLocal(this, holder, local)
}

/** The local values read by one observation, including reads from other holders. */
internal class ObservedCompositionLocalReads {
    private val reads = ArrayList<LocalRead<*>>()
    private var indices: IdentityHashMap<State<CompositionLocalMap>, IdentityHashMap<CompositionLocal<*>, Int>>? =
        IdentityHashMap(1)

    fun <T> read(
        holder: SwingNodeHolder<*>,
        local: CompositionLocal<T>,
    ): T {
        val map =
            holder.observedLocalMap
                ?: mutableStateOf(holder.compositionLocalMap, referentialEqualityPolicy()).also {
                    holder.observedLocalMap = it
                }
        val value = Snapshot.withoutReadObservation { map.value[local] }
        val read = LocalRead(map, local, value)
        val localIndices = checkNotNull(indices).getOrPut(map) { IdentityHashMap(1) }
        val index = localIndices[local]
        if (index == null) {
            localIndices[local] = reads.size
            reads.add(read)
        } else {
            reads[index] = read
        }
        return value
    }

    internal fun finishRecording() {
        indices = null
    }

    fun observeValues(): Boolean {
        var changed = false
        reads.fastForEach { if (it.hasChanged()) changed = true }
        return changed
    }

    private class LocalRead<T>(
        private val map: State<CompositionLocalMap>,
        private val local: CompositionLocal<T>,
        private val value: T,
    ) {
        fun hasChanged(): Boolean = map.value[local] !== value
    }
}

/** Whether this holder's modifier holds a slot whose node is a [CompositionLocalConsumerModifierNode]. */
internal fun SwingNodeHolder<*>.observesLocals(): Boolean {
    var observes = false
    modifierState?.records?.fastForEach {
        if (it.isStandingFor(null, null) && it.node.holdsLocalConsumers) observes = true
    }
    return observes
}

/** Refreshes stale declarations together so that each later property writer takes one turn. */
internal class LocalConsumerRefresh(
    override val holder: SwingNodeHolder<*>,
    private val owner: SwingCompositionOwner,
    var refreshLocalMap: Boolean,
) : ObservedChange {
    override val order: Int get() = 1

    private val diagnostics get() = owner.diagnostics
    private val records get() = holder.modifierState?.records
    private var rewriting = false
    private var needsDeclaredNodes = false

    override fun run() {
        if (holder.owner !== owner || !holder.isAttached) return
        val state = holder.modifierState ?: return
        val previous = state.beginWrite()
        val handed = state.unfinishedPass.handedNodes
        var failure = collectFailure(null) { holder.declaration.duringLayoutPass { refreshRecords(state) } }
        state.endWrite(previous, null)
        if (failure == null) {
            failure = collectFailure(null) { holder.settleDelegateDeclarations(rewriteAfterPending = true) }
        }
        failure =
            collectFailure(failure) {
                if (refreshesLayout()) {
                    holder.component.revalidate()
                    (holder.component.parent ?: holder.component).repaint()
                }
                if (needsDeclaredNodes) {
                    holder.notifyDeclaredNodes(chainChanged = true, handedNodes = handed)
                }
            }
        failure?.let { throw it }
    }

    private fun refreshRecords(state: SwingModifierState) {
        var failure: Throwable? = null
        records?.fastForEach { record ->
            if (record is ComponentNodeRecord<*, *> && record.isStanding && wantsRefresh(record.node)) {
                record.node.needsLocalRefresh = true
            }
        }
        records?.fastForEach { record ->
            if (record !is ComponentNodeRecord<*, *> || !record.isRefreshable()) return@fastForEach
            var completed = false
            val passFailed = failure != null
            failure =
                collectFailure(failure) {
                    if (passFailed) refreshAfterFailure(state, record) else refresh(record)
                    completed = true
                }
            if (!completed) rewriting = false
            if (record.node.delegatingNode
                    ?.declarations
                    ?.hasPending == true
            ) {
                failure?.let { throw it }
                return
            }
        }
        failure?.let { throw it }
    }

    private fun ComponentNodeRecord<*, *>.isRefreshable(): Boolean = isStanding && isAttached && !pendingAttach

    private fun refreshesLayout(): Boolean =
        refreshLocalMap &&
            records?.fastAny { record ->
                record.nodeType === ParentLayoutNodeType && record.isStanding && record.isAttached &&
                    !record.pendingAttach && record.node.refreshesParentLayoutOnLocalMap
            } == true

    private fun wantsRefresh(node: SwingModifier.Node): Boolean =
        node.needsLocalRefresh || (refreshLocalMap && node.refreshesOnLocalMap)

    private fun refreshAfterFailure(
        state: SwingModifierState,
        record: ComponentNodeRecord<*, *>,
    ) {
        val declarations = record.node.delegatingNode?.declarations ?: return refresh(record)
        val wasApplying = state.applyingChain
        state.applyingChain = true
        try {
            refresh(record)
        } finally {
            declarations.discard()
            state.applyingChain = wasApplying
        }
    }

    private fun refresh(record: ComponentNodeRecord<*, *>) {
        val writes = record.writesProperties
        val standing = record.isStanding
        val node = record.node
        val refresh = standing && wantsRefresh(node)
        val replays = standing && rewriting && writes
        if (!refresh && !replays) return
        if (refresh) node.needsLocalRefresh = true
        val mode = if (rewriting && writes) WriteMode.RewriteEqual else WriteMode.ReuseEqual
        if (record.refreshOrReplay(holder.component, diagnostics, mode)) needsDeclaredNodes = true
        if (writes || record.writesProperties) rewriting = true
    }
}
