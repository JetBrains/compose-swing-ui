// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.disposingOnFailure
import org.jetbrains.compose.swing.layout.MeasurementLayoutManager
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentElement
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.ParentRequirementElement
import org.jetbrains.compose.swing.layout.ParentSlotElement
import org.jetbrains.compose.swing.layout.acceptedHost
import org.jetbrains.compose.swing.layout.mayBeLeftOut
import org.jetbrains.compose.swing.modifier.ChainEntry
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeRecord
import org.jetbrains.compose.swing.modifier.ResolvedParentDeclarations
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.identitySet
import org.jetbrains.compose.swing.modifier.layout.SlotElement
import org.jetbrains.compose.swing.modifier.resolveParentDeclarations
import org.jetbrains.compose.swing.modifier.retainedParentDeclarations
import org.jetbrains.compose.swing.util.fastAll
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastMap
import org.jetbrains.compose.swing.util.fastMapNotNull
import java.awt.Component
import java.awt.Container
import java.awt.LayoutManager2
import java.util.IdentityHashMap

/**
 * What one node declares to the layout manager of the parent that holds it.
 *
 * The folded [parentData] and [parentLayoutElements] are one declaration: a capable parent receives
 * both together, while a conventional Swing parent receives the parent data through its ordinary
 * `LayoutManager2` protocol.
 *
 * The node's own modifier declares part of it. The [VirtualSwingNode]s the node is composed in, up to its host,
 * declare more, outermost first and ahead of the node's own. Delegated layout takes the delegator's place.
 * The host checks exactly what it receives. Under a group whose declaration changed in the pass in flight, the node
 * checks and publishes the merged declaration in [GroupDeclarationEffect]. Modifier pass boundaries can withdraw
 * detached layout nodes before that effect runs.
 */
