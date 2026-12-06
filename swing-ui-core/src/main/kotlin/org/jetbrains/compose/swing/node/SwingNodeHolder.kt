// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocalMap
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import kotlinx.coroutines.Job
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.disposingOnFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.layout.ChildPlacement
import org.jetbrains.compose.swing.layout.ParentElement
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.ParentRequirementElement
import org.jetbrains.compose.swing.layout.ParentSlotElement
import org.jetbrains.compose.swing.layout.SlotAttachment
import org.jetbrains.compose.swing.layout.acceptedHost
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.SwingModifierState
import org.jetbrains.compose.swing.modifier.attachNodes
import org.jetbrains.compose.swing.modifier.detachNodes
import org.jetbrains.compose.swing.modifier.duringFreshAttachment
import org.jetbrains.compose.swing.modifier.layout.SlotElement
import org.jetbrains.compose.swing.modifier.resetModifierState
import org.jetbrains.compose.swing.tooling.NODE_KEY
import org.jetbrains.compose.swing.tooling.isDebugInspectorInfoEnabled
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.get
import org.jetbrains.compose.swing.util.set
import java.awt.Component
import java.awt.Container
import java.awt.Rectangle
import java.util.IdentityHashMap
import javax.swing.JComponent
import javax.swing.SwingUtilities

/**
 * The region a node's modifier chain declares. It says where the composition wants the component,
 * before the applier has attached it there.
 *
 * @property parentProtocol the protocol identity for the host that owns this region.
 * @param attachment the host's method for installing a component into the region, or `null` for a
 *   component [ExistingSwingNode] claims, which its parent already holds there
 * @property name the region's name, such as `Viewport { }` or `corner(UPPER_LEFT)`
 */
internal class DeclaredSlot<H : Container>(
    val parentProtocol: ParentProtocol<H>,
    private val attachment: SlotAttachment<H>?,
    val name: String,
) {
    /** Whether a host installs a component into this region through its own attachment. */
    val hasAttachment: Boolean get() = attachment != null

    /** This region as [host] holds it, or `null` where the protocol refuses [host]. */
    fun accept(host: Container): AcceptedSlot<H>? =
        parentProtocol.acceptedHost(host)?.let { AcceptedSlot(it, attachment) }
}

/** A region and the host its protocol accepted for it, which installs through the region's own attachment. */
internal class AcceptedSlot<H : Container>(
    private val host: H,
    private val attachment: SlotAttachment<H>?,
) {
    /** Installs [component] through the attachment, which the region has when its node is created. */
    fun install(
        component: Component,
        index: Int,
    ): () -> Unit = requireNotNull(attachment).install(host, component, index)
}

/**
 * How the applier holds a child's component in its host: what put the component there, and how it leaves.
 * The applier records one as it attaches a child and drops it as it takes the child out.
 */
@VisibleForTesting
internal sealed interface Installation {
    /**
     * The name of the region the component fills, or `null` where it has none: a component in the host's
     * index space, or one the host's content attachment installed, which no modifier named.
     */
    val region: String?

    /** Whether the component fills a region of its host rather than standing in its index space. */
    val fillsRegion: Boolean

    /**
     * Takes [component] out of [container], the container of the host it was attached to, marking in [batch] the
     * container it leaves and the area it covered there, in that container's coordinates.
     */
    fun leave(
        component: Component,
        container: Container,
        batch: ComponentUpdateBatch,
    )

    /**
     * Takes [component] out of the container it stands in before its modifier nodes detach. No batch runs then, so the
     * container it leaves revalidates and repaints the area it covered itself: `Container.remove` only
     * invalidates.
     */
    fun park(component: Component)

    /**
     * Frees what holds the component in its host once its node is released, and answers what still stands: a
     * component in its host's index space, or one its parent holds, stays until its host takes it out.
     */
    fun release(): Installation? = this

    /** Whether the composition put [component] in [host], and it stands there now. */
    fun standsByCompositionIn(
        component: Component,
        host: Container,
    ): Boolean = component.parent === host

    /** Whether the composition put [component] in a container and it stands in none now. */
    fun displaced(component: Component): Boolean = component.parent == null

    /** Added to the host's index space with `Container.add`, at the place its composed siblings give it. */
    data object Indexed : Installation {
        override val region: String? get() = null

        override val fillsRegion: Boolean get() = false

        override fun leave(
            component: Component,
            container: Container,
            batch: ComponentUpdateBatch,
        ) {
            val childHost = container.childHost
            val area = component.bounds
            childHost.remove(component)
            batch.markChanged(childHost, area)
        }

        override fun park(component: Component) {
            component.parent?.takeOut(component, component.bounds)
        }
    }

