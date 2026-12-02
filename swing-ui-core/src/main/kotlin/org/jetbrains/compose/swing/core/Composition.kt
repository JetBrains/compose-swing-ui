// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.core

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.ControlledComposition
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.tooling.CompositionData
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.cancel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.AfterValidationActions
import org.jetbrains.compose.swing.node.ComponentUpdateBatch
import org.jetbrains.compose.swing.node.ComponentUpdateRequests
import org.jetbrains.compose.swing.node.NodeHolder
import org.jetbrains.compose.swing.node.OwnerSnapshotObserver
import org.jetbrains.compose.swing.node.PendingUpdates
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingCompositionOwner
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.attachedTo
import org.jetbrains.compose.swing.node.pendingUpdatesFor
import org.jetbrains.compose.swing.node.sharedAfterValidationCoordinator
import org.jetbrains.compose.swing.tooling.InspectedContent
import org.jetbrains.compose.swing.tooling.InspectionGate
import org.jetbrains.compose.swing.tooling.publishCompositionData
import org.jetbrains.compose.swing.util.Key
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.get
import org.jetbrains.compose.swing.util.set
import java.awt.Component
import javax.swing.JComponent
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Client property key under which a component's [CompositionContext] is stored, so nested
 * compositions can find their parent and share its recomposition scope.
 */
internal val COMPOSITION_KEY: Key<CompositionContext> = Key("org.jetbrains.compose.swing.composition")

/**
 * Finds the parent [CompositionContext] by walking the Swing component tree, reading two things off each
 * component on the way up: the [COMPOSITION_KEY] client property a host publishes on a [JComponent], and the
 * context a live `setContent` composition rooted on that component composes its content under. The nearest
 * ancestor that answers wins, so the innermost composition around this component is the one it joins.
 *
 * The client-property walk is self-first: it checks the receiver before its ancestors, so a component
 * published with a context (an interop host, or a window root pane) is found by a `setContent` call on that
 * component itself, not only by its descendants. A content composition's context answers for what hangs
 * **inside** its container, so the receiver's own content compositions are passed over: a container asks
 * where it hangs, not what it already carries.
 */
internal fun Component.findParentCompositionContext(): CompositionContext? {
    var current: Component? = this
    while (current != null) {
        current.compositionContextHere(walkStartedAt = this)?.let { return it }
        current = current.parent
    }
    return null
}

/**
 * What this component alone answers the walk with: the [COMPOSITION_KEY] context a host published on it,
 * or the context of a live content composition composing into it. A content composition answers only for
 * what hangs inside its container, so the component the walk started at contributes its published context alone.
 */
internal fun Component.compositionContextHere(walkStartedAt: Component): CompositionContext? =
    (this as? JComponent)?.get(COMPOSITION_KEY)
        ?: takeIf { it !== walkStartedAt }?.contentCompositionOrNull()?.publishedContext

/**
 * Sets [context] as this component's [COMPOSITION_KEY] client property, so descendant `setContent` calls
 * - and a self-first [findParentCompositionContext] on this component itself - find it as their parent,
 * and clears it again when passed `null`.
 *
 * The published context is the caller's: clear it from the same teardown that ends the composition behind it. A
 * container that is no [JComponent] carries no client-property bag, so a caller holding one of those
 * publishes nothing.
 */
internal fun JComponent.setCompositionContext(context: CompositionContext?) {
    this[COMPOSITION_KEY] = context
}

/**
 * Asserts the caller is on the Swing Event Dispatch Thread, failing loudly otherwise.
 *
 * Composition entry points and applier mutations must run on the EDT. Off-EDT, they corrupt state in
 * ways that are hard to diagnose, so this fails fast instead.
 */
internal fun checkEventDispatchThread() {
    check(SwingUtilities.isEventDispatchThread()) {
        "Compose-Swing must be used on the Event Dispatch Thread, but was called on " +
            "'${Thread.currentThread().name}'. Wrap the call in SwingUtilities.invokeLater { }."
    }
}

