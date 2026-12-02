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
import org.jetbrains.compose.swing.modifier.ComponentNodeType
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeType
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.WriteMode
import org.jetbrains.compose.swing.modifier.isStandingFor
import org.jetbrains.compose.swing.modifier.notifyDeclaredNodes
import org.jetbrains.compose.swing.modifier.refreshOrReplay
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed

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
 * Automatic local refreshes on one component run together in modifier declaration order.
 */
public interface CompositionLocalConsumerModifierNode

/** Local reads on one attachment. A read outside observation requires the map-change fallback. */
@JvmInline
internal value class LocalReadMode private constructor(
    private val value: Byte,
) {
    fun afterRead(observed: Boolean): LocalReadMode =
        when {
            !observed -> LocalReadMode(2)
            this == Unread -> ObservedOnly
            else -> this
        }

    companion object {
        val Unread = LocalReadMode(0)
        val ObservedOnly = LocalReadMode(1)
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

internal fun <T> SwingNodeHolder<*>.readCompositionLocal(local: CompositionLocal<T>): T =
    OwnerSnapshotObserver.readLocal(null, this, local)

/** The local values read by one observation, including reads from other holders. */
internal class ObservedCompositionLocalReads {
    private val reads = ArrayList<LocalRead<*>>()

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
        reads.fastForEachIndexed { index, previous ->
            if (previous.isFor(map, local)) {
                reads[index] = read
                return value
            }
        }
        reads.add(read)
        return value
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
        fun isFor(
            map: State<CompositionLocalMap>,
            local: CompositionLocal<*>,
        ): Boolean = this.map === map && this.local === local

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
    private var laidOut = false

    override fun run() {
        if (holder.owner !== owner || !holder.isAttached) return
        holder.refreshStyle()
        val state = holder.modifierState ?: return
        val previous = state.beginWrite()
        val handed = state.unfinishedPass.handedNodes
        var failure = collectFailure(null) { holder.declaration.duringLayoutPass { refreshRecords() } }
        if (failure == null) state.endWrite(previous, null)
        failure =
            collectFailure(failure) {
                if (laidOut) {
                    holder.component.revalidate()
                    (holder.component.parent ?: holder.component).repaint()
                }
                if (needsDeclaredNodes) holder.notifyDeclaredNodes(chainChanged = true, handedNodes = handed)
            }
        failure?.let { throw it }
    }

    private fun refreshRecords() {
        var failure: Throwable? = null
        records?.standing(null, null)?.fastForEach { record ->
            if (record.isStandingFor(null, null) && record.isAttached) {
                var completed = false
                failure =
                    collectFailure(failure) {
                        refreshRecord(record)
                        completed = true
                    }
                if (!completed) rewriting = false
            }
        }
        failure?.let { throw it }
    }

    private fun refreshRecord(record: NodeRecord<*, *>) {
        if (record is ComponentNodeRecord<*, *>) {
            val style = record.node as? StyleNode
            if (style == null) refresh(record) else refreshStyle(record, style)
        } else if (refreshLocalMap && record.nodeType === ParentLayoutNodeType && record.node.refreshesOnLocalMap) {
            laidOut = true
        }
    }

    private fun refreshStyle(
        record: ComponentNodeRecord<*, *>,
        style: StyleNode,
    ) {
        if (style.isStale) {
            if (refreshLocalMap) {
                records?.fastForEach {
                    if (it.isStandingFor(ComponentNodeType, style) && it.node.refreshesOnLocalMap) {
                        it.node.needsLocalRefresh = true
                    }
                }
            }
            val mode = if (rewriting) WriteMode.RewriteEqual else WriteMode.ReuseEqual
            if (record.refresh(holder.component, diagnostics, mode)) needsDeclaredNodes = true
            rewriting = true
        } else {
            if (rewriting) style.propertyDeclarations?.refresh(WriteMode.RewriteEqual)
            records?.standing(ComponentNodeType, style)?.fastForEach { nested ->
                if (nested is ComponentNodeRecord<*, *>) refresh(nested)
            }
        }
        if (refreshLocalMap && style.layoutRefreshesOnLocalMap) laidOut = true
    }

    private fun refresh(record: ComponentNodeRecord<*, *>) {
        if (!record.isStanding) return
        val writes = record.writesProperties
        val refresh = record.node.needsLocalRefresh || (refreshLocalMap && record.node.refreshesOnLocalMap)
        if (!refresh && !(rewriting && writes)) return
        if (refresh) record.node.needsLocalRefresh = true
        val mode = if (rewriting && writes) WriteMode.RewriteEqual else WriteMode.ReuseEqual
        if (record.refreshOrReplay(holder.component, diagnostics, mode)) needsDeclaredNodes = true
        if (writes) rewriting = true
    }
}