internal class ParentDeclaration(
    internal val node: SwingNodeHolder<*>,
) {
    internal val component: Component get() = node.component

    /** The host and the declaration it last received. */
    private val publication = LayoutPublication(node)

    /** What the node's own modifier declares. */
    internal var own: OwnDeclaration = OwnDeclaration.None
        private set

    /** The in-progress modifier layout declaration, while its records are being applied. */
    internal var modifierLayoutPass: ModifierLayoutPass?
        get() = activeLayoutPass?.modifierLayoutPass
        set(value) {
            if (value != null && layoutPass === EmptyActiveLayoutPass) {
                layoutPassForMark.modifierLayoutPass = value
            } else {
                activeLayoutPass?.modifierLayoutPass = value
            }
        }

    private var layoutPass: LayoutPassState? = null

    internal val hasEmptyModifierLayout: Boolean get() = own === OwnDeclaration.None && layoutPass == null

    private val activeLayoutPass: LayoutPassState?
        get() = layoutPass?.takeIf { it.active && it !== EmptyActiveLayoutPass }

    private val layoutPassForMark: LayoutPassState
        get() {
            val pass = layoutPass
            if (pass != null && pass !== EmptyActiveLayoutPass) return pass
            return LayoutPassState().also {
                it.active = pass === EmptyActiveLayoutPass
                layoutPass = it
            }
        }

    /** [own] merged with its virtual ancestors at the most recent check. */
    private var merged: PlacementDeclaration = OwnDeclaration.None

    /** The host the applier attached the component to. */
    internal val attachedHost: Container? get() = publication.host

    /** The declarations of the groups the node is composed in now. */
    private val groups: List<ParentElement> get() = node.parent?.childGroupDeclarations.orEmpty()

    /** The current declaration before installation, or the checked one while installed. */
    private val placementDeclaration: MergedDeclaration
        get() = (if (node.awaitingAttachment || node.installation == null) own.mergedWith(groups) else merged).combined

    /** The data the retained parent-data declarations fold to, or `null` for indexed placement. */
    val parentData: Any? get() = placementDeclaration.parentData

    /** The family that produced [parentData], or `null` without a parent-data declaration. */
    val parentProtocol: ParentProtocol<*>? get() = placementDeclaration.parentProtocol

    /**
     * The declarations that a measuring parent interprets after parent-data declarations have folded: those of the
     * enclosing groups, then the node's own in modifier declaration order, including its styles. The last
     * non-additive declaration of a key wins. Each [ParentLayoutNodeElement] is represented by its node.
     * [layoutElementsUnder] leaves out declarations the parent cannot interpret.
     */
    val parentLayoutElements: List<ParentLayoutElement>
        get() = placementDeclaration.layoutElements()

    /** Takes a resolved declaration and publishes it if the host receives a change or an invalidating write. */
    internal fun applyComponentLayout(
        incoming: OwnDeclaration,
        written: List<ParentLayoutNode>?,
    ) {
        if (node.awaitingAttachment) {
            // A moved node reattaches its records before its destination modifier has replaced its parent data.
            own = incoming
            return
        }
        if (node.awaitsGroupEffect) {
            own = incoming
            merged = merged.withoutDetachedNodes()
            publication.withdrawDetachedNodes()?.revalidate()
            return
        }
        val next = incoming.withoutDetachedNodes().mergedWith(groups)
        val combined = next.combined
        val host = publication.host?.takeIf { node.attachedToHost }
        val checked = host?.let { combined.checkedUnder(it, node.declaredSlot) }
        own = incoming
        if (host != null && checked != null) {
            val received = layoutElementsUnder(host, checked.received)
            val wrote = written?.filter { held -> received.fastAny { it === held } }.orEmpty()
            val retrying = layoutPass?.publicationRefused == true
            publication.publish(
                combined,
                received,
                force = retrying || wrote.isNotEmpty(),
                revalidateForced = retrying || wrote.any { it.shouldAutoInvalidate },
            ) {
                val previous = merged.combined
                val previousReceived = layoutElementsUnder(host, previous.layoutElements())
                val refusedOwner = combined.refusedLayoutOwner(previous, previousReceived, received, wrote)
                layoutPassForMark.refused(refusedOwner)
                refuseLayout(wrote, refusedOwner)
            }
            layoutPass?.clearRefusal()
        }
        merged = next
    }

    /** A measuring parent can store a declaration before refusing it. */
    fun hasRefusedLayout(owner: DelegatingNode<*>): Boolean = layoutPass?.wasRefused(owner) == true

    /** Marks a change to the modifier's parent declaration. */
    fun markLayoutDirty() {
        val pass = layoutPassForMark
        if (!pass.dirty) pass.dirty = true
    }

    /** Marks a write before calling the node, so a failed update also reaches the parent. */
    fun markLayoutWrite(node: ParentLayoutNode) {
        val pass = layoutPassForMark
        if (!pass.dirty) pass.dirty = true
        // Initial attachment publishes the declaration unconditionally.
        if (publication.host != null) pass.recordWrite(node)
    }

    /** Publishes pending layout just before a component callback or as the enclosing pass ends. */
    fun flushLayout(
        keepDetachedLayout: Boolean = false,
        withdrawLayout: Boolean = false,
    ) {
        val pass = activeLayoutPass ?: return
        if (!pass.dirty) return
        pass.dirty = false
        val written = pass.takeWrites()
        val incoming =
            pass.modifierLayoutPass?.resolve() ?: run {
                own.refreshNodeElements()
                if (keepDetachedLayout) own else own.withoutDetachedNodes()
            }
        if (withdrawLayout) {
            own = incoming
            merged = merged.withoutDetachedNodes()
            publication.withdrawDetachedNodes()
        } else {
            applyComponentLayout(incoming, written)
        }
    }

    /** Ends a layout pass even when applying its records fails. Nested updates share the enclosing pass. */
    inline fun <T> duringLayoutPass(
        keepDetachedLayout: Boolean = false,
        withdrawLayout: Boolean = false,
        apply: () -> T,
    ): T {
        val held = layoutPass
        if (held?.active == true) return apply()
        if (held == null) {
            layoutPass = EmptyActiveLayoutPass
        } else {
            held.active = true
        }
        try {
            val result = runCatching(apply)
            val failure = collectFailure(result.exceptionOrNull()) { flushLayout(keepDetachedLayout, withdrawLayout) }
            failure?.let { throw it }
            return result.getOrThrow()
        } finally {
            val pass = activeLayoutPass
            if (pass != null && (pass.dirty || pass.publicationRefused)) {
                pass.active = false
                pass.modifierLayoutPass = null
            } else {
                layoutPass = null
            }
        }
    }

    /**
     * Records that the applier has attached this component under [host], and declares its initial layout state after
     * `Container.add` has registered the component with Swing.
     *
     * @param host the container the component was added to.
     * @param received the layout elements [checkAttachableUnder] checked against [host] and returned.
     */
    fun attachedUnder(
        host: Container,
        received: List<ParentLayoutElement>,
    ) {
        val next = own.mergedWith(groups)
        val combined = next.combined
        publication.attach(host, combined.parentData, combined.parentProtocol, layoutElementsUnder(host, received))
        layoutPass?.clearRefusal()
        merged = next
    }

    /**
     * Validates that [host] can accept this declaration before the applier mutates its Swing children, and returns
     * the layout elements it checked, which [host] receives. A node that waits for [GroupDeclarationEffect] is checked
     * there and declares nothing here.
     */
    fun checkAttachableUnder(host: Container): List<ParentLayoutElement> = acceptedUnder(host).received

    /**
     * [checkAttachableUnder], which also returns the region the node names as [host] holds it.
     *
     * @param host the container receiving this declaration.
     */
    fun acceptedUnder(host: Container): CheckedPlacement {
        if (node.awaitsGroupEffect) return CheckedPlacement(emptyList(), null)
        var refusedOwner: DelegatingNode<*>? = null
        return disposingOnFailure({
            val groups = node.owner?.updateBatch?.changedGroups
            if (groups?.isPublishingFor(node) != true) {
                node.discardRefusedDeclarations(refusedOwner)
            }
        }) {
            val combined = own.mergedWith(groups).combined
            val checked = combined.checkedUnder(host, node.declaredSlot) { refusedOwner = combined.layoutOwnerOf(it) }
            node.checkLayoutElementsUnder(host, checked.received) { refusedOwner = combined.singleLayoutOwner(it) }
            checked
        }
    }

    /**
     * Re-applies this component's layout declaration without changing its place among siblings, merged with the
     * groups it is composed in now and checked against the host. A node that waits for [GroupDeclarationEffect]
     * reapplies its declaration in that effect.
     */
    fun reapply(): Boolean {
        val host = publication.host?.takeIf { node.attachedToHost && !node.awaitsGroupEffect } ?: return false
        val next = own.mergedWith(groups)
        val combined = next.combined
        val checked = combined.checkedUnder(host, node.declaredSlot)
        node.checkLayoutElementsUnder(host, checked.received)
        publication.publish(
            combined,
            layoutElementsUnder(host, checked.received),
            force = true,
        ) {
            layoutPassForMark.refused(null)
        }
        layoutPass?.clearRefusal()
        merged = next
        return true
    }

    /** Restores the last layout before notifying the owners of the refused declarations. */
    fun refuseLayout(
        written: List<ParentLayoutNode> = emptyList(),
        refusedOwner: DelegatingNode<*>? = null,
    ) {
        val retained = merged.withoutDetachedNodes()
        val discardedOwners = DeclarationRefusal.discardLayoutChanges(merged.own, own, retained.own, written)
        own = retained.own
        merged = retained
        node.discardRefusedDeclarations()
        if (refusedOwner != null) discardedOwners.add(refusedOwner)
        var failure: Throwable? = null
        discardedOwners.toList().fastForEach { owner ->
            if (owner.isAttached) failure = collectFailure(failure) { owner.notifyDeclarationsRefused() }
        }
        failure?.let { throw it }
    }

    internal companion object {
        val EmptyActiveLayoutPass = LayoutPassState().apply { active = true }
    }

    /** Nested updates share one pass. Pending writes can carry over if the pass ends dirty. */
    internal class LayoutPassState {
        var active = false
        var modifierLayoutPass: ModifierLayoutPass? = null
        var dirty = false
        var publicationRefused = false
            private set
        private var refusedOwner: DelegatingNode<*>? = null
        private var written: List<ParentLayoutNode>? = null

        fun refused(owner: DelegatingNode<*>?) {
            refusedOwner = owner
            publicationRefused = true
        }

        fun wasRefused(owner: DelegatingNode<*>): Boolean =
            publicationRefused && (refusedOwner == null || refusedOwner === owner)

        fun clearRefusal() {
            refusedOwner = null
            publicationRefused = false
        }

        fun recordWrite(node: ParentLayoutNode) {
            written = written.orEmpty() + node
        }

        fun takeWrites(): List<ParentLayoutNode>? {
            val nodes = written
            written = null
            return nodes
        }
    }
}