    /**
     * Installed into [region] through a host's own setter, which returned [uninstall] to free the region again.
     */
    class Region(
        override val region: String?,
        private val uninstall: () -> Unit,
    ) : Installation {
        override val fillsRegion: Boolean get() = true

        override fun leave(
            component: Component,
            container: Container,
            batch: ComponentUpdateBatch,
        ) {
            val parent = component.parent
            val area = parent?.let { SwingUtilities.convertRectangle(it, component.bounds, container) }
            batch.markChanged(container, area)
            uninstall()
        }

        override fun park(component: Component) {
            // Freeing a region can leave the component in a container the host no longer shows - a header
            // viewport the pane let go of - so it is taken out of the one it stood in as well.
            val parent = component.parent
            val area = component.bounds
            runEveryStep(uninstall) { parent?.takeOut(component, area) }
        }

        override fun release(): Installation? {
            uninstall()
            return null
        }
    }

    /**
     * A component [ExistingSwingNode] claims, which its parent put where it stands, in [region] where the host
     * holds its children in regions. The composition never adds, removes or moves it.
     */
    class Claimed(
        override val region: String?,
    ) : Installation {
        override val fillsRegion: Boolean get() = region != null

        override fun leave(
            component: Component,
            container: Container,
            batch: ComponentUpdateBatch,
        ) = Unit

        override fun park(component: Component) = Unit

        override fun standsByCompositionIn(
            component: Component,
            host: Container,
        ): Boolean = false

        override fun displaced(component: Component): Boolean = false
    }
}

/**
 * The node type of [SwingApplier]. It holds a Swing [Component] and the bookkeeping that the applier
 * and the modifier chain keep for that component.
 *
 * The Compose runtime calls [onRelease], [onReuse] and [onDeactivate] on it. Components built with
 * [SwingNode] or claimed with [ExistingSwingNode] reach it through [SwingNodeUpdater].
 *
 * It is the node a group holds in the slot table, so it is what a tool walking a composition finds as a
 * group's node. [SwingComponentNode] is its public component-facing contract.
 *
 * A node is either a [CreatedNodeHolder] or an [ExistingNodeHolder], which tells the applier whether the
 * composition owns the component or only borrows it.
 */
