// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.beginSection
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.modifier.SwingModifierState
import org.jetbrains.compose.swing.util.fastForEach
import java.awt.Container
import java.awt.Rectangle
import java.util.Collections
import java.util.IdentityHashMap

/**
 * The bookkeeping an applier keeps for one batch of component updates: the section naming the batch, the
 * containers the batch changed, the nodes whose settle has to wait until their children are in place, and the
 * modifier a node is diffing.
 *
 * An applier holds one of these for its whole life and drives it from `onBeginChanges`/`onEndChanges`.
 * The section opens before the runtime drives the first change and closes once the widgets are up to date,
 * so the node update blocks the runtime runs in between - where a widget is written and read back - are
 * reported inside the batch they belong to rather than beside it.
 *
 * A node whose own update reads its children settles at the end of the batch instead of inside that
 * update - see [SwingNodeUpdater.reconcileWithChildren]. Those settles run once the last child of the
 * batch is attached, so each reads the children the composition declares now.
 */
internal class ComponentUpdateBatch {
    /** The section covering the batch in flight. `null` while no batch is running. */
    private var section: AutoCloseable? = null

    /**
     * The containers this batch changed, each against the union of the areas [markChanged] named for it.
     * Revalidated and repainted once when the batch ends; a container no area was named for holds an empty
     * union and repaints nothing.
     */
    private val changedContainers: MutableMap<Container, Rectangle> = IdentityHashMap()

    /** The nodes whose composition-local map replacement requires a fallback refresh. */
    private val heldForLocalsRefresh: MutableList<SwingNodeHolder<*>> = ArrayList()

    val observedChanges = ObservedChanges()

    private var publishingGroups = false
    private var deferredObservedFailure: Throwable? = null

    val holdsObservedChanges: Boolean
        get() = isRunning || diffingState != null || changedGroups.isPending || publishingGroups

    /** The nodes still to be settled against their children, in the order the batch held them. */
    private val heldForChildSettle: MutableList<SwingNodeHolder<*>> = ArrayList()

    /** The nodes whose child settlement has been declared in this batch. */
    private val declaredForChildSettle: MutableSet<SwingNodeHolder<*>> =
        Collections.newSetFromMap(IdentityHashMap())

    /**
     * The placed groups whose update stored a different declaration in this pass. Their components take it only in
     * [GroupDeclarationEffect], which empties this.
     */
    internal val changedGroups = ChangedGroups()

    /** The modifier state whose chain is being applied, or `null` outside a modifier pass. */
    var diffingState: SwingModifierState? = null

    /**
     * Opens the section, first discarding what an earlier batch left behind. Called from the applier's
     * `onBeginChanges`.
     *
     * A change pass that fails partway through never reaches [end], because the runtime tells the applier
     * changes ended only where the pass ran to completion. Discarding unfinished work keeps it from
     * reaching the widgets in the next pass.
     */
    fun begin() {
        abort()
        section = beginSection("apply")
    }

    /** Discards unfinished apply work and releases observed changes for the next delivery. */
    fun abort() {
        changedGroups.clear()
        deferredObservedFailure = null
        close()
    }

    /**
     * Records that this batch changed [container], so it is revalidated when the batch ends.
     *
     * [area] names the region of [container] the change repaints, in [container]'s own coordinates, and a
     * container named more than once repaints the union of every area named for it. Pass a child's bounds
     * read just before it leaves, and just after it arrives with bounds it already had: `Container.remove`
     * and `Container.add` only invalidate, and the relayout that follows repaints only the children whose
     * bounds change. An absent or empty area repaints nothing.
     */
    fun markChanged(
        container: Container,
        area: Rectangle? = null,
    ) {
        // A negative size makes the union empty until the first area is added, which it then becomes.
        val union = changedContainers.getOrPut(container) { Rectangle(0, 0, -1, -1) }
        if (area != null && !area.isEmpty) union.add(area)
    }

    /**
     * Holds [node] for the fallback local-map refresh after the batch's update blocks and modifier diffs.
     */
    fun holdForLocalsRefresh(node: SwingNodeHolder<*>) {
        heldForLocalsRefresh += node
    }

    /** Whether a batch is running, from [begin] until [end] or [abort] closes it. */
    val isRunning: Boolean get() = section != null

    /**
     * Drains observations before publishing the groups so waiting children join with their current declarations.
     */
    fun publishChangedGroups(publish: (TakenGroups, () -> Unit) -> Unit) {
        if (!changedGroups.isPending) return
        val observedFailure = deferredObservedFailure
        deferredObservedFailure = null
        var publicationFailure: Throwable? = null
        runEveryStep(
            {
                publishingGroups = true
                try {
                    observedChanges
                        .drain(observedFailure) { refreshBeforeSettle ->
                            changedGroups.publish { changed ->
                                publicationFailure = collectFailure(null) { publish(changed, refreshBeforeSettle) }
                            }
                        }?.let(::reportUncaught)
                } finally {
                    publishingGroups = false
                }
            },
            { deliverReleasedChanges() },
            { publicationFailure?.let { throw it } },
        )
    }

