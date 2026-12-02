// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocal
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeType
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.refreshRecord
import org.jetbrains.compose.swing.util.fastForEach

/**
 * Opts a [SwingModifier.Node] subtype into reading a [CompositionLocal] the node's component was declared
 * under, through [currentValueOf]. The counterpart of AndroidX `CompositionLocalConsumerModifierNode`.
 *
 * When a static local changes value or a local starts or stops being provided, a [PropertyModifierNode]
 * reapplies its properties. For a [SwingModifier.ComponentNode] with a direct element update,
 * [update][SwingModifier.NodeElement.update] runs again while the element still
 * [needs the node][SwingModifier.NodeElement.needsNode].
 * A [ParentLayoutNode][org.jetbrains.compose.swing.layout.ParentLayoutNode] triggers layout and repaint.
 *
 * A dynamic local read in an element's `update` triggers another `update` when its value changes while
 * the element still needs the node. To follow a dynamic local in a `ParentLayoutNode`, read it inside
 * [observeReads]. A read in [onAttach][SwingModifier.Node.onAttach] takes the value at attachment.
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

/** Refreshes local consumers and resolves their properties in declaration order. */
internal fun SwingNodeHolder<*>.refreshLocalConsumers() {
    val state = modifierState ?: return
    val diagnostics = requireOwner().diagnostics
    var needsDeclaredNodes = false
    var laidOut = false
    state.updateProperties(this, { needsDeclaredNodes }) {
        state.records?.toList()?.fastForEach { record ->
            if (!record.isStanding || !record.isAttached) return@fastForEach
            val node = record.node
            if (!node.refreshesOnLocalMap) return@fastForEach
            when {
                record.nodeType === ParentLayoutNodeType -> laidOut = true
                node is PropertyModifierNode -> state.propertySlots().invalidate()
                else -> needsDeclaredNodes = state.refreshRecord(record, component, diagnostics) || needsDeclaredNodes
            }
        }
        if (laidOut) {
            component.revalidate()
            (component.parent ?: component).repaint()
        }
    }
}