@PublishedApi
internal sealed class SwingNodeHolder<T : Component> :
    SwingComponentNode<T>(),
    NodeHolder {
    abstract override val component: T

    /** What this node declares to its parent's layout manager: where it goes, and how it is measured. */
    internal val declaration: ParentDeclaration = ParentDeclaration(this)

    /**
     * Set by the applier on a node [ExistingSwingNode] claims, to end its claim. Called once, when the node is
     * released or parked, after [callerRelease]. A throw from it is not reported.
     */
    internal var releaseBlock: (() -> Unit)? = null

    /**
     * Set by [SwingNode] from the caller's `onRelease`. Called once, when the node is released or parked, before
     * [releaseBlock]; a throw from it is reported to the thread's uncaught-exception handler.
     */
    @PublishedApi
    internal var callerRelease: (() -> Unit)? = null

    /**
     * Diff state for this node's modifier chain, written by
     * [org.jetbrains.compose.swing.modifier.applyModifier].
     */
    internal var modifierState: SwingModifierState? = null

    /**
     * The [CompositionLocal][androidx.compose.runtime.CompositionLocal]s in scope where this node was
     * declared, captured whole so a further local a node needs to read reaches it without a new
     * [SwingNode]/[MenuNode] parameter. Written by [org.jetbrains.compose.swing.modifier.applyCompositionLocalMap]
     * before the node's own modifier is applied, so it reflects the current pass by the time anything
     * reads it after attach.
     */
    internal var compositionLocalMap: CompositionLocalMap = CompositionLocalMap.Empty
        set(value) {
            field = value
            observedLocalMap?.value = value
        }

    internal var observedLocalMap: MutableState<CompositionLocalMap>?
        get() = heldExtras?.observedLocalMap
        set(value) {
            extras.observedLocalMap = value
        }

    /** Outside apply, a sweep from onDetach can run once the leaving node has been unregistered. */
    internal fun drainProviderChanges() {
        val owner = owner ?: return
        val batch = owner.updateBatch
        if (owner.isReleased || modifierState?.detaching == true) return
        if (!batch.holdsObservedChanges && batch.observedChanges.hasPending) owner.deliverSnapshotChanges {}
    }

    override val modifier: SwingModifier
        get() {
            val state = modifierState ?: return SwingModifier
            var occurrences: OccurrenceCounter? = null
            return state.declared.foldIn<SwingModifier>(SwingModifier) { chain, element ->
                if (element !is SwingModifier.NodeElement<*, *>) return@foldIn chain.then(element)
                val occurrence =
                    if (!element.repeats || element.additive) {
                        0
                    } else {
                        (occurrences ?: OccurrenceCounter().also { occurrences = it }).next(element.key)
                    }
                if (state.holdsNode(element, occurrence)) chain.then(element) else chain
            }
        }

    /**
     * Refuses a placement this kind of node cannot declare, before the modifier writes it onto the node.
     *
     * @param slot the region the modifier names, or `null` where it names none.
     * @param parentDeclarations the parent declarations the modifier keeps once each key has resolved.
     */
    internal abstract fun checkDeclaredPlacement(
        slot: SlotElement<*>?,
        parentDeclarations: List<ParentElement>,
    )

    /** The refusal of this node naming no region under [host], which holds each child in the regions of [placement]. */
    internal abstract fun noRegionRefusal(
        host: Container,
        placement: ChildPlacement<*>,
    ): String

    /**
     * The region this node's modifier chain declares, or `null` when the modifier installs the
     * component through `Container.add` instead of a host's own method.
     *
     * The modifier sets it before the applier attaches the component. It says where the composition
     * wants the component. [installation] says where the applier put it.
     */
    internal var declaredSlot: DeclaredSlot<*>? = null

    /**
     * How the applier holds the component in its host, or `null` while it holds it nowhere: before the node is
     * attached, and once the applier has taken it out or the runtime has parked it.
     *
     * Only the applier and the node's own lifecycle write it.
     */
    internal var installation: Installation? = null

    @JvmInline
    internal value class ChildList(
        val entries: MutableList<NodeHolder>?,
    )

    internal var childList = ChildList(null)

    /**
     * The children the applier holds for this component, in composition order.
     *
     * A move reads each moved child's [ParentDeclaration.parentData] from here, because Swing does not
     * give a constraint back after `remove`. A removal also reads them from here, and takes each one out
     * through its [installation].
     * The list lives on the node, so it goes away with the node.
     *
     * A child stands here from the moment the applier takes it in, which for a relocated child is
     * before its component is attached - see [attachmentWait].
     */
    override val children: List<NodeHolder> get() = childList.entries.orEmpty()

    /**
     * Whether the host holding this node in its [children] has yet to attach the component.
     *
     * A node the composition relocates reaches its new host before its own modifier chain has run
     * there, so the placement it names at that host - and with it the attachment that fills a region
     * of the host - is read once the change pass has settled. It stands in the host's child list
     * meanwhile, which is what a remove or a move later in the same pass addresses it by.
     *
     * The applier marks it pending; the component clears it when its own attachment starts.
     */
    override var attachmentWait: AttachmentWait = AttachmentWait.None

    /**
     * Whether [onDeactivate] has run on this node.
     *
     * A parked node stays in the host's [children] until the composition removes it for good - the
     * runtime keeps a deactivated group's place rather than dropping it, since it is what a later
     * reactivation would resume were this node type reusable - so it goes on standing there with its
     * component already detached and its region, if it filled one, already released. Only the
     * applier's own `remove`/`move` calls ever take such a holder out of a host's children.
     *
     * [onDeactivate] writes it, and so does a [CallerComponentNodeHolder] another node took the component from.
     */
    final override var deactivated: Boolean = false
        protected set

    /**
     * Whether this node's use of its component ended for good, so it tells the component nothing and writes
     * nothing. Unlike [deactivated], which the runtime leaves set while it reuses a parked node, this never
     * holds for a node that is parked and reactivated. Only a [CallerComponentNodeHolder] ends its use.
     */
    internal open val usedUp: Boolean get() = false

    /**
     * How this node holds its children, as declared on [SwingNode] or [ExistingSwingNode]. It is
     * [ChildPlacement.Indexed] when the node declares nothing.
     *
     * The applier reads it when a child arrives, and again when a child is removed or moved. It
     * therefore also records how the attached children were reached.
     */
    @PublishedApi
    internal var childPlacement: ChildPlacement<T> = ChildPlacement.Indexed

    /**
     * What this node's composition owns and every node under it shares - see [SwingCompositionOwner],
     * which states when a node is attached to it and why it has to be then.
     *
     * It is null before insertion, after the node is released, and on a root once its composition is disposed
     * or fails to build.
     */
    final override var owner: SwingCompositionOwner? = null
        private set(value) {
            if (field !== value) {
                field?.demandOrder?.topologyChanged()
                value?.demandOrder?.topologyChanged()
            }
            field = value
        }

    override var parent: NodeHolder? = null

    internal class ProvidedKeys {
        val counts = LinkedHashMap<ImplicitElementKey, Int>()
    }

    internal class HolderExtras {
        var observedLocalMap: MutableState<CompositionLocalMap>? = null
        var implicitProvided: ProvidedKeys? = null
        var publications: IdentityHashMap<SwingModifier.Node, ImplicitPublication>? = null
    }

    internal var heldExtras: HolderExtras? = null

    internal val extras: HolderExtras get() = heldExtras ?: HolderExtras().also { heldExtras = it }

    /** The publications the nodes attached here keep, or null while none does. */
    internal var publications: IdentityHashMap<SwingModifier.Node, ImplicitPublication>?
        get() = heldExtras?.publications
        set(value) {
            if (value != null) extras.publications = value else heldExtras?.publications = null
        }

    internal val implicitProvided: LinkedHashMap<ImplicitElementKey, Int>?
        get() = heldExtras?.implicitProvided?.counts

    final override val componentHost: SwingNodeHolder<*> get() = this

    final override val placesChildren: Boolean get() = !deactivated

    final override val childGroupDeclarations: List<ParentElement> get() = emptyList()

    final override val declaredName: String get() = component.declaredName

    final override val isAttached: Boolean get() = owner != null && !deactivated

    override fun checkPlacementUnder(
        host: SwingNodeHolder<*>,
        container: Container,
        regions: ChildRegions,
    ) {
        host.checkPlacementOf(container, this)
        declaration.checkAttachableUnder(container.childHost)
    }

    final override fun takeGroupDeclarations(
        parent: NodeHolder,
        index: Int,
        container: Container,
        regions: ChildRegions,
    ) {
        if (deactivated) {
            // Deactivated while waiting for this effect: it is never attached again, so nothing is left to wait for.
            attachmentWait = AttachmentWait.None
            return
        }
        disposingOnFailure<Unit>({ declaration.refuseLayout() }) {
            if (joinHostIfWaiting(parent, index, container, regions)) return
            if (standsByCompositionIn(container.childHost) && declaration.reapply()) {
                owner?.updateBatch?.changedGroups?.placed(this)
            }
        }
    }

    final override fun checkUpdatedPlacement(
        host: SwingNodeHolder<*>,
        regions: ChildRegions,
    ) = with(regions) { host.checkUpdatedPlacementOf(this@SwingNodeHolder) }

    /**
     * The ordered projection of the composition children, stopping at each component node. It includes component
     * nodes awaiting attachment and deactivated ones. Attachment readiness, composition-owned installation and
     * physical container membership are checked separately by each reader.
     *
     * Region, root-slot and menu hosts refuse virtual children before reading this projection, so their flattened
     * indices equal composition indices. Without groups, this is the host's own child list without a copy.
     * With groups, the flattened list is rebuilt at most once between structural mutations.
     */
    internal val flattenedChildren: List<SwingNodeHolder<*>>
        get() = if (children.isEmpty()) emptyList() else childProjection.children

    private var projection: ChildProjection? = null
    internal val childProjection: ChildProjection
        get() = projection ?: ChildProjection(this).also { projection = it }

    final override fun flattenInto(destination: MutableList<SwingNodeHolder<*>>) {
        destination.add(this)
    }

    /**
     * Takes this node and its children out of the composition they stand in and into [owner]. With [forGood], the
     * modifier is reset as on release rather than only detached, for a node that stands in no composition after.
     *
     * Every step of leaving the previous composition is attempted for this node and for each child, even when one
     * throws. The first failure propagates, with the later ones suppressed on it, and the node does not join [owner].
     */
    override fun moveTo(
        owner: SwingCompositionOwner?,
        forGood: Boolean,
    ) {
        val previous = this.owner
        if (owner === previous) return
        if (previous != null) {
            previous.updateBatch.changedGroups.discardCompletions(this)
            runEveryStep(
                {
                    if (!deactivated) {
                        tellComponentDetached()
                        if (forGood) resetModifierState() else modifierState?.detachNodes(this, previous.diagnostics)
                    }
                },
                { previous.snapshotObserver.clear(this) },
                { previous.cancelAfterValidation(this) },
                { this.owner = null },
                { moveChildrenTo(null, forGood) },
            )
        }
        if (owner != null) {
            this.owner = owner
            if (!deactivated) {
                tellComponentAttached()
                modifierState?.let { state ->
                    if (state.records != null) {
                        state.duringFreshAttachment { state.attachNodes(this, owner.diagnostics) }
                    }
                    if (state.hasIdleRetiring()) recheckDemand()
                    if (state.implicitElements != null && !owner.hasProviderWork) recheckDemand()
                }
            }
            moveChildrenTo(owner, forGood)
        }
    }

    /**
     * The settle this node's update handed over to run against its children, or `null` for a node
     * that declares none. See [SwingNodeUpdater.reconcileWithChildren].
     *
     * It outlives the pass that handed it over, because the pass that changes this node's children is
     * not always a pass that recomposes the node: a strip that grows behind an `if` in the content
     * would otherwise leave the node with nothing to settle its standing declaration against. What
     * the block captured stays current, since a node is recomposed whenever anything it captures
     * moves.
     */
    internal var childSettle: (() -> Unit)? = null

    /**
     * The node is leaving the composition for good. The region it fills is released and its teardown runs
     * whether or not the reset throws. A listener is told the node detached only while it is attached: a
     * deactivation has told it already.
     */
    override fun onRelease() {
        try {
            reset(resetNodes = false, detaching = isAttached)
        } finally {
            // A node released together with its host is still installed in its region when the runtime
            // releases it; the remove, move and clear routes free it otherwise.
            // The call is unguarded because both the installed and the uninstalled state are
            // legitimate: an ordinary remove or move has already freed the region.
            try {
                installation = installation?.release()
            } finally {
                try {
                    release()
                } finally {
                    owner = null
                }
            }
        }
    }

    /**
     * The runtime is reusing this holder in place, for content that stayed in the same slot without
     * ever being parked. An `update` follows, and re-applies the whole modifier chain from the clean
     * baseline this leaves. A [SwingComponentNodeListener] component is told the node detached and attached
     * again.
     *
     * The node type this holder backs is not reusable, so the runtime never reactivates a parked
     * node through this callback: a parked node is released for good, and the content that reactivates
     * it gets a fresh node built by a fresh call to `factory`.
     */
    override fun onReuse() {
        try {
            reset(resetNodes = true, detaching = true)
        } finally {
            tellComponentAttached()
        }
    }

    /**
     * The node was parked: it moved into a parked `movableContent` holder, or the reusable content
     * around it went inactive.
     *
     * A parked node is never driven again - the runtime releases it and the content that reactivates
     * inserts a fresh node in its place - so nothing here is kept for a later pass to restore. The
     * component leaves its Swing parent and gives up its region before its modifier nodes reset and detach.
     * A component [ExistingSwingNode] claims stays where its parent holds it.
     */
    override fun onDeactivate() {
        val wasActive = !usedUp
        val installed = installation
        installation = null
        var failure = collectFailure(null) { installed?.park(component) }
        failure =
            collectFailure(failure) {
                // The component listener still sees an attached node during its callback.
                if (wasActive) tellComponentDetached()
                deactivated = true
                owner?.demandOrder?.topologyChanged()
                if (wasActive) reset(resetNodes = true, detaching = false)
            }
        failure = collectFailure(failure) { release() }
        failure?.let { throw it }
    }
}

