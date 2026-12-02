// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFilter
import org.jetbrains.compose.swing.util.fastForEach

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
    val standing = records?.fastFilter { it.isStanding && !it.isAttached }.orEmpty()
    if (standing.isEmpty()) return
    standing.fastForEach { record ->
        if (record is ComponentNodeRecord<*, *>) checkedTarget(record.element, holder.component)
    }
    val batch = holder.owner?.updateBatch
    val outerState = batch?.diffingState
    batch?.diffingState = this
    val previous = beginWrite()
    var failure =
        collectFailure(null) {
            holder.declaration.duringLayoutPass {
                val attachFailure =
                    collectFailure(null) reattach@{
                        val replay = WriterReplay()
                        standing.fastForEach { it.markAttachment(holder) }
                        standing.fastForEach { record ->
                            record.runAttachLifecycle(this, diagnostics, replay)
                            if (record.node.delegatingNode
                                    ?.declarations
                                    ?.hasPending == true
                            ) {
                                return@reattach
                            }
                        }
                    }
                if (attachFailure != null) {
                    collectFailure(attachFailure) { MarkedChain.detachOrphaned(standing, records) }
                    throw attachFailure
                }
            }
        }
    batch?.diffingState = outerState
    if (failure == null) {
        endWrite(previous, null)
        if (standing.fastAny { it.node.delegatingNode != null }) {
            failure =
                collectFailure(null) {
                    holder.applyModifierDiff(declared, declarationOnly = true, notifyNodes = false)
                }
        }
    } else {
        failure = collectFailure(failure) { MarkedChain.detachOrphaned(standing, records) }
    }
    failure =
        collectFailure(failure) {
            holder.notifyDeclaredNodes(chainChanged = true, handedNodes = false, initialAttachment = true)
        }
    failure?.let { throw it }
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
    if (record.pendingAttach) {
        removeOrphan(record)
        return
    }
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

internal fun NodeRecords.removeOrphan(record: NodeRecord<*, *>) {
    if (!record.isAttached || !record.pendingAttach) return
    val node = record.node
    withdraw(record)
    remove(record)
    record.declaringNode
        ?.delegatingNode
        ?.declarations
        ?.removeFailedRecord(record)
    runEveryStep(
        { node.detach() },
        { clear(ComponentNodeType, node) },
        { clear(ParentLayoutNodeType, node) },
        record::clear,
    )
}
