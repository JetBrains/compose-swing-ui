// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocal
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.modifier.ComponentNodeRecord
import org.jetbrains.compose.swing.modifier.ComponentNodeType
import org.jetbrains.compose.swing.modifier.DeclaredNodesListener
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeType
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.WriteMode
import org.jetbrains.compose.swing.modifier.isStandingFor
import org.jetbrains.compose.swing.modifier.notifyDeclaredNodes
import org.jetbrains.compose.swing.modifier.refreshOrReplay
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastForEach

/**
 * Opts a [SwingModifier.Node] subtype into reading a [CompositionLocal] the node's component was declared
 * under, through [currentValueOf]. The counterpart of AndroidX `CompositionLocalConsumerModifierNode`.
 *
 * When a static local changes value, or a local starts or stops being provided, where the component was declared,
 * every node implementing this reacts, whether or not it read that local: the
 * [update][SwingModifier.NodeElement.update] of a [SwingModifier.ComponentNode]'s element runs again, and the parent
 * measures, places and paints the component of a
 * [ParentLayoutNode][org.jetbrains.compose.swing.layout.ParentLayoutNode] again. A dynamic local read in a
 * `ComponentNode` element's `update` runs that `update` again when its value changes; to follow a dynamic local's
 * value in a `ParentLayoutNode`, read it inside [observeReads]. Any other read, such as one in
 * [onAttach][SwingModifier.Node.onAttach], is taken once per attach.
 */
public interface CompositionLocalConsumerModifierNode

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
    return holder.compositionLocalMap[local]
}

/** Whether this holder's modifier holds a slot whose node is a [CompositionLocalConsumerModifierNode]. */
internal fun SwingNodeHolder<*>.observesLocals(): Boolean {
    var observes = false
    modifierState?.records?.fastForEach {
        if (it.isStandingFor(null, null) && it.node.holdsLocalConsumers) observes = true
    }
    return observes
}

/**
 * Runs consumer component slots' `update` again, with that of every property slot declared after the first
 * consumer one, lays out and repaints the parent of consumer layout slots, and hands the [DeclaredNodesListener]
 * its nodes where a rewritten node automatically invalidates its consumer.
 */
internal fun SwingNodeHolder<*>.refreshLocalConsumers(refreshLocalMap: Boolean = true) {
    val state = modifierState ?: return
    val owner = owner ?: return
    val refresh = LocalConsumerRefresh(this, owner, refreshLocalMap)
    val handed =
        state.writeModifier {
            declaration.duringLayoutPass { refresh.run() }
            null
        }
    if (refresh.laidOut) {
        component.revalidate()
        (component.parent ?: component).repaint()
    }
    if (refresh.needsDeclaredNodes) notifyDeclaredNodes(chainChanged = true, handedNodes = handed)
}

private class LocalConsumerRefresh(
    private val holder: SwingNodeHolder<*>,
    owner: SwingCompositionOwner,
    private val refreshLocalMap: Boolean,
) {
    private val diagnostics = owner.diagnostics
    private val records get() = holder.modifierState?.records
    private var rewriting = false
    var needsDeclaredNodes = false
        private set
    var laidOut = false
        private set

    fun run() {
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
        val resolves = style.isStale || (refreshLocalMap && style.refreshesOnLocalMap)
        if (resolves) {
            val replay = rewriting || hasAffectedPropertyWriter(style)
            val mode = if (replay) WriteMode.RewriteEqual else WriteMode.ReuseEqual
            if (record.refresh(holder.component, diagnostics, mode)) needsDeclaredNodes = true
            rewriting = true
        } else if (rewriting) {
            style.propertyDeclarations?.refresh(WriteMode.RewriteEqual)
        }

        refreshNested(style, resolves)
        if (refreshLocalMap && style.layoutRefreshesOnLocalMap) laidOut = true
    }

    private fun hasAffectedPropertyWriter(style: StyleNode): Boolean =
        records?.standing(ComponentNodeType, style)?.fastAny {
            it is ComponentNodeRecord<*, *> && it.writesProperties && needsRefresh(it.node)
        } == true

    private fun refreshNested(
        style: StyleNode,
        resolves: Boolean,
    ) {
        records?.standing(ComponentNodeType, style)?.fastForEach { nested ->
            if (nested is ComponentNodeRecord<*, *> && (!resolves || !nested.writesProperties)) {
                refresh(nested)
            }
        }
    }

    private fun refresh(record: ComponentNodeRecord<*, *>) {
        if (!record.isStanding || !record.isAttached) return
        val writes = record.writesProperties
        val affected = needsRefresh(record.node)
        if (!affected && !(rewriting && writes)) return
        val mode = if (rewriting && writes) WriteMode.RewriteEqual else WriteMode.ReuseEqual
        val invalidates =
            if (affected) {
                record.refresh(holder.component, diagnostics, mode)
            } else {
                record.refreshOrReplay(holder.component, diagnostics, mode)
            }
        if (invalidates) needsDeclaredNodes = true
        if (writes) rewriting = true
    }

    private fun needsRefresh(node: SwingModifier.ComponentNode<*>): Boolean =
        node.localReadChanged || (refreshLocalMap && node.refreshesOnLocalMap)
}