/** A flush can resolve the current declaration before the modifier walk reaches the end. */
internal interface ModifierLayoutPass {
    fun encounter(
        element: SwingModifier.Element,
        record: NodeRecord<*, *>?,
    )

    fun resolve(): OwnDeclaration
}

/** Stages only the declarations reached by the walk, even when a flush interrupts it. */
internal class InitialModifierLayoutPass(
    private val declaration: ParentDeclaration,
    private val incoming: ResolvedParentDeclarations,
    private val ordered: List<ChainEntry>,
) : ModifierLayoutPass {
    private var reached = 0
    private var records: Array<ParentLayoutNodeRecord?>? = null

    override fun encounter(
        element: SwingModifier.Element,
        record: NodeRecord<*, *>?,
    ) {
        val entry = ordered.getOrNull(reached) ?: return
        if (entry.element !== element) return
        if (record is ParentLayoutNodeRecord) {
            val held = records ?: arrayOfNulls<ParentLayoutNodeRecord>(ordered.size).also { records = it }
            held[reached] = record
        }
        reached++
        declaration.markLayoutDirty()
    }

    override fun resolve(): OwnDeclaration {
        val last = declaration.own
        val complete = reached == ordered.size
        if (complete && last === OwnDeclaration.None && declaration.attachedHost == null) {
            return resolveOwnDeclaration(incoming, null, incoming.elements)
        }
        return resolveModifierLayout(
            incoming,
            last,
            complete,
            dataDeclarations = {
                var data: List<ParentDataModifier> = emptyList()
                ordered.fastForEachIn(0 until reached) { entry ->
                    val element = entry.element
                    if (element is ParentDataModifier) data = data.appendDeclaration(element, reached)
                }
                data
            },
        ) { resolved, retainedData, resolvedLayout ->
            resolveOwnDeclaration(resolved, retainedData, resolvedLayout)
        }
    }

    private fun resolveOwnDeclaration(
        resolved: ResolvedParentDeclarations,
        retainedData: OwnDeclaration?,
        resolvedLayout: List<ParentLayoutElement>?,
    ): OwnDeclaration =
        OwnDeclaration.resolve(reached, resolved, retainedData, resolvedLayout) { visit ->
            val held = records
            var index = 0
            ordered.fastForEachIn(0 until reached) { entry ->
                visit(entry.element, held?.get(index), entry.owner)
                index++
            }
        }
}

/** Keeps the old relative order of retained declarations until the walk reaches each one. */
internal class RetainedModifierLayoutPass(
    private val declaration: ParentDeclaration,
    private val incoming: ResolvedParentDeclarations,
    private val ordered: List<ChainEntry>,
) : ModifierLayoutPass {
    private val matched = arrayOfNulls<LayoutPassEntry>(ordered.size)
    private val currentOrder = ArrayList<LayoutPassEntry>(ordered.size)
    private var next = 0

    init {
        val previous = declaration.own
        val retained = arrayOfNulls<LayoutPassEntry>(previous.orderedElements.size)
        ordered.fastForEachIndexed incoming@{ index, entry ->
            val element = entry.element
            previous.orderedElements.fastForEachIndexed match@{ oldIndex, old ->
                if (retained[oldIndex] != null) return@match
                val oldRecord = previous.layoutRecordAt(oldIndex)
                val oldOwner = previous.layoutOwnerAt(oldIndex)
                val matches =
                    if (element.isLayoutNodeElement) {
                        entry.matched != null && entry.matched === oldRecord
                    } else {
                        oldOwner === entry.owner && !old.isLayoutNodeElement && old.matchesLayoutPosition(element)
                    }
                if (matches) {
                    val held = LayoutPassEntry(old, oldRecord, oldOwner)
                    retained[oldIndex] = held
                    matched[index] = held
                    return@incoming
                }
            }
        }
        previous.orderedElements.fastForEachIndexed { index, _ ->
            val entry = retained[index]
            if (entry == null) declaration.markLayoutDirty() else currentOrder.add(entry)
        }
    }

    override fun encounter(
        element: SwingModifier.Element,
        record: NodeRecord<*, *>?,
    ) {
        val entry = ordered.getOrNull(next) ?: return
        if (entry.element !== element) return
        val retained = matched[next]
        if (retained == null || retained !== currentOrder.getOrNull(next) || retained.element != element) {
            declaration.markLayoutDirty()
            if (retained != null) currentOrder.remove(retained)
            currentOrder.add(next, LayoutPassEntry(element, record as? ParentLayoutNodeRecord, entry.owner))
        }
        next++
    }

    override fun resolve(): OwnDeclaration =
        resolveModifierLayout(
            incoming,
            declaration.own,
            next == ordered.size,
            dataDeclarations = { currentOrder.fastMapNotNull { it.element as? ParentDataModifier } },
        ) { resolved, retainedData, resolvedLayout ->
            OwnDeclaration.resolve(currentOrder, resolved, retainedData, resolvedLayout)
        }
}

