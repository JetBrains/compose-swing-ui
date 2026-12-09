// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

/**
 * What a composition's nodes ask of the owner that resolves their updates, and the points the owner's applier and
 * observer tell it to flush at. Nothing is resolved at a request: the owner resolves at the end of the apply batch,
 * snapshot delivery or property update in flight, or at once when nothing is in flight.
 */
internal interface ComponentUpdateRequests {
    /** Records that [holder]'s properties are out of date. */
    fun onRequestPropertyUpdate(holder: SwingNodeHolder<*>)

    /** As [onRequestPropertyUpdate], for [holder]'s demand for nodes, which is asked again when it resolves. */
    fun onRequestDemandUpdate(holder: SwingNodeHolder<*>)

    /** Records that a style provider of this composition published a different value since the last flush. */
    fun onStylePublicationChanged()

    /** Called from an applier's `onEndChanges`, once its batch has ended: flushes what the batch requested. */
    fun onEndApplyChanges()

    /** Delivers callbacks before resolving the outputs they invalidated. */
    fun deliverSnapshotChanges(onChanged: () -> Unit)
}
