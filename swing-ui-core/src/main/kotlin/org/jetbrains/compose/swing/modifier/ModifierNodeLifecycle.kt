// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachReversed

/**
 * Detaches every node of the modifier from its composition, in [SwingModifierState.standingInUnwindOrder]:
 * the nodes run [SwingModifier.Node.onDetach] as [detachAll] does, and only then is any node marked detached. Every
 * record stays standing, for [attachNodes] to attach the same nodes again.
 *
 * @param holder whose parent declaration changes when layout nodes detach.
 * @param diagnostics where a failing callback is reported, or `null` for none.
 */
internal fun SwingModifierState.detachNodes(
    holder: SwingNodeHolder<*>,
    diagnostics: SwingCompositionDiagnostics?,
) {
    holder.declaration.duringLayoutPass(keepDetachedLayout = true) {
        standingInUnwindOrder().detachAll(diagnostics)
    }
}

/** Reattaches retained records after a composition move. */
internal fun SwingModifierState.attachNodes(
    holder: SwingNodeHolder<*>,
    diagnostics: SwingCompositionDiagnostics?,
) {
    writeModifier {
        val records = records
        val standing = records?.standing(null, null).orEmpty()
        standing.fastForEach { record ->
            if (record is ComponentNodeRecord<*, *>) checkedTarget(record.element, holder.component)
        }
        standing.fastForEach { record -> records?.withdraw(record) }
        val batch = holder.owner?.updateBatch
        val outerState = batch?.diffingState
        val outerRecords = batch?.diffingRecords
        batch?.diffingState = this
        batch?.diffingRecords = standing
        try {
            holder.declaration.duringLayoutPass {
                runEveryStep(
                    {
                        standing.fastForEach { it.node.attach(holder) }
                        standing.fastForEach { it.runAttachLifecycle(this, diagnostics) }
                    },
                    {
                        var failure: Throwable? = null
                        standing.fastForEachReversed { record ->
                            if (!record.isStanding && record.isAttached) {
                                failure = collectFailure(failure) { record.node.detach() }
                            }
                        }
                        failure?.let { throw it }
                    },
                    { records?.order?.commit(null, standing) },
                )
            }
        } finally {
            batch?.diffingState = outerState
            batch?.diffingRecords = outerRecords
        }
        null
    }
}

/**
 * Runs each node's [SwingModifier.Node.onDetach] in order, and only then marks the nodes detached. A step that
 * fails does not stop the others: every lifecycle step is attempted and every node is marked detached, and the
 * first failure propagates with the later ones suppressed on it. A failed library check before a node's callback
 * prevents that callback from running.
 *
 * @param diagnostics where a failing callback is reported, or `null` for none.
 */
internal fun List<NodeRecord<*, *>>.detachAll(diagnostics: SwingCompositionDiagnostics?) {
    var first: Throwable? = null
    fastForEach { record -> first = collectFailure(first) { record.runDetachLifecycle(diagnostics) } }
    fastForEach { record -> first = collectFailure(first) { record.node.detach() } }
    first?.let { throw it }
}

/**
 * Withdraws a record before restoration, then releases its detached descendants and references.
 *
 * @param record the record to withdraw and release.
 * @param diagnostics where a failing callback is reported, or `null` for none.
 */
internal fun NodeRecords.detachAndRemove(
    record: NodeRecord<*, *>,
    diagnostics: SwingCompositionDiagnostics?,
) {
    withdraw(record)
    val node = record.node
    try {
        if (node.isAttached) record.detach(diagnostics)
    } finally {
        clear(ComponentNodeType, node)
        clear(ParentLayoutNodeType, node)
        remove(record)
        record.clear()
    }
}