/**
 * Runs this terminal node's teardown once, whether removal or parking ends its lifetime. What the teardown
 * records through this node in its owner is dropped after it.
 */
private fun SwingNodeHolder<*>.release() {
    try {
        runReportingUncaught { callerRelease?.invoke() }
        releaseBlock?.invoke()
    } finally {
        owner?.snapshotObserver?.clear(this)
        owner?.cancelAfterValidation(this)
        callerRelease = null
        releaseBlock = null
    }
}

/**
 * Puts the node back to the state a new node starts from.
 *
 * It removes the published node a tool reads, detaches the listeners the modifier chain installed,
 * restores the properties the modifier changed, drops the settle held against this node's children,
 * and, once the modifier has torn down, drops this node's tracked reads and pending requests in its owner, so
 * what the teardown records through this node goes with them. A settle left held would be
 * run against a declaration the composition no longer makes; an update that still declares one hands
 * it over again on the pass that follows. The detach covers every modifier-installed listener,
 * including the built-in domain listener of the component.
 *
 * It does not change where the component lives: [ParentDeclaration.parentData], [SwingNodeHolder.declaredSlot]
 * and [SwingNodeHolder.childPlacement] all survive. With [resetNodes], every node of the modifier is reset before any
 * detaches. With [detaching], a [SwingComponentNodeListener] component is first told this node detached, so it
 * stops observing through the node before the modifier tears down.
 *
 * The published node is removed and the modifier torn down even when removing the published node throws; the
 * first failure propagates, with the later one suppressed on it.
 */