private inline fun resolveModifierLayout(
    incoming: ResolvedParentDeclarations,
    last: OwnDeclaration,
    complete: Boolean,
    dataDeclarations: () -> List<ParentDataModifier>,
    resolve: (ResolvedParentDeclarations, OwnDeclaration?, List<ParentLayoutElement>?) -> OwnDeclaration,
): OwnDeclaration {
    val data = dataDeclarations()
    val resolvedLayout = incoming.elements.takeIf { complete }
    return if (last.matchesParentData(data) && !data.fastAny { it.parentProtocol !== last.parentProtocol }) {
        resolve(incoming, last, resolvedLayout)
    } else {
        val resolved = if (complete) incoming else resolveParentDeclarations(data)
        resolve(resolved, null, resolvedLayout)
    }
}

/** A retained declaration carries its layout record and delegating owner as its position changes. */
internal class LayoutPassEntry(
    val element: SwingModifier.Element,
    val record: ParentLayoutNodeRecord?,
    val owner: DelegatingNode<*>?,
)

private val SwingModifier.Element.isLayoutNodeElement: Boolean
    get() = this is ParentLayoutNodeElement<*> && this !is ParentDataModifier

private fun SwingModifier.Element.matchesLayoutPosition(incoming: SwingModifier.Element): Boolean =
    if (this is ParentLayoutElement && incoming is ParentLayoutElement) {
        additive == incoming.additive &&
            (if (additive) javaClass === incoming.javaClass else key == incoming.key)
    } else {
        this == incoming
    }

/**
 * What a host accepted of a declaration: the layout elements it receives, and the region it holds the node in, where
 * the node names one.
 */
internal class CheckedPlacement(
    val received: List<ParentLayoutElement>,
    val slot: AcceptedSlot<*>?,
)

/**
 * Refuses incoming [elements] the attached host cannot interpret, unless they [may be left out][mayBeLeftOut].
 * A node awaiting attachment is checked at its destination instead.
 */
internal inline fun ParentDeclaration.checkParentElementsAccepted(
    elements: List<ParentElement>,
    onRefused: (ParentElement) -> Unit,
) {
    val resolvedHost = checkedHost() ?: return
    elements.fastForEach { checkElementAccepted(it, resolvedHost, onRefused) }
}

/** The host an incoming declaration is checked against now, or `null` where it is checked later. */
private fun ParentDeclaration.checkedHost(): Container? =
    attachedHost?.takeUnless { node.awaitingAttachment || node.deactivated }

/** Withdrawal of detached layout nodes preserves folded parent data and group declarations. */
internal sealed interface PlacementDeclaration {
    val own: OwnDeclaration
    val combined: MergedDeclaration

    fun withoutDetachedNodes(): PlacementDeclaration
}

/**
 * What a node's own modifier declares to its parent, with style slots at their positions among the retained
 * parent declarations.
 *
 * @property parentData what the retained parent-data declarations fold to.
 * @property parentProtocol the family of [parentData].
 */
