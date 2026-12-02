// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.StyleCollector
import kotlin.coroutines.CoroutineContext

/**
 * The [SwingCompositionOwner] a test attaches an applier's root to, standing in for the content
 * composition that owns one in production. Its observer is created on first access, as a composition's is.
 */
internal class TestCompositionOwner private constructor(
    coordinator: AfterValidationCoordinator,
    override val diagnostics: SwingCompositionDiagnostics?,
    private val pendingUpdates: PendingUpdates,
) : SwingCompositionOwner,
    ComponentUpdateRequests by pendingUpdates {
    internal constructor(
        coordinator: AfterValidationCoordinator,
        diagnostics: SwingCompositionDiagnostics? = null,
    ) : this(
        coordinator,
        diagnostics,
        pendingUpdatesFor(ComponentUpdateBatch()) { deliver, onChanged -> deliver(onChanged) },
    )

    constructor(diagnostics: SwingCompositionDiagnostics? = null) : this(sharedAfterValidationCoordinator, diagnostics)

    override val snapshotObserver: OwnerSnapshotObserver get() = pendingUpdates.snapshotObserver

    override val styleCollector: StyleCollector by lazy(LazyThreadSafetyMode.NONE) { StyleCollector() }

    override var isReleased: Boolean = false
        private set

    private val afterValidationActions = AfterValidationActions(this, coordinator)

    override fun <N : SwingModifier.Node> requestAfterValidation(
        node: N,
        action: (N) -> Unit,
    ): Unit = afterValidationActions.requestAfterValidation(node, action)

    override fun cancelAfterValidation(node: SwingModifier.Node): Unit =
        afterValidationActions.cancelAfterValidation(node)

    override fun <N : SwingComponentNode<*>> requestAfterValidation(
        node: N,
        action: (N) -> Unit,
    ): Unit = afterValidationActions.requestAfterValidation(node, action)

    override fun invalidateLayout(node: SwingComponentNode<*>): Unit = afterValidationActions.invalidateLayout(node)

    override fun cancelAfterValidation(node: SwingComponentNode<*>): Unit =
        afterValidationActions.cancelAfterValidation(node)

    /** A case that drives an applier without a composition around it has no pass to settle. */
    override fun settleNow(): Unit = Unit

    override val updateBatch: ComponentUpdateBatch get() = pendingUpdates.updateBatch

    /**
     * A job of its own, so a node's `coroutineScope` cancels independently of this owner's lifetime.
     * [Dispatchers.Unconfined] is this fixture's own fixed choice, not something a test injects - it is
     * what lets a case with no frame clock or event-loop pump of its own observe a launched coroutine run
     * its first suspension point synchronously.
     */
    @Suppress("InjectDispatcher")
    override val coroutineContext: CoroutineContext = Job() + Dispatchers.Unconfined

    /** Stops the observer this owner started, if it started one, and cancels what its effect context ran. */
    fun dispose() {
        isReleased = true
        afterValidationActions.dispose()
        snapshotObserver.dispose()
        coroutineContext[Job]?.cancel()
    }
}