private fun SwingNodeHolder<*>.reset(
    resetNodes: Boolean,
    detaching: Boolean,
) {
    owner?.updateBatch?.changedGroups?.discardCompletions(this)
    if (detaching) tellComponentDetached()
    try {
        runEveryStep(::clearPublishedNode) { resetModifierState(resetNodes) }
    } finally {
        owner?.snapshotObserver?.clear(this)
        owner?.cancelAfterValidation(this)
        childSettle = null
    }
}

/**
 * A node whose component the composition places in its parent's container: installed into the region it
 * names, or added by index.
 */
@PublishedApi
internal sealed class PlacingNodeHolder<T : Component> : SwingNodeHolder<T>() {
    /**
     * The composition puts the component into the container of [parent]'s host: installed into the region it
     * names, or added by index. Under a group whose declaration changed in this pass, the component waits for
     * [GroupDeclarationEffect] instead.
     */
    override fun attachTo(
        parent: NodeHolder,
        container: Container,
        index: Int,
        regions: ChildRegions,
    ) {
        if (awaitsGroupEffect) {
            attachmentWait = AttachmentWait.Placement
            return
        }
        attachmentWait = AttachmentWait.None
        val host = parent.componentHost
        val componentIndex = host.childProjection.indexOf(this, index)
        with(regions) { host.attachCreated(container, this@PlacingNodeHolder, componentIndex) }
    }