internal class OwnDeclaration private constructor(
    private val mutableDeclarations: List<SwingModifier.Element>,
    val parentData: Any?,
    val parentProtocol: ParentProtocol<*>?,
    /** The layout records and resolution metadata retained by this declaration. */
    private val retainedNodes: List<RetainedLayoutDeclaration> = emptyList(),
    private val directLayoutResolved: Boolean = true,
) : PlacementDeclaration {
    override val own: OwnDeclaration get() = this

    internal val orderedElements: List<SwingModifier.Element> get() = mutableDeclarations
    val directLayoutElementCount: Int

    /** The retained [ParentRequirementElement]s, which only the parent check sees. */
    val requirements: List<ParentRequirementElement>
    val hasChainLayout: Boolean = retainedNodes.fastAny { it.owner != null }

    init {
        var count = 0
        var retainedRequirements: List<ParentRequirementElement> = emptyList()
        mutableDeclarations.fastForEach { declaration ->
            if (declaration is ParentLayoutElement && declaration !is ParentDataModifier) count++
            if (declaration is ParentRequirementElement) {
                retainedRequirements = retainedRequirements.appendDeclaration(declaration, mutableDeclarations.size)
            }
        }
        directLayoutElementCount = count
        requirements = retainedRequirements
    }

    internal fun matchesParentData(data: List<ParentDataModifier>): Boolean =
        run {
            var index = 0
            mutableDeclarations.fastAll { declaration ->
                if (declaration is ParentDataModifier) {
                    val incoming = data.getOrNull(index++)
                    incoming === declaration || incoming == declaration
                } else {
                    true
                }
            } && index == data.size
        }

    /** This declaration as a node in no group declares it. */
    private var alone: MergedDeclaration? = null

    private val declaresParent: Boolean
        get() = parentProtocol != null || parentData != null

    override val combined: MergedDeclaration
        get() {
            if (!declaresParent && directLayoutElementCount == 0 && requirements.isEmpty()) {
                return MergedDeclaration.None
            }
            return alone ?: MergedDeclaration(emptyList(), parentData, parentProtocol, this).also { alone = it }
        }

    /** Whether the incoming parent data and the order of the declarations match. */
    fun matches(
        ordered: List<ChainEntry>,
        resolved: ResolvedParentDeclarations,
    ): Boolean {
        if (parentProtocol !== resolved.parentProtocol || ordered.size != mutableDeclarations.size) return false
        var index = 0
        return ordered.fastAll { entry ->
            val retained = retainedAt(index)
            val sameRecord = !entry.element.isLayoutNodeElement || entry.matched === retained?.record
            entry.element == mutableDeclarations[index++] && entry.owner === retained?.owner && sameRecord
        }
    }

    /** The layout record held at a declaration position, if it carries one. */
    fun layoutRecordAt(index: Int): ParentLayoutNodeRecord? = retainedAt(index)?.record

    fun layoutOwnerAt(index: Int): DelegatingNode<*>? = retainedAt(index)?.owner

    private fun retainedAt(index: Int): RetainedLayoutDeclaration? = retainedNodes.fastFirstOrNull { it.index == index }

    /** Whether an in-place update preserves the layout declaration's resolution. */
    fun canWriteInPlace(
        record: ParentLayoutNodeRecord,
        element: ParentLayoutNodeElement<*>,
    ): Boolean = retainedNodes.any { it.record === record && it.matches(element) }

    /** Refreshes declarations whose resolution stays the same. */
    fun refreshNodeElements() {
        if (retainedNodes.isEmpty()) return
        check(mutableDeclarations is MutableList)
        retainedNodes.fastForEach {
            val record = it.record
            if (record?.isAttached == true) mutableDeclarations[it.index] = record.element
        }
    }

    /** Removes detached layout nodes and their declarations, keeping the folded parent data. */
    override fun withoutDetachedNodes(): OwnDeclaration {
        val detachedRetained = retainedNodes.fastAny { !it.isAttached }
        if (!detachedRetained && !mutableDeclarations.fastAny { it.isDetachedLayoutNode() }) return this
        var retained: List<SwingModifier.Element> = emptyList()
        var keptNodes: List<RetainedLayoutDeclaration> = emptyList()
        var next = 0
        mutableDeclarations.fastForEachIndexed { index, declaration ->
            val retainedNode = retainedNodes.getOrNull(next)?.takeIf { it.index == index }
            if (retainedNode != null) next++
            if (retainedNode?.isAttached != false && !declaration.isDetachedLayoutNode()) {
                retainedNode?.let {
                    keptNodes = keptNodes.appendDeclaration(it.atIndex(retained.size), retainedNodes.size)
                }
                retained = retained.appendDeclaration(declaration, mutableDeclarations.size)
            }
        }
        return OwnDeclaration(retained, parentData, parentProtocol, keptNodes, directLayoutResolved)
    }

    /** Visits the layout values currently supplied to the parent. */
    inline fun forEachLayout(visit: (ParentLayoutElement, ParentLayoutElement) -> Unit) {
        var next = 0
        mutableDeclarations.fastForEachIndexed { index, declaration ->
            if (declaration is ParentLayoutElement && declaration !is ParentDataModifier) {
                val retained = retainedNodes.getOrNull(next)?.takeIf { it.index == index }
                if (retained != null) next++
                visit(declaration, retained?.record?.node ?: declaration)
            }
        }
    }

    val hasResolvedDirectLayout: Boolean get() = directLayoutResolved && !hasChainLayout

    val canDeferDirectLayout: Boolean get() = directLayoutElementCount != 0 && retainedNodes.isEmpty()

    fun directLayout(): List<ParentLayoutElement> =
        when {
            directLayoutElementCount == 0 -> {
                emptyList()
            }

            else -> {
                val elements = ArrayList<ParentLayoutElement>(directLayoutElementCount)
                forEachLayout { _, value -> elements.add(value) }
                elements
            }
        }

    /**
     * This declaration with [groups], the declarations of the groups the node is composed in, outermost first, ahead of
     * it. Refuses parent data of two layout families.
     */
    fun mergedWith(groups: List<ParentElement>): PlacementDeclaration {
        if (groups.isEmpty()) return this
        val declarations = mutableDeclarations.filterIsInstance<ParentElement>()
        val resolved = resolveParentDeclarations(groups + declarations)
        val ownCount = retainedParentDeclarations(declarations).size
        val fromGroups = resolved.declarations.subList(0, resolved.declarations.size - ownCount)
        return MergedDeclaration(
            buildList {
                fromGroups.fastForEach { if (it is ParentLayoutElement && it !is ParentDataModifier) add(it) }
            },
            resolved.parentData,
            resolved.parentProtocol,
            this,
        )
    }

    companion object {
        fun resolve(
            resolved: ResolvedParentDeclarations,
            ordered: List<SwingModifier.Element>,
            records: List<NodeRecord<*, *>?>,
        ): OwnDeclaration {
            var next = 0
            return resolve(
                ordered.fastMap { element ->
                    val record =
                        if (element.isLayoutNodeElement) records.getOrNull(next++) as? ParentLayoutNodeRecord else null
                    LayoutPassEntry(element, record, null)
                },
                resolved,
                null,
                resolved.elements,
            )
        }

        /** Keeps layout nodes only after the walk reaches their attached records. */
        fun resolve(
            ordered: List<LayoutPassEntry>,
            resolved: ResolvedParentDeclarations,
            retainedData: OwnDeclaration?,
            resolvedLayout: List<ParentLayoutElement>?,
        ): OwnDeclaration =
            resolve(ordered.size, resolved, retainedData, resolvedLayout) { visit ->
                ordered.fastForEach { visit(it.element, it.record, it.owner) }
            }

        inline fun resolve(
            size: Int,
            resolved: ResolvedParentDeclarations,
            retainedData: OwnDeclaration?,
            resolvedLayout: List<ParentLayoutElement>?,
            forEachEntry: ((SwingModifier.Element, ParentLayoutNodeRecord?, DelegatingNode<*>?) -> Unit) -> Unit,
        ): OwnDeclaration {
            if (size == 0) return None
            val declarations = ArrayList<SwingModifier.Element>(size)
            var retained: List<RetainedLayoutDeclaration> = emptyList()
            var layoutIndex = 0
            var directLayoutResolved = resolvedLayout != null
            forEachEntry { incoming, record, owner ->
                val attached = record?.let { it.isStanding && it.isAttached } == true
                if (incoming.isLayoutNodeElement && !attached) {
                    return@forEachEntry
                }
                if (record != null || owner != null) {
                    retained =
                        retained.appendDeclaration(
                            RetainedLayoutDeclaration(
                                declarations.size,
                                incoming as ParentLayoutElement,
                                record,
                                owner,
                            ),
                            size,
                        )
                }
                val element = record?.element ?: incoming
                if (element is ParentLayoutElement && element !is ParentDataModifier && directLayoutResolved) {
                    directLayoutResolved = element === resolvedLayout?.getOrNull(layoutIndex++)
                }
                declarations.add(element)
            }
            val parentData = if (retainedData == null) resolved.parentData else retainedData.parentData
            val parentProtocol = if (retainedData == null) resolved.parentProtocol else retainedData.parentProtocol
            return OwnDeclaration(declarations, parentData, parentProtocol, retained, directLayoutResolved)
        }

        /** What a node whose modifier has declared nothing to its parent declares. */
        val None = OwnDeclaration(emptyList(), null, null)
    }
}

