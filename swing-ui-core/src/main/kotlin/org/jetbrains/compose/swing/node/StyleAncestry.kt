// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.modifier.ComponentNodeType
import org.jetbrains.compose.swing.modifier.SwingModifierState
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.modifier.isStandingFor
import org.jetbrains.compose.swing.style.StyleElement
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.style.StyleTraversalKey
import org.jetbrains.compose.swing.style.UnstyledComponent
import org.jetbrains.compose.swing.style.collectsNothingUnder
import org.jetbrains.compose.swing.util.fastForEach

internal fun SwingModifierState.finishStyleReconciliation() {
    var previous: StyleNode? = null
    firstStyle = null
    records?.fastForEach { record ->
        if (record.isStandingFor(ComponentNodeType, null)) {
            val style = record.node as? StyleNode
            if (style != null) {
                style.nextStyle = null
                if (previous == null) firstStyle = style else previous.nextStyle = style
                previous = style
            }
        }
    }
}

/** The first standing style declaration. */
internal val SwingModifierState.styleNode: StyleNode? get() = firstStyle

/** Visits style declarations in order without walking their property records. */
internal inline fun SwingModifierState.forEachStyle(
    holder: SwingNodeHolder<*>? = null,
    block: (StyleNode) -> Unit,
) {
    val batch = holder?.owner?.updateBatch
    if (batch != null && batch.diffingState === this) {
        (batch.diffingRecords ?: records)?.fastForEach { record ->
            if (record != null && record.isStandingFor(ComponentNodeType, null)) {
                val style = record.node as? StyleNode
                if (style != null) block(style)
            }
        }
    } else {
        var style = firstStyle
        while (style != null) {
            val next = style.nextStyle
            block(style)
            style = next
        }
    }
}

/**
 * Whether the style declarations of this node's applied modifier, or the unstyled declaration where it declares
 * none, that can collect something under the current ancestors are not the ones holding a slot. The ancestors
 * decide that for every declaration of a node at once, so comparing their counts is enough.
 */
private fun SwingNodeHolder<*>.hasStaleStyleSlots(state: SwingModifierState): Boolean {
    var slots = 0
    state.forEachStyle(this) { slots++ }
    var styles = 0
    var collecting = 0
    state.declared.foldIn(Unit) { _, element ->
        if (element is StyleElement<*, *>) {
            styles++
            if (!element.collectsNothingUnder(this)) collecting++
        }
    }
    if (styles == 0 && !UnstyledComponent.collectsNothingUnder(this)) collecting++
    return collecting != slots
}

/** Holds descendant styles for refresh in component order. */
internal fun SwingNodeHolder<*>.restyleBelow() {
    val owner = owner ?: return
    flattenedChildren.fastForEach { it.restyleComponentSubtree(owner, refreshExisting = true) }
    owner.scheduleRestyles()
}

/** Holds a moved subtree for refresh against its destination. */
internal fun NodeHolder.restyleSubtree(refreshExisting: Boolean) {
    val owner = owner ?: return
    if (!owner.traversalKeys.hasNodes(StyleTraversalKey)) return
    val components = ArrayList<SwingNodeHolder<*>>()
    flattenInto(components)
    components.fastForEach { it.restyleComponentSubtree(owner, refreshExisting) }
    owner.scheduleRestyles()
}

private fun SwingNodeHolder<*>.restyleComponentSubtree(
    owner: SwingCompositionOwner,
    refreshExisting: Boolean,
) {
    if (this.owner !== owner || deactivated) return
    val state = modifierState
    if (state != null) {
        if (refreshExisting) state.forEachStyle(this) { it.isStale = true }
        state.ancestorsChanged = true
        owner.updateBatch.observedChanges.refreshComponent(this)
    }
    flattenedChildren.fastForEach { it.restyleComponentSubtree(owner, refreshExisting) }
}

/** Updates declarations whose need for a style node changed with their ancestry. */
internal fun SwingNodeHolder<*>.refreshStyle() {
    val state = modifierState ?: return
    if (!state.ancestorsChanged) return
    state.ancestorsChanged = false
    if (state.finished && hasStaleStyleSlots(state)) {
        state.forEachStyle(this) { if (it.isStale) it.needsLocalRefresh = true }
        applyModifierDiff(state.declared)
    }
}

private fun SwingCompositionOwner.scheduleRestyles() {
    val batch = updateBatch
    if (!batch.holdsObservedChanges && batch.observedChanges.hasPending) {
        batch.observedChanges.awaitApply(this)
    }
}
