// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.finishStyleReconciliation
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn

/**
 * Detaches every node of the modifier from its composition, in [SwingModifierState.standingInUnwindOrder]:
 * the nodes run [SwingModifier.Node.onDetach] as [detachAll] does, and only then is any node marked detached. Every
 * record stays standing, for [attachNodes] to attach the same nodes again.
 *
 * @param holder the component whose property slots are restored.
 * @param diagnostics where a failing callback is reported, or `null` for none.
 */
internal fun SwingModifierState.detachNodes(
    holder: SwingNodeHolder<*>,
    diagnostics: SwingCompositionDiagnostics?,
) {
    updateProperties(holder) { standingInUnwindOrder().detachAll(diagnostics) }
}

/** Marks the retained nodes attached, then runs their attachment callbacks in declaration order. */
internal fun SwingModifierState.attachNodes(
    holder: SwingNodeHolder<*>,
    diagnostics: SwingCompositionDiagnostics?,
) {
    updateProperties(holder) {
        val held = startWrite()
        val records = records
        records?.positions?.discardBeforeReattachment(holder, records)
        val retained = records?.standingOuter().orEmpty()
        val batch = holder.owner?.updateBatch
        val previousState = batch?.diffingState
        batch?.diffingState = this
        var started = 0
        val failure =
            try {
                val attachFailure =
                    collectFailure(null) {
                        retained.fastForEach {
                            it.node.attach(holder)
                            it.withdraw()
                        }
                        retained.fastForEach {
                            started++
                            it.runAttachLifecycle(this, diagnostics)
                        }
                        adopt(held)
                    }
                val cleanupFailure = detachOrphaned(retained, started, attachFailure)
                collectFailure(cleanupFailure) { finishStyleReconciliation() }
            } finally {
                batch?.diffingState = previousState
            }
        failure?.let { throw it }
    }
}

/** Releases nodes whose attachment callback never ran, keeping the first failure. */
internal fun SwingModifierState.detachOrphaned(
    nodes: List<NodeRecord<*, *>>,
    started: Int,
    failure: Throwable?,
): Throwable? {
    var first = failure
    nodes.fastForEachIn(started until nodes.size) { record ->
        first =
            collectFailure(first) {
                records?.withdraw(record)
                try {
                    if (record.isAttached) record.node.detach()
                } finally {
                    record.clear()
                }
            }
    }
    return first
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
    fastForEach { record ->
        first = collectFailure(first) { record.runDetachLifecycleReportingCallbackFailure(diagnostics) }
    }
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
        if (node.isAttached) record.detachReportingCallbackFailure(diagnostics)
    } finally {
        clear(ComponentNodeType, node)
        clear(ParentLayoutNodeType, node)
        record.clear()
    }
}

/** Runs this node's detach callback; a throw from it propagates. */
internal fun SwingModifier.Node.runDetachLifecycle() {
    check(isAttached) { "The modifier node is detached multiple times" }
    onDetach()
}

/** As [runDetachLifecycle], but a throw from the detach callback is reported to the uncaught-exception handler. */
internal fun SwingModifier.Node.runDetachLifecycleReportingCallbackFailure() {
    check(isAttached) { "The modifier node is detached multiple times" }
    runReportingUncaught { onDetach() }
}

/** Runs the detach callback of this record's node; a throw from it propagates. */
internal fun NodeRecord<*, *>.runDetachLifecycle(diagnostics: SwingCompositionDiagnostics?) =
    runDetachLifecycleWith(diagnostics, SwingModifier.Node::runDetachLifecycle)

/** As [runDetachLifecycle], but a throw from the detach callback is reported instead of propagating. */
internal fun NodeRecord<*, *>.runDetachLifecycleReportingCallbackFailure(diagnostics: SwingCompositionDiagnostics?) =
    runDetachLifecycleWith(diagnostics, SwingModifier.Node::runDetachLifecycleReportingCallbackFailure)

/** Detaches this record's node, even when its detach callback fails; a throw from the callback propagates. */
internal fun NodeRecord<*, *>.detach(diagnostics: SwingCompositionDiagnostics?) =
    detachWith(diagnostics, SwingModifier.Node::runDetachLifecycle)

/** As [detach], but a throw from the detach callback is reported instead of propagating. */
internal fun NodeRecord<*, *>.detachReportingCallbackFailure(diagnostics: SwingCompositionDiagnostics?) =
    detachWith(diagnostics, SwingModifier.Node::runDetachLifecycleReportingCallbackFailure)