    /**
     * Holds [node] to be settled against its children once this batch has brought them into place.
     * Holding a node twice settles it once, and a node that declares no such settle is not held at all.
     *
     * The applier calls this for every host whose children the batch changed, and the node's own update
     * calls it for the batch that hands the settle over.
     */
    fun holdForChildSettle(node: SwingNodeHolder<*>) {
        if (node.childSettle == null || node in heldForChildSettle) return
        heldForChildSettle += node
    }

    /**
     * Declares [block] as a child settlement for [node] in this batch.
     *
     * The first declaration for [node] in a batch replaces any settlement left from prior passes;
     * subsequent declarations in the same batch compose with earlier ones in declaration order.
     */
    fun declareChildSettle(
        node: SwingNodeHolder<*>,
        block: () -> Unit,
    ) {
        val previous = node.childSettle
        node.childSettle =
            if (declaredForChildSettle.add(node) || previous == null) {
                block
            } else {
                {
                    previous()
                    block()
                }
            }
        holdForChildSettle(node)
    }

    /**
     * Runs [bringWidgetsUpToDate], brings up to date the modifier
     * nodes that read a composition locals map this batch replaced, brings the changed containers up to date,
     * runs every settle this batch held, and delivers observed changes. A batch that ends by throwing leaves
     * no section open.
     *
     * The hosts of changed groups settle in [GroupDeclarationEffect] after their group declarations are published.
     *
     * Called from the applier's `onEndChanges`.
     */
    fun end(bringWidgetsUpToDate: () -> Unit) {
        fun settleChildren() {
            refreshChangedContainers()
            // A settle writes a widget property and cannot re-enter the applier, so nothing it runs adds to the list.
            heldForChildSettle.fastForEach { it.childSettle?.invoke() }
        }

        var failure: Throwable? = null
        try {
            bringWidgetsUpToDate()
            heldForLocalsRefresh.fastForEach { observedChanges.refreshComponent(it, refreshLocalMap = true) }
            changedGroups.includeCurrentHosts()
            changedGroups.hosts.fastForEach { heldForChildSettle.remove(it) }
            val observedFailure = observedChanges.drain { failure = collectFailure(null) { settleChildren() } }
            if (observedFailure != null) {
                if (changedGroups.isPending && failure == null) {
                    // A failure handler can invalidate callbacks that need the published group declarations.
                    deferredObservedFailure = observedFailure
                } else {
                    failure = collectFailure(failure) { reportUncaught(observedFailure) }
                }
            }
        } finally {
            close()
        }
        runEveryStep({ failure?.let { throw it } }, { deliverReleasedChanges() })
    }

    private fun close() {
        heldForLocalsRefresh.clear()
        heldForChildSettle.clear()
        declaredForChildSettle.clear()
        changedContainers.clear()
        try {
            section?.close()
        } finally {
            section = null
        }
    }

    /** Resumes delivery for invalidations queued while reporting a failure or running deferred settles. */
    private fun deliverReleasedChanges() {
        if (!holdsObservedChanges && observedChanges.hasPending) observedChanges.drain()?.let(::reportUncaught)
    }

    /**
     * Revalidates every container this batch changed, since `Container.add` and `Container.remove` only
     * invalidate, then repaints the union of the areas [markChanged] named for it, and forgets them, whichever way
     * this goes. [end] calls it, and so does [GroupDeclarationEffect] for what it changed after the batch ended. The
     * walk is entered only where a container changed: a batch that just wrote widget properties takes no iterator
     * over an empty map.
     */
    fun refreshChangedContainers() {
        if (changedContainers.isEmpty()) return
        try {
            for ((container, area) in changedContainers) {
                container.revalidate()
                if (!area.isEmpty) container.repaint(area.x, area.y, area.width, area.height)
            }
        } finally {
            changedContainers.clear()
        }
    }
}

/** The placed groups whose update stored a different declaration in the pass in flight, in update order. */
internal class ChangedGroups {
    /** The groups recorded, without those [take] handed over. */
    private val pending: MutableList<VirtualNodeHolder> = ArrayList()

    /** The hosts of [pending], including both ends of a move. */
    val hosts: List<SwingNodeHolder<*>> get() = hostList

    private val hostList = ArrayList<SwingNodeHolder<*>>()
    private var completions: GroupDeclarationCompletions? = null
    private var publishing: TakenGroups? = null

    val completing: DelegatingNode<*>? get() = publishing?.completions?.completing

    val isPending: Boolean get() = pending.isNotEmpty()

    /** The members of [pending], allocated when the first group is recorded. Empty whenever [pending] is. */
    private val recordedGroups: MutableSet<VirtualNodeHolder> by lazy(LazyThreadSafetyMode.NONE) {
        Collections.newSetFromMap(IdentityHashMap())
    }