    override fun noRegionRefusal(
        host: Container,
        placement: ChildPlacement<*>,
    ): String =
        "A ${host.declaredName} holds each child in one of its own regions rather than as an indexed child, " +
            "so every child must declare which region it fills. The ${component.declaredName} declared here " +
            "names none. ${placement.throughRegionCalls("Name the region it fills")}"

    /** The composition installs the component into the region it names, so the region needs an attachment. */
    override fun checkDeclaredPlacement(
        slot: SlotElement<*>?,
        parentDeclarations: List<ParentElement>,
    ) {
        if (slot == null) return
        requireNotNull(slot.attachment) {
            "A ${component.declaredName} names the region ${slot.regionName} without a SlotAttachment, so " +
                "nothing would put it there: slot(parentProtocol, name) only names the region a component " +
                "claimed by ExistingSwingNode already stands in. Pass the attachment that installs it: " +
                "SwingModifier.slot(parentProtocol, name, attachment)."
        }
    }
}

/** A node whose component its own factory built; the composition owns the component. */
@PublishedApi
internal class CreatedNodeHolder<T : Component>
    @PublishedApi
    internal constructor(
        override val component: T,
    ) : PlacingNodeHolder<T>()

/**
 * A node whose component the caller built and keeps, placed through its [MovableComponent] while its call is
 * composed. See [movableComponentOf].
 *
 * The node claims the component as it is first inserted, before it publishes itself or applies its modifier. A
 * move may replace its installation but never ends the claim; release, deactivation and another node taking the
 * component do, through [finishUse]. A node another one took the component from is deactivated: it tells the
 * component nothing, writes nothing and is attached nowhere.
 *
 * A throw while attaching, validating or writing the modifier ends no claim: it stops this node's recomposer,
 * and the next node to place the component from another one takes the claim over.
 */
internal class CallerComponentNodeHolder(
    override val component: JComponent,
    private val movable: MovableComponent,
) : PlacingNodeHolder<JComponent>() {
    override var usedUp: Boolean = false
        private set

    /** Claims the component for this node, then takes it from the container it is in. */
    override fun insertedUnder(parent: NodeHolder) {
        val owner = parent.componentHost.owner
        movable.claim(this, owner?.coroutineContext?.get(Job))
        component.parent?.let { it.takeOut(component, component.bounds) }
    }

    /** Whether this node uses the component in a composition that runs in [recomposer] and is not released. */
    internal fun isUsedIn(recomposer: Job?): Boolean {
        val owner = owner ?: return false
        return !owner.isReleased && owner.coroutineContext[Job] === recomposer
    }

    override fun onRelease() {
        try {
            finishUse()
        } finally {
            super.onRelease()
        }
    }

    override fun onDeactivate() {
        try {
            super.onDeactivate()
        } finally {
            endUse()
        }
    }

    /**
     * Ends this node's use of the component, once: the modifier is given back, the component leaves where the
     * installation put it - a region through its undo, the host's container otherwise - and
     * the claim is cleared. The node is deactivated after, so the later callbacks of the runtime find nothing to
     * do. Every step is attempted; the first failure propagates.
     */
    internal fun finishUse() {
        if (usedUp) return
        val installed = installation
        installation = null
        try {
            runEveryStep(
                { reset(resetNodes = false, detaching = isAttached) },
                {
                    val stoodIn = component.parent
                    val area = component.bounds
                    // An indexed installation stays after its release: the host's container holds the child.
                    if (installed?.release() != null) {
                        (parent?.componentHost?.component as? Container)?.childHost?.remove(component)
                    }
                    // A takeover runs outside the old owner's batch, and `Container.remove` only invalidates.
                    if (stoodIn != null && component.parent !== stoodIn) {
                        stoodIn.revalidate()
                        stoodIn.repaint(area.x, area.y, area.width, area.height)
                    }
                },
            )
        } finally {
            endUse()
        }
    }

    private fun endUse() {
        usedUp = true
        deactivated = true
        owner?.demandOrder?.topologyChanged()
        movable.release(this)
    }
}