private fun <T> List<T>.appendDeclaration(
    element: T,
    capacity: Int,
): List<T> {
    val declarations = this as? ArrayList<T> ?: ArrayList(capacity)
    declarations.add(element)
    return declarations
}

/** The owner and resolution metadata of a retained layout declaration. */
internal class RetainedLayoutDeclaration(
    val index: Int,
    private val element: ParentLayoutElement,
    val record: ParentLayoutNodeRecord?,
    val owner: DelegatingNode<*>?,
) {
    val isAttached: Boolean get() = record?.isAttached != false && owner?.isAttached != false

    fun atIndex(index: Int): RetainedLayoutDeclaration = RetainedLayoutDeclaration(index, element, record, owner)

    fun matches(next: ParentLayoutNodeElement<*>): Boolean =
        next.key == element.key && next.additive == element.additive &&
            next.parentProtocol === element.parentProtocol && next.inheritable == element.inheritable
}

/**
 * A node's own declaration with the declarations of the groups it is composed in ahead of it.
 *
 * @property groupElements the groups' retained non-data layout declarations, outermost first, without those a
 *   declaration of the node's own replaces.
 * @property parentData the groups' and the node's parent data, folded together.
 * @property parentProtocol the family of [parentData].
 * @param own the node's own declaration.
 */
