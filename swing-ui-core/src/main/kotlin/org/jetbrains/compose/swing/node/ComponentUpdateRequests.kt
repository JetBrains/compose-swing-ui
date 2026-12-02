// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.modifier.NodeInfo
import org.jetbrains.compose.swing.modifier.PropertyInfo
import org.jetbrains.compose.swing.modifier.Slot
import org.jetbrains.compose.swing.modifier.SwingModifier

/**
 * What a composition's nodes ask of the owner that resolves their updates, and the points the owner's applier and
 * observer tell it to flush at. Nothing is resolved at a request: the owner resolves at the end of the apply batch,
 * snapshot delivery or property update in flight, or at once when nothing is in flight.
 */
internal interface ComponentUpdateRequests {
    /** The declaration each property slot's last write is attributed to; only read where diagnostics are installed. */
    val propertyInfos: MutableMap<Slot<*>, PropertyInfo>

    /** The identity each attached component node is diagnosed under; only read where diagnostics are installed. */
    val nodeInfos: MutableMap<SwingModifier.Node, NodeInfo>

    /** Records that [holder]'s properties are out of date. */
    fun onRequestPropertyUpdate(holder: SwingNodeHolder<*>)

    /** As [onRequestPropertyUpdate], for [holder]'s demand for nodes, which is asked again when it resolves. */
    fun onRequestDemandUpdate(holder: SwingNodeHolder<*>)

    /** Called from an applier's `onEndChanges`, once its batch has ended: flushes what the batch requested. */
    fun onEndApplyChanges()

    /** Delivers callbacks before resolving the outputs they invalidated. */
    fun deliverSnapshotChanges(onChanged: () -> Unit)

    /**
     * Drops the property request queued for [holder], as the property update running resolves its slots. A demand
     * request stays queued.
     */
    fun answerPropertyRequest(holder: SwingNodeHolder<*>)
}