    /** The members of [hostList], allocated when the first group is recorded. Empty whenever [hostList] is. */
    private val recordedHosts: MutableSet<SwingNodeHolder<*>> by lazy(LazyThreadSafetyMode.NONE) {
        Collections.newSetFromMap(IdentityHashMap())
    }

    /** Records that [group] stored a different declaration in this pass. */
    fun record(group: VirtualNodeHolder) {
        if (!recordedGroups.add(group)) return
        pending += group
        includeHost(group.componentHost)
    }

    /**
     * Whether a group [node] is composed in changed its declaration in this pass: until [GroupDeclarationEffect],
     * the node joins no host and publishes nothing, and only a withdrawal of its detached layout nodes reaches its
     * host.
     */
    fun await(node: NodeHolder): Boolean = pending.isNotEmpty() && node.parent?.composedInAnyOf(pending) == true

    fun completionQueue(
        child: SwingNodeHolder<*>,
        dependsOnPlacement: Boolean,
    ): GroupDeclarationCompletions? =
        if (await(child)) {
            if (dependsOnPlacement) {
                completions ?: GroupDeclarationCompletions().also { completions = it }
            } else {
                completions?.takeIf { it.hasCallbacksFor(child) }
            }
        } else {
            publishing?.completions?.takeIf {
                it.hasCallbacksFor(child) || (dependsOnPlacement && waitsToPublishLayout(child))
            }
        }

    fun isPublishingFor(child: SwingNodeHolder<*>): Boolean {
        val groups = publishing?.groups ?: return false
        return child.parent?.composedInAnyOf(groups) == true
    }

    fun waitsToPublishLayout(child: SwingNodeHolder<*>): Boolean =
        await(child) || (child.awaitingAttachment && isPublishingFor(child))

    fun placed(child: SwingNodeHolder<*>) {
        publishing?.completions?.placed(child)
    }

    fun discardCompletions(child: SwingNodeHolder<*>) {
        completions?.discard(child)
        publishing?.completions?.discard(child)
    }

    /** Includes the destination hosts of groups that moved after their declarations changed. */
    fun includeCurrentHosts() {
        pending.fastForEach { group ->
            var ancestor = group.parent
            while (ancestor is VirtualNodeHolder) ancestor = ancestor.parent
            if (ancestor is SwingNodeHolder<*>) includeHost(ancestor)
        }
    }

    private fun includeHost(host: SwingNodeHolder<*>) {
        if (recordedHosts.add(host)) hostList += host
    }

    /** Releases the placement wait before publishing the group declarations the batch has taken. */
    fun publish(publish: (TakenGroups) -> Unit) {
        if (pending.isEmpty()) return
        val taken = TakenGroups(pending.toList(), hostList.toList(), completions)
        clear()
        val previous = publishing
        publishing = taken
        try {
            publish(taken)
        } finally {
            publishing = previous
        }
    }

    /** Forgets what was recorded. */
    fun clear() {
        completions = null
        if (pending.isEmpty()) return
        pending.clear()
        hostList.clear()
        recordedGroups.clear()
        recordedHosts.clear()
    }
}

/**
 * The groups whose declaration changed, in update order, with their former and current hosts.
 * A group deactivated before [GroupDeclarationEffect] runs still has its former host settled.
 */
internal class TakenGroups(
    val groups: List<VirtualNodeHolder>,
    val hosts: List<SwingNodeHolder<*>>,
    val completions: GroupDeclarationCompletions?,
)

/** Completions whose layout reaches a child's parent in the group effect. */
internal class GroupDeclarationCompletions {
    private val waiting = IdentityHashMap<SwingNodeHolder<*>, ArrayDeque<Completion>>()
    private val placed = ArrayList<SwingNodeHolder<*>>()

    var completing: DelegatingNode<*>? = null
        private set

    fun hasCallbacksFor(child: SwingNodeHolder<*>): Boolean = waiting.containsKey(child)

    fun enqueue(
        child: SwingNodeHolder<*>,
        owner: DelegatingNode<*>,
        complete: () -> Unit,
    ) {
        waiting.getOrPut(child, ::ArrayDeque).addLast(Completion(owner, complete))
    }

    fun placed(child: SwingNodeHolder<*>) {
        if (child in waiting) placed += child
    }

    /** Runs the callbacks whose children published, even when a later child's placement threw. */
    fun completePlaced() {
        try {
            placed.fastForEach { child ->
                val callbacks = waiting[child] ?: return@fastForEach
                while (true) {
                    val entry = callbacks.removeFirstOrNull() ?: break
                    completing = entry.owner
                    entry.complete()
                }
                waiting.remove(child)
            }
        } finally {
            completing = null
        }
    }

    fun discard(child: SwingNodeHolder<*>) {
        waiting.remove(child)?.clear()
    }

    private class Completion(
        val owner: DelegatingNode<*>,
        val complete: () -> Unit,
    )
}