/**
 * A node whose component its claim found; the composition only borrows it. See [ExistingSwingNode].
 */
@PublishedApi
internal class ExistingNodeHolder<P : Component, T : Component>
    @PublishedApi
    internal constructor(
        /**
         * The type of the component of the node this one is inserted under; the node is refused when
         * that component is not a [parentType].
         */
        private val parentType: Class<P>,
        /**
         * The type of the claimed component; the node is refused when [claim] returns `null` or something
         * that is not a [type].
         */
        private val type: Class<out T>,
        /**
         * The call that declared this node, which a refusal names it by when no slot does; its
         * value is null when the caller gave none.
         */
        internal val declaringCall: State<String?>,
        /**
         * Runs as the applier first inserts the node, on the component of the node it inserts it under,
         * before the node's update runs.
         */
        private val claim: P.() -> Component?,
    ) : SwingNodeHolder<T>() {
        private lateinit var claimed: T

        override val component: T
            get() = claimed

        /**
         * The component of the node this one is composed directly under, which placed [component]. A node
         * relocated under another parent is refused.
         */
        internal lateinit var parentComponent: Component
            private set

        /** Runs the claim on the component of [parent], the node this one is first inserted under. */
        override fun insertedUnder(parent: NodeHolder) {
            check(!::claimed.isInitialized) {
                "An ExistingSwingNode claims its component once, when it is first inserted."
            }
            parent.checkClaimable()
            val claimedFrom = parent.componentHost.component
            check(parentType.isInstance(claimedFrom)) {
                "ExistingSwingNode claims its component from a ${parentType.simpleName}, but it is composed under a " +
                    "${claimedFrom.declaredName}. Compose it directly under the ${parentType.simpleName} whose " +
                    "component it configures."
            }
            val found =
                checkNotNull(parentType.cast(claimedFrom).claim()) {
                    "ExistingSwingNode found no component: its claim returned null on the " +
                        "${claimedFrom.declaredName} it is composed under. Claim a part the " +
                        "${claimedFrom.declaredName} has for as long as this node is composed."
                }
            check(type.isInstance(found)) {
                "ExistingSwingNode claims a ${type.simpleName}, but its claim returned a ${found.declaredName} " +
                    "from the ${claimedFrom.declaredName}."
            }
            claimed = type.cast(found)
            parentComponent = claimedFrom
        }

        override fun checkPlacementUnder(
            host: SwingNodeHolder<*>,
            container: Container,
            regions: ChildRegions,
        ) {
            super.checkPlacementUnder(host, container, regions)
            parent?.checkClaimable()
            with(regions) { host.checkClaim(this@ExistingNodeHolder) }
        }

        /** The parent already placed the claimed component, so attachment only registers the node. */
        override fun attachTo(
            parent: NodeHolder,
            container: Container,
            index: Int,
            regions: ChildRegions,
        ) {
            declaration.checkAttachableUnder(container)
            attachmentWait = AttachmentWait.None
            with(regions) { parent.componentHost.takeClaimed(this@ExistingNodeHolder) }
        }

        override fun noRegionRefusal(
            host: Container,
            placement: ChildPlacement<*>,
        ): String =
            "A ${component.declaredName} claimed by ExistingSwingNode names no region of the ${host.declaredName}, " +
                "which holds each child in one. ${placement.throughRegionCalls("Name the region it stands in")}"

        /**
         * Naming the region the component stands in is the one placement this node declares, and it names it
         * without an attachment: the parent placed the component, so nothing installs it and no layout manager
         * would read parent data for it.
         */
        override fun checkDeclaredPlacement(
            slot: SlotElement<*>?,
            parentDeclarations: List<ParentElement>,
        ) {
            if (slot != null) {
                require(slot.attachment == null) {
                    "A ${component.declaredName} claimed by ExistingSwingNode names the region ${slot.regionName} " +
                        "with a SlotAttachment, but its parent already holds it there, so the attachment would never " +
                        "run. Name the region without one: SwingModifier.slot(parentProtocol, name)."
                }
            }
            checkPlacedByParent(parentDeclarations)
        }

        /**
         * Refuses a parent-data or parent-layout declaration among [declarations]. An inheritable layout
         * declaration whose protocol refuses [parentComponent] is left out instead.
         */
        internal fun checkPlacedByParent(declarations: List<ParentElement>) {
            val parent = parentComponent
            val element =
                declarations.fastFirstOrNull {
                    it !is ParentSlotElement && it !is ParentRequirementElement &&
                        !(it is ParentLayoutElement && parent is Container && it.isLeftOutUnder(parent))
                }
            if (element != null) {
                error(
                    "${declaredCall(element)} places a component in its parent, but this ExistingSwingNode " +
                        "configures a ${component.declaredName} its parent ${parent.declaredName} placed. Declare " +
                        "placement where the parent builds the component.",
                )
            }
            val requirement = declarations.fastFirstOrNull { it is ParentRequirementElement } ?: return
            error(
                "${requirement.name} requires its parent to be ${requirement.parentProtocol.description}, but this " +
                    "ExistingSwingNode configures a ${component.declaredName} its parent ${parent.declaredName} " +
                    "placed, so the requirement cannot be checked. Declare it where the parent builds the component.",
            )
        }

        /** The node leaves; its component stays where the parent holds it, so the content it composed leaves it. */
        override fun onRelease() {
            try {
                super.onRelease()
            } finally {
                removeComposedChildren()
            }
        }

        /**
         * Takes the components this node's content added by index out of its component, which stays where its
         * parent holds it rather than leaving with them. A child filling a region releases it itself, and a child
         * the composition relocated in the same pass stands under its new host and is left there.
         */
        private fun removeComposedChildren() {
            val host = (component as? Container)?.childHost ?: return
            var removed = false
            flattenedChildren.removeComposedFrom(host) {
                host.repaint(it.x, it.y, it.width, it.height)
                removed = true
            }
            if (removed) host.revalidate()
        }
    }

