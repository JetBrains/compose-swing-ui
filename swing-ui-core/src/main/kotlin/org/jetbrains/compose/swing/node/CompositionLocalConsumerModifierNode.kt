// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalMap
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeType
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.util.fastForEach

/**
 * Opts a [SwingModifier.Node] subtype into reading a [CompositionLocal] the node's component was declared
 * under, through [currentValueOf].
 *
 * A new local map invalidates property, parent-layout and paint outputs. Read a local when producing an output,
 * or in [observeReads] to receive a callback when the value changes.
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
    return if (holder.owner?.snapshotObserver?.observingLocals == true) {
        holder.observedCompositionLocals.read(local)
    } else {
        holder.compositionLocalMap[local]
    }
}

/** Makes local reads observe replacement of their providers as well as changes to their values. */
internal class ObservedCompositionLocals(
    initialMap: CompositionLocalMap,
) {
    private val map = mutableStateOf(initialMap, referentialEqualityPolicy())

    fun update(value: CompositionLocalMap) {
        map.value = value
    }

    fun <T> read(local: CompositionLocal<T>): T = derivedStateOf(referentialEqualityPolicy()) { map.value[local] }.value
}

/** Marks an attached consumer's outputs after its component receives a different local map. */
internal fun SwingNodeHolder<*>.invalidateLocalConsumers() {
    val state = modifierState ?: return
    var layout = false
    var paint = false
    var hasConsumers = false
    state.records?.fastForEach { record ->
        val node = record.attachedLocalConsumer() ?: return@fastForEach
        hasConsumers = true
        if (node is StyleNode) node.markDirty()
        if (node is PropertyModifierNode) state.propertySlots().invalidate()
        if (record.nodeType === ParentLayoutNodeType) {
            layout = true
        } else if (node !is StyleNode) {
            paint = true
            if (node.shouldAutoInvalidate) state.propertyUpdates.markDeclaredNodesChanged()
        }
    }
    if (hasConsumers) owner?.onRequestPropertyUpdate(this)
    if (paint) component.repaint()
    if (layout) {
        component.revalidate()
        (component.parent ?: component).repaint()
    }
}

private fun NodeRecord<*, *>.attachedLocalConsumer(): SwingModifier.Node? {
    if (!isStanding || !isAttached) return null
    return node.takeIf { it is CompositionLocalConsumerModifierNode }
}
