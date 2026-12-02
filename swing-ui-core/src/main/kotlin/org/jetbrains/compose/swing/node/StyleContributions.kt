// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.modifier.ComponentNodeType
import org.jetbrains.compose.swing.modifier.SwingModifierState
import org.jetbrains.compose.swing.style.StyleElement
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.style.hasStylePublisher
import org.jetbrains.compose.swing.util.fastForEach

internal fun SwingModifierState.finishStyleReconciliation() {
    var previous: StyleNode? = null
    firstStyle = null
    records?.fastForEach { record ->
        if (record.declaringNode == null && record.isAttached) {
            val style = record.node as? StyleNode
            if (style != null) {
                style.previousStyle = previous
                style.nextStyle = null
                if (previous == null) firstStyle = style else previous.nextStyle = style
                previous = style
            }
        }
    }
}

/** Visits style declarations in order without walking their property records. */
internal inline fun SwingModifierState.forEachStyle(
    holder: SwingNodeHolder<*>,
    block: (StyleNode) -> Unit,
) {
    if (holder.owner?.updateBatch?.diffingState === this) {
        records?.fastForEach { record ->
            if (record.isStandingFor(ComponentNodeType, null)) {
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

internal fun NodeHolder.invalidateMovedStyles(batch: ComponentUpdateBatch) {
    if (deactivated || owner?.updateBatch !== batch) return
    if (this is SwingNodeHolder<*>) invalidateOwnStylesAfterMove()
    children.fastForEach { it.invalidateMovedStyles(batch) }
}

private fun SwingNodeHolder<*>.invalidateOwnStylesAfterMove() {
    val state = modifierState ?: return
    val hasDormantStyle = state.hasDormantStyle
    var hasStyle = false
    var mayLoseDemand = false
    state.forEachStyle(this) {
        hasStyle = true
        it.markDirty()
        if (it.canBecomeDormant) mayLoseDemand = true
    }
    val hasPublisher = (hasDormantStyle || mayLoseDemand) && hasStylePublisher()
    val needsDemandUpdate = if (hasPublisher) hasDormantStyle else mayLoseDemand
    if (needsDemandUpdate) {
        requestDemandUpdate()
    } else if (hasStyle) {
        owner?.onRequestPropertyUpdate(this)
    }
}

/** Resolves each dirty style before reading the property nodes it contributes. */
internal fun SwingNodeHolder<*>.resolveStyleContributions() {
    val state = modifierState ?: return
    var failure: Throwable? = null
    val applying = !state.finished || owner?.updateBatch?.isRunning == true
    state.forEachStyle(this) { style ->
        if (!applying) {
            failure = collectFailure(failure) { style.resolveContribution() }
        } else {
            style.resolveContribution()
        }
    }
    failure?.let { throw it }
}

internal fun SwingModifierState.hasDirtyOutputs(holder: SwingNodeHolder<*>): Boolean =
    propertyUpdates.declaredNodesChanged || hasDirtyProperties || hasDirtyStyles(holder)

private fun SwingModifierState.hasDirtyStyles(holder: SwingNodeHolder<*>): Boolean {
    forEachStyle(holder) { if (it.needsResolution) return true }
    return false
}

private val SwingModifierState.hasDormantStyle: Boolean
    get() =
        records?.positions?.hasDormantElement { it is StyleElement<*, *> }
            ?: (
                records?.trailingDormantStyle != null ||
                    (
                        positionalCount == 0 &&
                            settledModifier.foldIn(false) { found, element -> found || element is StyleElement<*, *> }
                    )
            )