/**
 * [element] as the modifier call that declared it. A layout node stands in its element's place, so the call
 * named is the element's.
 *
 * @param element the layout element whose declaring call is named.
 */
internal fun SwingNodeHolder<*>.declaredCall(element: ParentElement): String {
    val declared =
        modifierState?.records?.fastFirstOrNull { it.key == null && it.node === element }?.element as? ParentElement
            ?: element
    return "SwingModifier.${declared.name}()"
}

/**
 * Publishes this node on its own component, if [isDebugInspectorInfoEnabled] is on, the component is
 * a [JComponent] and the node still uses it. Called by the applier's `insertTopDown`, on the node's way into
 * the composition - not from [SwingNodeHolder.attachedTo], whose caller for the composition's root node never
 * runs it through the applier, so anything published there would never be cleared.
 */
internal fun SwingNodeHolder<*>.publishForInspection() {
    if (!isDebugInspectorInfoEnabled || usedUp) return
    val host = component as? JComponent ?: return
    host[NODE_KEY] = this
}

/**
 * Removes the node this node published, leaving another node's standing.
 *
 * Two nodes can hold one component - a `factory` that hands back the same instance - and the applier
 * publishes the node coming in before the runtime releases the one going out, so what a released node
 * finds may be the live node's.
 */
private fun SwingNodeHolder<*>.clearPublishedNode() {
    val host = component as? JComponent ?: return
    if (host[NODE_KEY] === this) host[NODE_KEY] = null
}

/** Removes [component] from this container and repaints [area], which it covered, once the container revalidates. */
private fun Container.takeOut(
    component: Component,
    area: Rectangle,
) {
    remove(component)
    revalidate()
    repaint(area.x, area.y, area.width, area.height)
}

/**
 * Takes this child's component out of [container], the container of the host it was attached to, through the
 * [SwingNodeHolder.installation] that put it there, marking in [batch] the container it leaves and the area it
 * covered there.
 * A child the applier holds nowhere leaves nothing.
 */
internal fun SwingNodeHolder<*>.leaveHost(
    container: Container,
    batch: ComponentUpdateBatch,
) {
    val installed = installation ?: return
    installation = null
    installed.leave(component, container, batch)
}

/**
 * Whether the composition put this child's component in [host] and it stands there now. A child
 * [ExistingSwingNode] claims never does, even where it stands in [host]: its parent placed it, as it places
 * a component nobody composed.
 */
internal fun SwingNodeHolder<*>.standsByCompositionIn(host: Container): Boolean =
    attachedToHost && installation?.standsByCompositionIn(component, host) == true

/**
 * Whether the composition put this child's component in a container, has not parked it, and it stands in no
 * container now. A child [ExistingSwingNode] claims never is: its parent places it.
 */
internal val SwingNodeHolder<*>.displaced: Boolean
    get() = !deactivated && installation?.displaced(component) == true

/**
 * Takes out of [host] the component of each of these children that
 * [stands in it by composition][standsByCompositionIn], handing [removed] the area each one leaves, in
 * [host]'s coordinates.
 */
internal inline fun List<SwingNodeHolder<*>>.removeComposedFrom(
    host: Container,
    removed: (area: Rectangle) -> Unit,
) {
    fastForEach { child ->
        if (child.standsByCompositionIn(host)) {
            val area = child.component.bounds
            host.remove(child.component)
            removed(area)
        }
    }
}