/**
 * Runs [block] in a mutable snapshot that reports its reads to [readObserver] and its writes to
 * [writeObserver], then applies what it wrote.
 *
 * A [block] that throws publishes nothing: the snapshot is dropped, so the state the failed pass wrote
 * is not what anything reads next.
 *
 * This is [Snapshot.withMutableSnapshot] with observers, which that helper does not take, and with the
 * snapshot disposed even where applying it conflicts.
 */
private inline fun <R> withMutableSnapshot(
    noinline readObserver: (Any) -> Unit,
    noinline writeObserver: (Any) -> Unit,
    block: () -> R,
): R {
    val snapshot = Snapshot.takeMutableSnapshot(readObserver, writeObserver)
    return try {
        val result = snapshot.enter(block)
        snapshot.apply().check()
        result
    } finally {
        snapshot.dispose()
    }
}

/**
 * A single content composition - a [Composition] rooted on a Swing container, mounted as a child of a
 * [CompositionContext].
 *
 * The parent context owns the recomposer, clock and scope this composition runs on. The content
 * composition owns only its own [Composition] and what that composition's nodes share; disposing it
 * disposes only this composition, never the parent.
 *
 * It is that shared thing: it is the content composition's [SwingCompositionOwner], holding the observer
 * every snapshot-observing component in it registers with, the batch its updates are held in, and the
 * call that settles a reported change. Nodes see it through that interface alone, so a node reaches what
 * its composition owns without reaching the composition's lifecycle. It attaches its applier's root, and
 * every node below takes it from its parent as it is inserted. It detaches the root as it is disposed, and when
 * its construction fails.
 */