internal class MergedDeclaration(
    val groupElements: List<ParentLayoutElement>,
    val parentData: Any?,
    val parentProtocol: ParentProtocol<*>?,
    override val own: OwnDeclaration,
) : PlacementDeclaration {
    override val combined: MergedDeclaration get() = this

    private val layoutValues: List<LayoutValue>
    private var modifierElements: List<ParentLayoutElement>?

    init {
        val directLayout = groupElements.isEmpty() && own.hasResolvedDirectLayout
        layoutValues = if (directLayout) emptyList() else collectLayout()
        modifierElements =
            when {
                directLayout && own.canDeferDirectLayout -> null
                directLayout -> own.directLayout()
                own.hasChainLayout -> layoutValues.fastMap { it.value }
                else -> retainedLayout()
            }
    }

    private fun collectLayout(): List<LayoutValue> {
        val size = groupElements.size + own.directLayoutElementCount
        if (size == 0) return emptyList()

        val declarations = ArrayList<LayoutValue>(size)
        groupElements.fastForEach { declarations.add(LayoutValue(it, it)) }
        own.forEachLayout { element, value -> declarations.add(LayoutValue(element, value)) }
        return declarations
    }

    private fun retainedLayout(): List<ParentLayoutElement> {
        val retained = retainedParentDeclarations(layoutValues) { it.element }
        return retained.fastMap { it.value }
    }

    /** The layout values retained by key in group and modifier declaration order. */
    fun layoutElements(): List<ParentLayoutElement> {
        if (own.hasChainLayout) return retainedLayout()
        return modifierElements ?: own.directLayout().also { modifierElements = it }
    }

    /**
     * Refuses parent data, layout elements or a slot that [host] cannot interpret.
     *
     * @param host the container receiving this declaration.
     * @param slot the slot declared alongside the merged parent declaration, or `null` for indexed placement.
     * @param onRefused receives an incompatible layout element before the placement failure surfaces.
     * @return the retained layout elements and the region [slot] names as [host] holds it.
     */
    inline fun checkedUnder(
        host: Container,
        slot: DeclaredSlot<*>?,
        onRefused: (ParentLayoutElement) -> Unit = {},
    ): CheckedPlacement {
        val received = layoutElements()
        val layoutHost = host.childHost
        parentProtocol?.let { protocol ->
            checkNotNull(protocol.acceptedHost(layoutHost)) {
                wrongParentHost(layoutHost, ParentDataProtocolElement(protocol))
            }
        }
        received.fastForEach { checkElementAccepted(it, layoutHost, onRefused) }
        own.requirements.fastForEach { checkElementAccepted(it, layoutHost) {} }
        val region =
            slot?.let {
                checkNotNull(it.accept(host)) { wrongParentHost(host, SlotParentElement(it.parentProtocol, it.name)) }
            }
        return CheckedPlacement(received, region)
    }

    fun layoutOwnerOf(value: ParentLayoutElement): DelegatingNode<*>? {
        var match = -1
        if (!groupElements.fastAny { it === value }) {
            own.orderedElements.fastForEachIndexed { index, element ->
                if (element === value || own.layoutRecordAt(index)?.nodeOrNull === value) {
                    if (value.additive && match >= 0 && own.layoutOwnerAt(index) !== own.layoutOwnerAt(match)) {
                        return null
                    }
                    match = index
                }
            }
        }
        return own.layoutOwnerAt(match)
    }

    fun singleLayoutOwner(received: List<ParentLayoutElement>): DelegatingNode<*>? {
        val owner = received.firstOrNull()?.let(::layoutOwnerOf) ?: return null
        return owner.takeIf { received.fastAll { element -> layoutOwnerOf(element) === owner } }
    }

    /** A layout manager receives the entire declaration, which can span several owners. */
    fun refusedLayoutOwner(
        previous: MergedDeclaration,
        before: List<ParentLayoutElement>,
        received: List<ParentLayoutElement>,
        written: List<ParentLayoutNode>,
    ): DelegatingNode<*>? {
        if (parentData != previous.parentData || parentProtocol !== previous.parentProtocol) return null
        val inserted = received.filter { element -> element !in before || written.fastAny { it === element } }
        val removed = before.filter { it !in received }
        val onlyListShapeChanged = inserted.isEmpty() && removed.isEmpty() && before != received
        val changed = if (onlyListShapeChanged) received else inserted
        val withdrawn = if (onlyListShapeChanged) before else removed
        val owner = singleLayoutOwner(changed) ?: previous.singleLayoutOwner(withdrawn)
        return owner?.takeIf {
            changed.fastAll { element -> layoutOwnerOf(element) === owner } &&
                withdrawn.fastAll { element -> previous.layoutOwnerOf(element) === owner }
        }
    }

    /** This declaration with only attached layout nodes. */
    override fun withoutDetachedNodes(): MergedDeclaration {
        val attached = own.withoutDetachedNodes()
        return if (attached === own) this else MergedDeclaration(groupElements, parentData, parentProtocol, attached)
    }

    companion object {
        val None = MergedDeclaration(emptyList(), null, null, OwnDeclaration.None)
    }
}

private class LayoutValue(
    val element: ParentLayoutElement,
    val value: ParentLayoutElement,
)

/**
 * The [parentLayoutElements][ParentDeclaration.parentLayoutElements] [host] receives: all but each
 * [inheritable][ParentLayoutElement.inheritable] one whose protocol refuses [host]. The stored list itself where
 * none is left out.
 *
 * @param host the container the elements are filtered for.
 * @param elements the layout declaration to filter for [host], defaulting to the retained declaration.
 */
internal fun ParentDeclaration.layoutElementsUnder(
    host: Container,
    elements: List<ParentLayoutElement> = parentLayoutElements,
): List<ParentLayoutElement> {
    if (elements.fastFirstOrNull { it.isLeftOutUnder(host) } == null) return elements
    return elements.filterNot { it.isLeftOutUnder(host) }.ifEmpty { emptyList() }
}

/** Whether this element is a layout node that is not attached. */
private val ParentLayoutElement.isDetachedNode: Boolean
    get() = this is ParentLayoutNode && !isAttached

private fun SwingModifier.Element.isDetachedLayoutNode(): Boolean =
    when (this) {
        is ParentLayoutNode -> this !is ParentDataModifier && isDetachedNode
        else -> false
    }

/** Whether this element [may be left out][mayBeLeftOut] and [host]'s protocol refuses it. */
internal fun ParentLayoutElement.isLeftOutUnder(host: Container): Boolean =
    mayBeLeftOut && !parentProtocol.accepts(host)

/** Represents folded parent data for the shared acceptance pass. */
internal class ParentDataProtocolElement(
    override val parentProtocol: ParentProtocol<*>,
) : ParentLayoutElement {
    override val name: String get() = "parentData"

    override val declaredValues: Map<String, Any?> get() = mapOf("protocol" to parentProtocol)
}

/** Represents a recorded slot for the shared acceptance pass. */
internal class SlotParentElement(
    override val parentProtocol: ParentProtocol<*>,
    val slotName: String,
) : ParentSlotElement {
    override val name: String get() = "slot"

    override val declaredValues: Map<String, Any?> get() = mapOf("region" to slotName)
}

/** Explains why [element] cannot declare data to [host]. */
private fun wrongParentHost(
    host: Container,
    element: ParentElement,
): String {
    if (element is ParentRequirementElement) {
        return "${element.name} can be declared only on ${element.parentProtocol.description}, " +
            "but the actual host is ${host.declaredName}."
    }
    val slotName =
        when (element) {
            is SlotElement<*> -> element.regionName
            is SlotParentElement -> element.slotName
            else -> null
        }
    val namePrefix = if (slotName != null) "$slotName " else ""
    val description = element.parentProtocol.description
    val hostName = element.parentProtocol.hostType.simpleName
    val slotGuidance = if (slotName != null) " Declare it on a direct child of a $hostName." else ""
    return "$namePrefix$description can be declared only under a compatible parent, but the actual host is " +
        host.declaredName + "." + slotGuidance
}

