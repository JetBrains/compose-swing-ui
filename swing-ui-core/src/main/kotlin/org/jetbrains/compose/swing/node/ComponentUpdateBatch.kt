// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.beginSection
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
 *
 * It also holds the property update running on the owner and what that update owes when it ends: the declared nodes
 * to hand to the component's listener, and a delegate's layout node, updated in place, to publish to the parent. Keep
 * these marks here, not as fields of the modifier state: they live for one update, so a field would cost every widget
 * memory for the rest of its life, and an update that throws would leave it set. Each mark names the state whose
 * update raised it, so an update of another state running inside that one neither takes nor clears it.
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

    /** The modifier state being updated, or null outside a modifier update. */
    var diffingState: SwingModifierState? = null

    /** The modifier state whose property update is running on this owner, or `null` outside one. */
    var updatingState: SwingModifierState? = null
        private set

    /** [updatingState] once the declared nodes of its update were marked changed, otherwise `null`. */
    var nodesChangedIn: SwingModifierState? = null
        private set

    /** [updatingState] once a delegate of its node updated a layout node the parent reads, otherwise `null`. */
    var layoutUpdatedIn: SwingModifierState? = null
        private set

    /** Starts a property update of [state], which the update [exitUpdate] ends. */
    fun enterUpdate(state: SwingModifierState) {
        updatingState = state
        nodesChangedIn = null
        layoutUpdatedIn = null
    }

    /**
     * Ends the property update of [state], restoring the update it ran inside, [outerState] with the marks
     * [outerChanged] and [outerLayoutUpdated], and returns whether its declared nodes were marked changed.
     */
    fun exitUpdate(
        state: SwingModifierState,
        outerState: SwingModifierState?,
        outerChanged: SwingModifierState?,
        outerLayoutUpdated: SwingModifierState?,
    ): Boolean {
        val marked = nodesChangedIn === state
        updatingState = outerState
        nodesChangedIn = outerChanged
        layoutUpdatedIn = outerLayoutUpdated
        return marked
    }

    /** Marks that a delegate of [state]'s node updated a layout node in place during [state]'s running update. */
    fun markDelegatedLayoutUpdated(state: SwingModifierState) {
        if (updatingState === state) layoutUpdatedIn = state
    }

    /** Marks the declared nodes of [state]'s running update changed, or returns `false` if none is running. */
    fun markDeclaredNodesChanged(state: SwingModifierState): Boolean {
        if (updatingState !== state) return false
        nodesChangedIn = state
        return true
    }

    /**
     * Opens the section, first discarding what an earlier batch left behind. Called from the applier's
     * `onBeginChanges`.
     *
     * A change pass that fails partway through never reaches [end], because the runtime tells the applier
     * changes ended only where the pass ran to completion. Closing the stale section keeps that failed pass
     * from enclosing every pass that follows it on the same thread. Dropping the containers it marked and the
     * settles it held keeps the next batch from refreshing or settling anything the failed pass never
     * finished touching.
     */
    fun begin() {
        changedGroups.clear()
        changedContainers.clear()
        heldForChildSettle.clear()
        declaredForChildSettle.clear()
        section?.close()
        section = beginSection("apply")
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

    /** Whether an applier update is active. */
    val isRunning: Boolean get() = section != null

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
     * Applies pending component changes and child settlements before closing the section. [endApplyChanges] flushes
     * the requests the batch made, once the widgets are up to date and again after the settles, while the section is
     * still open, so a request that fails fails the batch.
     *
     * The host of a group whose declaration changed settles in [GroupDeclarationEffect] instead, once the group's
     * components have taken that declaration.
     *
     * Called from the applier's `onEndChanges`, which is the only place a batch ends.
     */
    fun end(
        bringWidgetsUpToDate: () -> Unit,
        endApplyChanges: () -> Unit,
    ) {
        try {
            bringWidgetsUpToDate()
            endApplyChanges()
            changedGroups.hosts.fastForEach { heldForChildSettle.remove(it) }
            refreshChangedContainers()
            // A settle writes a widget property and cannot re-enter the applier, so nothing it runs adds to the list.
            heldForChildSettle.fastForEach { it.childSettle?.invoke() }
            endApplyChanges()
        } finally {
            heldForChildSettle.clear()
            declaredForChildSettle.clear()
            changedContainers.clear()
            section?.close()
            section = null
        }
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

    /** The component host of each group in [pending] when it was recorded, once each. */
    val hosts: List<SwingNodeHolder<*>> get() = hostList

    private val hostList = ArrayList<SwingNodeHolder<*>>()

    /** The members of [pending], allocated when the first group is recorded. Empty whenever [pending] is. */
    private val recordedGroups: MutableSet<VirtualNodeHolder> by lazy(LazyThreadSafetyMode.NONE) {
        Collections.newSetFromMap(IdentityHashMap())
    }

    /** The members of [hosts], allocated when the first group is recorded. Empty whenever [hosts] is. */
    private val recordedHosts: MutableSet<SwingNodeHolder<*>> by lazy(LazyThreadSafetyMode.NONE) {
        Collections.newSetFromMap(IdentityHashMap())
    }

    /** Records that [group] stored a different declaration in this pass. */
    fun record(group: VirtualNodeHolder) {
        if (!recordedGroups.add(group)) return
        pending += group
        val host = group.componentHost
        if (recordedHosts.add(host)) hostList += host
    }

    /**
     * Whether a group [node] is composed in changed its declaration in this pass: until [GroupDeclarationEffect],
     * the node joins no host and publishes nothing, and only a withdrawal of its detached layout nodes reaches its
     * host.
     */
    fun await(node: NodeHolder): Boolean = pending.isNotEmpty() && node.parent?.composedInAnyOf(pending) == true

    /** Takes out the groups recorded and their hosts, or returns `null` where there are none. */
    fun take(): TakenGroups? {
        if (pending.isEmpty()) return null
        val taken = TakenGroups(pending.toList(), hosts.toList())
        clear()
        return taken
    }

    /** Forgets what was recorded. */
    fun clear() {
        if (pending.isEmpty()) return
        pending.clear()
        hostList.clear()
        recordedGroups.clear()
        recordedHosts.clear()
    }
}

/**
 * The groups whose declaration changed in a pass, in update order, and the component host each had then. A group
 * deactivated before [GroupDeclarationEffect] runs still has its host settled.
 */
internal class TakenGroups(
    val groups: List<VirtualNodeHolder>,
    val hosts: List<SwingNodeHolder<*>>,
)