internal class SwingContentComposition private constructor(
    private val parent: CompositionContext,
    private val root: SwingNodeHolder<*>,
    private val compositionDataHost: JComponent?,
    effectContext: CoroutineContext,
    applierFactory: () -> AbstractApplier<out NodeHolder>,
    private val pendingUpdates: PendingUpdates,
) : SwingCompositionOwner,
    ComponentUpdateRequests by pendingUpdates,
    RootForTest {
    internal constructor(
        parent: CompositionContext,
        root: SwingNodeHolder<*>,
        compositionDataHost: JComponent?,
        effectContext: CoroutineContext = EmptyCoroutineContext,
        applierFactory: () -> AbstractApplier<out NodeHolder>,
    ) : this(
        parent,
        root,
        compositionDataHost,
        effectContext,
        applierFactory,
        pendingUpdatesFor(ComponentUpdateBatch()) { deliver, onChanged ->
            if (SwingUtilities.isEventDispatchThread()) {
                deliver(onChanged)
            } else {
                SwingUtilities.invokeLater { deliver(onChanged) }
            }
        },
    )

    init {
        GlobalSnapshotManager.ensureStarted()
    }

    override val component: Component get() = root.component

    /** The diagnostics told this composition exists, until they have been told it is gone. */
    private var announcedTo: SwingCompositionDiagnostics? = null

    override var isReleased: Boolean = false
        private set

    /**
     * The observer's callbacks run on the event dispatch thread: inline when the change is published
     * there, which is where [GlobalSnapshotManager] publishes an ordinary write, and posted with
     * `invokeLater` when a snapshot is applied on another thread.
     */
    override val snapshotObserver: OwnerSnapshotObserver get() = pendingUpdates.snapshotObserver

    private val afterValidationActions = AfterValidationActions(this, sharedAfterValidationCoordinator)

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

    override fun settleNow() {
        val clock = parent.swingFrameClock() ?: return
        pendingUpdates.settleNow(clock)
    }

    override val updateBatch: ComponentUpdateBatch get() = pendingUpdates.updateBatch

    override val diagnostics: SwingCompositionDiagnostics? = parent.effectCoroutineContext[SwingCompositionDiagnostics]

    override val coroutineContext: CoroutineContext = parent.effectCoroutineContext + effectContext

    // Built after everything a node reads through this owner, because the root attaches to this owner here and
    // the composition inserts nodes against it from its first pass. A construction that throws hands its caller
    // nothing to dispose, so the root is detached and the owner released before the failure gets out.
    private val applier =
        disposingOnFailure(::release) {
            root.attachedTo(this)
            applierFactory()
        }

    private val composition = Composition(applier, parent)

    /** Whether this composition records where it declared each component. */
    private val inspection = InspectionGate()

    /**
     * Composes [content] as this composition's content, on the call.
     *
     * A first pass that throws leaves nothing standing: this composition is disposed - its observer
     * withdrawn from the global apply observers with it - before the failure reaches the caller. Compose may
     * throw while disposing the half-built composition; that is added to the failure as suppressed, and the
     * failure that stopped the first pass is the one the caller gets.
     *
     * The recomposer this composition runs under is shut down as well: the runtime keeps the failure on it
     * and recomposes nothing under it again.
     */
    fun setContent(content: @Composable () -> Unit) {
        val publishInspection: ((CompositionData) -> DisposableHandle)? =
            compositionDataHost?.let { host -> { data -> host.publishCompositionData(data) } }
        disposingOnFailure(
            dispose = {
                // Cancels the recomposer's effect job, which every context under it shares. Only the shutdown
                // happens here; the recomposer disposes its content on a later turn, after a pass still open
                // around this call has unwound. Completion handlers on jobs under it run here, as they do
                // for Recomposer.cancel(), and one that throws does not keep this composition from disposing.
                runEveryStep({ coroutineContext.cancel() }, ::dispose)
            },
        ) {
            composition.setContent { InspectedContent(publishInspection, inspection.isRecording, content) }
        }
    }

    /**
     * Applies [writeState] to this composition's driving state, then recomposes it synchronously: both
     * passes run and complete on the caller's thread before this returns. This bypasses the parent
     * recomposer's asynchronous, frame-clock-gated loop, using this composition's own
     * [ControlledComposition.recompose] and [ControlledComposition.applyChanges] directly.
     *
     * Intended for a host that must have its Swing subtree fully materialized the instant it returns - a
     * `ListCellRenderer` rendering the same reused composition for each row Swing asks it to paint.
     *
     * [writeState] runs inside a mutable snapshot whose read/write observers feed this composition
     * directly, so its writes invalidate the composition now instead of waiting for the parent
     * recomposer's own schedule.
     *
     * Once this composition is [dispose]d, a render is a no-op instead of an error: a Swing widget keeps
     * invoking a renderer it captured even while its window is torn down (during focus and layout
     * passes), so this call must stay safe to make on a disposed composition. [writeState] is skipped
     * too, since recording reads and writes against a disposed composition is dead work.
     *
     * A pass that throws publishes none of its writes. Composing leaves the composition invalidated - the
     * runtime restores the invalidations a failed pass was going to answer - so the parent recomposer
     * recomposes it on a frame of its own, reading whatever the pass published. Published, that is the
     * state the throw came out of, so the throw happens again inside the recomposer and ends it. Dropped,
     * the failure reaches the caller that provoked it and nothing else composes the state it failed on.
     *
     * Must be called on the Event Dispatch Thread.
     */
    fun recomposeSynchronously(writeState: () -> Unit) {
        if (composition.isDisposed) return
        val controlled = composition as? ControlledComposition
        if (controlled == null) {
            writeState()
            return
        }
        // The observers are what make this composition re-record the state it reads, the way a recomposer
        // wraps a composition it drives: without them a second render would find nothing observing the row
        // inputs and skip recomposing, freezing the cell on the first row's value.
        withMutableSnapshot(
            readObserver = { controlled.recordReadOf(it) },
            writeObserver = { controlled.recordWriteOf(it) },
        ) {
            writeState()
            if (controlled.recompose()) {
                controlled.applyChanges()
            }
        }
    }

    /**
     * Disposes this content composition's [Composition] and the [SwingCompositionOwner] it owns, and detaches the
     * applier's root.
     *
     * Must be called on the Event Dispatch Thread. A handle a caller holds can be disposed from
     * anywhere - a coroutine's completion, most of all - and this writes the Swing tree and the
     * library's record of what is mounted, so it fails loudly rather than corrupting either.
     * A failure escaping composition disposal reaches the caller. The owner is released even when disposal throws,
     * and a failure from that release is suppressed onto the original failure.
     */
    fun dispose() {
        checkEventDispatchThread()
        runEveryStep({ composition.dispose() }, ::release)
    }

    /**
     * Tells [listener] this composition exists. From here on [release] tells it the composition is gone, also
     * when [listener] itself throws, so the diagnostics never hold a root they were not told ended.
     */
    private fun announceTo(listener: SwingCompositionDiagnostics) {
        announcedTo = listener
        listener.onRootForTestCreated(this)
    }

    /**
     * Detaches the root, ends what this owner holds for its nodes and withdraws this composition from the
     * diagnostics it was announced to, each even when an earlier one throws; the first failure stands. Runs its
     * steps once: a later call does nothing.
     */
    private fun release() {
        if (isReleased) return
        isReleased = true
        runEveryStep(
            { root.attachedTo(null) },
            { afterValidationActions.dispose() },
            { snapshotObserver.dispose() },
            { announcedTo?.onRootForTestDisposed(this) },
        )
        announcedTo = null
    }

    companion object {
        /**
         * Mounts a child composition of [parent] rooted at [root], which [applierFactory] builds the applier over
         * once [root] is attached.
         *
         * @param parent the composition context the new composition joins.
         * @param root the node the composition is rooted at.
         * @param compositionDataHost the component this composition publishes its `CompositionData` on, which
         *   `findCompositionData` reads; `null` publishes none.
         * @param applierFactory builds the applier over [root].
         */
        fun <T : Component> nested(
            parent: CompositionContext,
            root: SwingNodeHolder<T>,
            compositionDataHost: JComponent?,
            applierFactory: (root: SwingNodeHolder<T>) -> AbstractApplier<out NodeHolder>,
        ): SwingContentComposition {
            val composition = SwingContentComposition(parent, root, compositionDataHost) { applierFactory(root) }
            composition.diagnostics?.let { disposingOnFailure(composition::dispose) { composition.announceTo(it) } }
            return composition
        }
    }
}