private inline fun <E : ParentElement> checkElementAccepted(
    element: E,
    resolvedHost: Container,
    onRefused: (E) -> Unit,
) {
    val mayBeLeftOut = element is ParentLayoutElement && element.mayBeLeftOut
    check(mayBeLeftOut || element.parentProtocol.accepts(resolvedHost)) {
        onRefused(element)
        wrongParentHost(resolvedHost, element)
    }
}

/** The component's installed host and the layout declaration that host last received. */
private class LayoutPublication(
    private val node: SwingNodeHolder<*>,
) {
    var host: Container? = null
        private set

    private var parentData: Any? = null
    private var parentProtocol: ParentProtocol<*>? = null

    /** The layout elements the host last received. */
    private var elements: List<ParentLayoutElement> = emptyList()

    /** Registers the initial measuring declaration after Swing has added the component. */
    fun attach(
        host: Container,
        parentData: Any?,
        parentProtocol: ParentProtocol<*>?,
        elements: List<ParentLayoutElement>,
    ) {
        this.host = host
        val manager = host.layout
        if (manager is MeasurementLayoutManager) {
            manager.declareComponentLayout(node.component, parentData, elements)
            this.elements = elements
        } else {
            this.elements = emptyList()
        }
        this.parentData = parentData
        this.parentProtocol = parentProtocol
    }

    /** Publishes a checked declaration while retaining the component's position. */
    inline fun publish(
        declaration: MergedDeclaration,
        elements: List<ParentLayoutElement>,
        force: Boolean,
        revalidateForced: Boolean = force,
        onRefused: () -> Unit = {},
    ) {
        val component = node.component
        val parent = component.parent?.takeIf { it === host && node.attachedToHost }
        val manager = parent?.layout
        val measuring = manager as? MeasurementLayoutManager
        val parentData = declaration.parentData
        val parentProtocol = declaration.parentProtocol
        val dataChanged = parentData != this.parentData || parentProtocol !== this.parentProtocol
        val unchanged = !force && !dataChanged && (measuring == null || elements == this.elements)
        if (parent != null && manager != null && !unchanged) {
            val revalidates = revalidateForced || dataChanged || elements != this.elements
            this.elements =
                if (measuring != null) {
                    disposingOnFailure(onRefused) {
                        measuring.declareComponentLayout(component, parentData, elements)
                    }
                    elements
                } else {
                    manager.removeLayoutComponent(component)
                    if (manager is LayoutManager2) {
                        manager.addLayoutComponent(component, parentData)
                    } else {
                        manager.addLayoutComponent(parentData as? String, component)
                    }
                    emptyList()
                }
            this.parentData = parentData
            this.parentProtocol = parentProtocol
            if (revalidates) parent.revalidate()
        }
    }

    /** Removes only detached nodes from the last publication and returns the affected measuring parent. */
    fun withdrawDetachedNodes(): Container? {
        val parent = node.component.parent?.takeIf { it === host }
        val manager = parent?.layout as? MeasurementLayoutManager
        if (manager == null || elements.fastFirstOrNull { it.isDetachedNode } == null) return null
        val retained = elements.filterNot { it.isDetachedNode }
        manager.declareComponentLayout(node.component, parentData, retained)
        elements = retained
        return parent
    }
}

internal fun SwingNodeHolder<*>.discardRefusedDeclarations(refusedOwner: DelegatingNode<*>? = null) {
    owner?.updateBatch?.changedGroups?.discardCompletions(this)
    modifierState?.records?.fastForEach { record ->
        val delegator = record.nodeOrNull?.delegatingNode
        if (delegator?.declarations?.hasStagedWork == true) delegator.declarations.discard()
    }
    if (refusedOwner?.isAttached == true) refusedOwner.notifyDeclarationsRefused()
}

private object DeclarationRefusal {
    fun discardLayoutChanges(
        previous: OwnDeclaration,
        incoming: OwnDeclaration,
        retained: OwnDeclaration,
        written: List<ParentLayoutNode>,
    ): MutableSet<DelegatingNode<*>> {
        val before = previous.layoutByOwner()
        val after = incoming.layoutByOwner()
        val retainedByOwner = if (retained === previous) before else retained.layoutByOwner()
        val layoutOwners = identitySet<DelegatingNode<*>>()
        layoutOwners.addAll(before.keys)
        layoutOwners.addAll(after.keys)
        val changedOwners = identitySet<DelegatingNode<*>>()
        layoutOwners.toList().fastForEach { owner ->
            if (owner.isAttached && before[owner] != after[owner]) {
                val declarations = owner.declarations
                val applied = declarations.applied
                val layout = retainedByOwner[owner]
                val restored = if (layout == null) applied.withoutLayout() else applied.replaceLayout(layout, false)
                declarations.accept(restored, if (restored.hasEffectiveElements) applied.demand else emptyList())
                changedOwners.add(owner)
            }
        }
        incoming.orderedElements.fastForEachIndexed { index, _ ->
            val record = incoming.layoutRecordAt(index) ?: return@fastForEachIndexed
            val owner = incoming.layoutOwnerAt(index)
            if ((owner != null && owner in changedOwners) || written.fastAny { it === record.nodeOrNull }) {
                record.needsUpdate = true
                if (owner?.isAttached == true) changedOwners.add(owner)
            }
        }
        return changedOwners
    }

    private fun OwnDeclaration.layoutByOwner(): Map<DelegatingNode<*>, List<ParentLayoutElement>> {
        val owners = IdentityHashMap<DelegatingNode<*>, MutableList<ParentLayoutElement>>()
        orderedElements.fastForEachIndexed { index, element ->
            val owner = layoutOwnerAt(index) ?: return@fastForEachIndexed
            owners.getOrPut(owner, ::ArrayList).add(element as ParentLayoutElement)
        }
        return owners
    }
}
