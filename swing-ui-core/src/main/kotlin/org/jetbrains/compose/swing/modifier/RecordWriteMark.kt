// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.style.StyleNode
import java.awt.Component

/**
 * What an owner of node records keeps about the writes of its records: a write marks itself in flight when it starts
 * and clears the mark when it ends without a throw. A write that starts while the mark is still set follows one that
 * threw, so it updates every retained record, whether or not an equal element would be reused.
 *
 * The owner keeps the mark private and writes only through [write].
 */
internal class RecordWriteMark {
    private var inFlight = false

    /**
     * Runs [block], the update of the owner's records, with the mark set, and clears it only where [block] returns.
     * [block] is told whether the update follows one that never ended, so no retained record reuses its element.
     */
    inline fun <R> write(block: (retrying: Boolean) -> R): R {
        val retrying = inFlight
        inFlight = true
        val result = block(retrying)
        inFlight = false
        return result
    }
}

/**
 * The marks of the writes of the outer modifier's records, which a style's records leave to the style that declares
 * them.
 */
internal class RecordWrites {
    private val outer = RecordWriteMark()

    /**
     * Runs [block], the update of the records [declaringNode] declares of [nodeType], inside the write mark of their
     * owner: the style, or the outer modifier. [block] is told whether the update is a retry.
     */
    inline fun <R> write(
        declaringNode: SwingModifier.Node?,
        nodeType: ModifierNodeType<*>?,
        block: (retrying: Boolean) -> R,
    ): R =
        if (declaringNode is StyleNode) {
            declaringNode.writeRecords(nodeType, block)
        } else {
            outer.write(block)
        }
}

/**
 * Pushes the element [record] retains onto its node, marking the write in flight on the record's owner until it ends
 * without a throw.
 */
internal fun SwingModifierState.refreshRecord(
    record: NodeRecord<*, *>,
    target: Component,
    diagnostics: SwingCompositionDiagnostics?,
): Boolean = recordWrites.write(record.declaringNode, record.nodeType) { record.refresh(target, diagnostics) }

/**
 * Removes departing nodes together and attaches new nodes in declaration order.
 *
 * The write is marked in flight on the owner of the records it writes until it ends, and a throw leaves the mark
 * set: the next write of those records updates every retained one, so an element that failed to update is not
 * taken for one that already did.
 */
internal fun SwingNodeHolder<*>.updateModifierNodes(
    elements: List<SwingModifier.Element>,
    declaringNode: SwingModifier.ComponentNode<*>? = null,
    nodeType: ModifierNodeType<*>? = null,
): ModifierChanges =
    checkNotNull(modifierState).recordWrites.write(declaringNode, nodeType) { retrying ->
        writeModifierNodes(elements, declaringNode, nodeType, retrying)
    }