/**
 * Runs [dispose] if [block] throws, then rethrows the original failure with any cleanup failure suppressed.
 */
internal inline fun <R> disposingOnFailure(
    dispose: () -> Unit,
    block: () -> R,
): R =
    try {
        block()
    } catch (
        @Suppress("TooGenericExceptionCaught") failure: Throwable,
    ) {
        runCatching(dispose).onFailure { cleanupFailure ->
            // The failure keeps its identity even when the cleanup also fails.
            if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }

/**
 * Runs every one of [steps] in order, even when one throws, then throws the first failure with the later
 * ones added to it as suppressed.
 */
internal fun runEveryStep(vararg steps: () -> Unit) = runEveryStep(steps.asList())

/** [runEveryStep] for two steps without allocating an action list. */
internal inline fun runEveryStep(
    crossinline firstStep: () -> Unit,
    crossinline secondStep: () -> Unit,
) {
    var first = collectFailure(null, firstStep)
    first = collectFailure(first, secondStep)
    first?.let { throw it }
}

/** [runEveryStep] for three steps without allocating an action list. */
internal inline fun runEveryStep(
    crossinline firstStep: () -> Unit,
    crossinline secondStep: () -> Unit,
    crossinline thirdStep: () -> Unit,
) {
    var first = collectFailure(null, firstStep)
    first = collectFailure(first, secondStep)
    first = collectFailure(first, thirdStep)
    first?.let { throw it }
}

/** [runEveryStep] over a list of steps. */
internal fun runEveryStep(steps: List<() -> Unit>) {
    var first: Throwable? = null
    steps.fastForEach { first = collectFailure(first, it) }
    first?.let { throw it }
}

/** Keeps [first] as the primary failure and adds any failure of [step] after it. */
internal inline fun collectFailure(
    first: Throwable?,
    crossinline step: () -> Unit,
): Throwable? =
    try {
        step()
        first
    } catch (
        // A step can throw any type while the steps after it still own resources.
        @Suppress("TooGenericExceptionCaught") failure: Throwable,
    ) {
        if (first == null) {
            failure
        } else {
            if (first !== failure) first.addSuppressed(failure)
            first
        }
    }
