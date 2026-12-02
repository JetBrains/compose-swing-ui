// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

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
import org.jetbrains.compose.swing.layout.requireInheritableIsNotAdditive
import org.jetbrains.compose.swing.modifier.CurrentEntries
import org.jetbrains.compose.swing.modifier.ModifierChanges
import org.jetbrains.compose.swing.modifier.ResolvedParentDeclarations
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.SwingModifierState
import org.jetbrains.compose.swing.modifier.isLayoutSource
import org.jetbrains.compose.swing.modifier.layout.SlotElement
import org.jetbrains.compose.swing.modifier.matchModifierNodes
import org.jetbrains.compose.swing.modifier.resolveParentDeclarations
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component
import java.awt.Container
import java.awt.LayoutManager2

/**
 * What one node declares to the layout manager of the parent that holds it.
 *
 * The folded [parentData] and [parentLayoutElements] are one declaration: a capable parent receives
 * both together, while a conventional Swing parent receives the parent data through its ordinary
 * `LayoutManager2` protocol.
 *
 * The node's own modifier declares part of it. The [VirtualSwingNode]s the node is composed in, up to its host,
 * declare more, outermost first and ahead of the node's own. The host checks exactly what it receives. Under a group
 * whose declaration changed in the update in flight, the node checks and publishes only in [GroupDeclarationEffect];
 * until then only a withdrawal of its detached layout nodes reaches the host.
 *
 * Used on the event dispatch thread.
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

    /** [own] merged with its virtual ancestors at the most recent check. */
    private var merged: MergedDeclaration = own.mergedWith(emptyList())

    /** What the node's delegates declare beside its modifier's own declarations, or `null` without delegating nodes. */
    private var delegatedLayout: DelegatedLayout? = null

    /** The host the applier attached the component to. */
    internal val attachedHost: Container? get() = publication.host

    /** The declarations of the groups the node is composed in now. */
    private val groups: List<ParentElement> get() = node.parent?.childGroupDeclarations.orEmpty()

    /** The current declaration before installation, or the checked one while installed. */
    private val placementDeclaration: MergedDeclaration
        get() = if (node.awaitingAttachment || node.installation == null) own.mergedWithGroups() else merged

    /** The data the retained parent-data declarations fold to, or `null` for indexed placement. */
    val parentData: Any? get() = placementDeclaration.parentData

    /** The family that produced [parentData], or `null` without a parent-data declaration. */
    val parentProtocol: ParentProtocol<*>? get() = placementDeclaration.parentProtocol

    /**
     * The declarations that a measuring parent interprets after parent-data declarations have folded: those of the
     * enclosing groups, then the node's own in modifier declaration order, with each
     * [ParentLayoutNodeElement] among them replaced by its node. A delegate's declaration replaces one of its key
     * that precedes it. Empty where none is declared. Kept whole under any parent;
     * [layoutElementsUnder] leaves out what a parent refuses.
     */
    val parentLayoutElements: List<ParentLayoutElement>
        get() = placementDeclaration.elements

    /**
     * Checks the node's own declaration, merged with the groups it is composed in now, against the host, then takes it
     * and publishes it where the host would receive another than it last did or a node it reads was updated. After a
     * failed node update, only the remaining attached nodes are included. Conventional Swing parents receive parent
     * data through `LayoutManager2` when that data changes. Under a group whose declaration changed in the update in
     * flight, the node takes it and only withdraws its detached layout nodes: the check and
     * the publication follow in [GroupDeclarationEffect].
     *
     * @param resolved the node's retained parent declarations and folded parent data.
     * @param parentLayoutElements the node's layout declarations or their attached layout nodes.
     * @param layoutChange the changes to the modifier's layout nodes in this update.
     * @param declared the state holding the modifier's declarations and their nodes, or `null` where the caller reads
     *   no delegating nodes.
     * @param modifier the modifier the declarations were collected from.
     */
    fun applyComponentLayout(
        resolved: ResolvedParentDeclarations,
        parentLayoutElements: List<ParentLayoutElement>,
        layoutChange: ModifierChanges = ModifierChanges.None,
        declared: SwingModifierState? = null,
        modifier: SwingModifier = SwingModifier,
    ) {
        val hadDelegates = delegatedLayout != null
        delegatedLayout = declared?.let { DelegatedLayout.collect(modifier, it) }
        val readsDelegates = hadDelegates || delegatedLayout != null
        val unchanged =
            !layoutChange.nodesAddedOrRemoved && !layoutChange.parentLayoutUpdated && !readsDelegates
        if (unchanged && own.isApplied(resolved, parentLayoutElements)) return
        val incoming =
            OwnDeclaration.resolve(
                resolved,
                parentLayoutElements,
                node.modifierState,
            )
        if (node.awaitsGroupEffect) {
            own = incoming
            withdrawLayoutNodes()?.revalidate()
            return
        }
        val parent = measuringParent?.takeUnless { node.awaitingAttachment }
        val received = parent?.let { layoutElementsUnder(it) }
        val next = checkedMerge(incoming)
        val parentDataChanged = next.parentData != merged.parentData || next.parentProtocol !== merged.parentProtocol
        own = incoming
        merged = next
        // Adding or removing a node changes the list; updating a node preserves its identity.
        val listChanged =
            parent != null && (layoutChange.parentLayoutUpdated || layoutElementsUnder(parent) != received)
        if (parentDataChanged || listChanged) publication.publish(parentData, this.parentLayoutElements)
    }

    /**
     * [incoming] merged with the groups the node is composed in now, checked against [host] where one is given.
     *
     * @param incoming the node's own declaration.
     * @param host the container receiving the declaration, or `null` to check nothing.
     */
    private fun checkedMerge(
        incoming: OwnDeclaration,
        host: Container? = publication.host?.takeIf { node.attachedToHost },
    ): MergedDeclaration {
        val next = incoming.mergedWithGroups()
        host?.let { parent ->
            val checked = checkedElements(next, parent)
            if (delegatedLayout != null) node.checkLayoutElementsUnder(parent, checked.received)
        }
        return next
    }

    /** Checks [next] against [host], and returns what [host] accepted of it: its layout elements and the region. */
    private fun checkedElements(
        next: MergedDeclaration,
        host: Container,
    ): CheckedPlacement {
        val received = next.elements
        return CheckedPlacement(received, next.checkAcceptedBy(host, node.declaredSlot, received))
    }

    /** Withdraws detached nodes without merging declarations; returns the parent whose declaration changed. */
    fun withdrawLayoutNodes(): Container? {
        if (own.layoutElements.fastFirstOrNull { it.isDetachedNode } != null) own = own.withoutDetachedNodes()
        merged = merged.withoutDetachedNodes()
        return publication.withdrawDetachedNodes()
    }

    /** This declaration with the groups the node is composed in now, or the delegates' where it reads one. */
    private fun OwnDeclaration.mergedWithGroups(): MergedDeclaration =
        delegatedLayout?.resolve(groups) ?: mergedWith(groups)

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
        merged = own.mergedWithGroups()
        publication.attach(host, parentData, layoutElementsUnder(host, received))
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
        val checked = checkedElements(own.mergedWithGroups(), host)
        node.checkLayoutElementsUnder(host, checked.received)
        return checked
    }

    /**
     * Re-applies this component's layout declaration without changing its place among siblings, merged with the
     * groups it is composed in now and checked against the host. A node awaiting attachment declares nothing, and one
     * that waits for [GroupDeclarationEffect] only withdraws its detached layout nodes.
     */
    fun reapply() {
        if (!node.attachedToHost) return
        if (node.awaitsGroupEffect) {
            withdrawLayoutNodes()?.revalidate()
            return
        }
        val next = own.mergedWithGroups()
        val checked = publication.host?.let { checkedElements(next, it) }
        merged = next
        publication.publish(parentData, checked?.received ?: parentLayoutElements)
    }

    /** What the node's delegates declared, which an update of its modifier reads and publishes once at its end. */
    internal val delegated: DelegatedLayoutSettling get() = DelegatedLayoutSettling(this)

    /** The declaration the node's delegates contribute, read at the end of an update of its modifier. */
    @JvmInline
    internal value class DelegatedLayoutSettling(
        private val declaration: ParentDeclaration,
    ) {
        /** Forgets what the node's delegates declared. */
        fun clear() {
            declaration.delegatedLayout = null
        }

        /**
         * Ends an update of the node's modifier: reads what the live delegates declare and publishes it once where the
         * parent would receive another declaration than it last did. The snapshot of the delegates' layout is kept
         * only while a delegate declares layout. It is read from the current records while an update has not finished,
         * since the state then holds no declaration.
         */
        fun settle() {
            with(declaration) {
                val state = node.modifierState ?: return
                val declares = DelegatedLayout.declaresLayout(state)
                if (!declares && delegatedLayout == null) return
                if (delegatedLayout == null) delegatedLayout = DelegatedLayout.collect(state)
                if (!declares) delegatedLayout = null
                publish()
            }
        }

        /**
         * Tells the parent that [written], a delegate the node already declared, was updated in place, where the
         * parent reads it: the declaration is published again with the same nodes. A node awaiting its group's
         * declaration publishes with it.
         */
        fun updated(written: ParentLayoutNode) {
            with(declaration) {
                if (!parentReads(written) || !node.attachedToHost || node.awaitsGroupEffect) return
                publication.publish(parentData, parentLayoutElements)
            }
        }

        /** Publishes the declaration unless this update is the diff of the node's modifier, which publishes itself. */
        private fun publish() {
            with(declaration) {
                val skipped = !node.attachedToHost || node.owner?.updateBatch?.diffingState === node.modifierState
                if (skipped) return
                if (node.awaitsGroupEffect) {
                    withdrawLayoutNodes()?.revalidate()
                } else {
                    publishIfChanged(own.mergedWithGroups())
                }
            }
        }

        private fun publishIfChanged(next: MergedDeclaration) {
            with(declaration) {
                val host = publication.host
                val unchanged =
                    next.parentData == merged.parentData &&
                        next.parentProtocol === merged.parentProtocol &&
                        (
                            host == null ||
                                layoutElementsUnder(host, next.elements) == layoutElementsUnder(host, merged.elements)
                        )
                if (!unchanged) {
                    val checked = host?.let { checkedElements(next, it) }
                    if (host != null && checked != null) node.checkLayoutElementsUnder(host, checked.received)
                    merged = next
                    publication.publish(parentData, checked?.received ?: parentLayoutElements)
                }
            }
        }
    }

    /** The measuring parent the component is still attached to, or `null` without one. */
    internal val measuringParent: Container?
        get() = publication.host?.takeIf { component.parent === it && it.layout is MeasurementLayoutManager }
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
 * Whether the measuring parent reads [written] and the updated node requests automatic invalidation.
 *
 * @param written the layout node updated by the modifier.
 */
internal fun ParentDeclaration.parentReads(written: ParentLayoutNode): Boolean =
    written.shouldAutoInvalidate && measuringParent?.let { !written.isLeftOutUnder(it) } == true

/**
 * Refuses incoming [elements] the attached host cannot interpret, unless they [may be left out][mayBeLeftOut].
 * A node awaiting attachment is checked at its destination instead.
 */
internal fun ParentDeclaration.checkParentElementsAccepted(elements: List<ParentElement>) {
    val resolvedHost = checkedHost() ?: return
    elements.fastForEach { checkElementAccepted(it, resolvedHost) }
}

/** The host an incoming declaration is checked against now, or `null` where it is checked later. */
private fun ParentDeclaration.checkedHost(): Container? =
    attachedHost?.takeUnless { node.awaitingAttachment || node.deactivated }

/**
 * What a node's own modifier declares to its parent.
 *
 * @property declarations the parent declarations the modifier retains after key resolution.
 * @property parentData what the retained parent-data declarations fold to.
 * @property parentProtocol the family of [parentData].
 * @property layoutElements the non-data layout declarations, with each [ParentLayoutNodeElement] replaced by its
 *   node.
 */
internal class OwnDeclaration private constructor(
    val declarations: List<ParentElement>,
    val parentData: Any?,
    val parentProtocol: ParentProtocol<*>?,
    val layoutElements: List<ParentLayoutElement>,
    /** The layout records and resolution metadata retained by this declaration. */
    private val retainedNodes: List<RetainedLayoutDeclaration> = emptyList(),
) {
    /** The retained [ParentRequirementElement]s, which only the parent check sees. */
    private val requirements: List<ParentRequirementElement> = declarations.filterIsInstance<ParentRequirementElement>()

    /** This declaration as a node in no group declares it. */
    private var alone: MergedDeclaration? = null

    /**
     * Whether the retained declarations and resolved layout elements match the applied modifier.
     *
     * @param resolved the incoming retained declarations and folded parent data.
     * @param parentLayoutElements the incoming layout declarations or their attached layout nodes.
     */
    fun isApplied(
        resolved: ResolvedParentDeclarations,
        parentLayoutElements: List<ParentLayoutElement>,
    ): Boolean =
        retainedNodes.all { it.isCurrent() } &&
            resolved.parentData == parentData && resolved.parentProtocol === parentProtocol &&
            resolved.declarations == declarations && standsAs(parentLayoutElements)

    /** Whether each of [incoming] equals the layout element applied at its place, or is a node element there. */
    private fun standsAs(incoming: List<ParentLayoutElement>): Boolean {
        var stands = incoming.size == layoutElements.size
        var index = 0
        while (stands && index < incoming.size) {
            val element = incoming[index]
            val standing = layoutElements[index]
            stands = if (element is ParentLayoutNodeElement<*>) standing is ParentLayoutNode else element == standing
            index++
        }
        return stands
    }

    /** Removes detached layout nodes and their declarations, keeping the folded parent data. */
    fun withoutDetachedNodes(): OwnDeclaration {
        val retained = ArrayList<ParentElement>(declarations.size)
        val elements = ArrayList<ParentLayoutElement>(layoutElements.size)
        val records = retainedNodes.associateBy { it.index }
        val keptNodes = ArrayList<RetainedLayoutDeclaration>(retainedNodes.size)
        var index = 0
        declarations.fastForEachIndexed { declarationIndex, declaration ->
            if (declaration is ParentLayoutElement && declaration !is ParentDataModifier) {
                val element = layoutElements[index++]
                if (!element.isDetachedNode) {
                    records[declarationIndex]?.let { keptNodes.add(it.atIndex(retained.size)) }
                    retained.add(declaration)
                    elements.add(element)
                }
            } else {
                retained.add(declaration)
            }
        }
        return OwnDeclaration(retained, parentData, parentProtocol, elements, keptNodes)
    }

    /**
     * This declaration with [groups], the declarations of the groups the node is composed in, outermost first, ahead of
     * it. Refuses parent data of two layout families.
     */
    fun mergedWith(groups: List<ParentElement>): MergedDeclaration {
        if (groups.isEmpty()) {
            return alone ?: MergedDeclaration(
                emptyList(),
                parentData,
                parentProtocol,
                layoutElements,
                requirements,
            ).also {
                alone = it
            }
        }
        val resolved = resolveParentDeclarations(groups + declarations)
        // The node's own declarations are retained already and come last, so resolution keeps them whole at the end.
        val fromGroups = resolved.declarations.subList(0, resolved.declarations.size - declarations.size)
        return MergedDeclaration(
            buildList {
                fromGroups.fastForEach { if (it is ParentLayoutElement && it !is ParentDataModifier) add(it) }
            },
            resolved.parentData,
            resolved.parentProtocol,
            layoutElements,
            requirements,
        )
    }

    companion object {
        /**
         * Resolves node-backed declarations from the attached modifier nodes. Unattached nodes contribute neither
         * an element nor a key that could replace a group declaration.
         *
         * @param resolved the incoming retained declarations and folded parent data.
         * @param elements the incoming non-data layout declarations.
         * @param state the modifier state whose layout node entries, in order, stand for the layout node declarations
         *   after the update, which may have failed. A declaration whose entry holds no node, or a detached one,
         *   declares nothing, and the declarations after it keep their own entries. `null` where the caller knows no
         *   state.
         */
        fun resolve(
            resolved: ResolvedParentDeclarations,
            elements: List<ParentLayoutElement>,
            state: SwingModifierState?,
        ): OwnDeclaration {
            if (elements.isEmpty()) {
                return OwnDeclaration(resolved.declarations, resolved.parentData, resolved.parentProtocol, emptyList())
            }
            val current = state?.current ?: CurrentEntries.Empty
            val declarations = ArrayList<ParentElement>(resolved.declarations.size)
            val attachedElements = ArrayList<ParentLayoutElement>(elements.size)
            val retainedNodes = ArrayList<RetainedLayoutDeclaration>(elements.size)
            var next = 0
            resolved.declarations.fastForEach { declaration ->
                if (declaration is ParentLayoutNodeElement<*> && declaration !is ParentDataModifier) {
                    val at = current.nextLayoutDeclaration(next)
                    next = at + 1
                    val node = if (at < current.size) current.nodeAt(at) as ParentLayoutNode? else null
                    if (node != null && node.isAttached) {
                        val element = current.elementAt(at) as ParentLayoutNodeElement<*>
                        retainedNodes.add(RetainedLayoutDeclaration(node, declarations.size, element))
                        declarations.add(element)
                        attachedElements.add(node)
                    }
                } else {
                    declarations.add(declaration)
                    if (declaration is ParentLayoutElement && declaration !is ParentDataModifier) {
                        attachedElements.add(declaration)
                    }
                }
            }
            return OwnDeclaration(
                declarations,
                resolved.parentData,
                resolved.parentProtocol,
                attachedElements,
                retainedNodes,
            )
        }

        /** What a node whose modifier has declared nothing to its parent declares. */
        val None = OwnDeclaration(emptyList(), null, null, emptyList())
    }
}

/** The index of the first layout node declaration at or after [from], or the size where none follows. */
private fun CurrentEntries.nextLayoutDeclaration(from: Int): Int {
    var index = from
    while (index < size) {
        val element = elementAt(index)
        if (element is ParentLayoutNodeElement<*> && element !is ParentDataModifier) break
        index++
    }
    return index
}

/** A retained layout node's place and the declaration accepted at that place. */
private class RetainedLayoutDeclaration(
    val node: ParentLayoutNode,
    val index: Int,
    private val accepted: ParentLayoutNodeElement<*>,
) {
    fun atIndex(index: Int): RetainedLayoutDeclaration = RetainedLayoutDeclaration(node, index, accepted)

    fun isCurrent(): Boolean {
        val current =
            node.holder
                ?.modifierState
                ?.current
                ?.elementOf(node) as? ParentLayoutNodeElement<*>
        return node.isAttached && current != null && current.key == accepted.key &&
            current.additive == accepted.additive && current.parentProtocol === accepted.parentProtocol &&
            current.inheritable == accepted.inheritable
    }
}

/**
 * A node's own declaration with the declarations of the groups it is composed in ahead of it.
 *
 * @property groupElements the groups' retained non-data layout declarations, outermost first, without those a
 *   declaration of the node's own replaces.
 * @property parentData the groups' and the node's parent data, folded together.
 * @property parentProtocol the family of [parentData].
 * @property ownElements the node's own non-data layout declarations.
 * @property requirements the node's own [ParentRequirementElement]s, which are checked against the host and never
 *   delivered to it.
 */
internal class MergedDeclaration(
    val groupElements: List<ParentLayoutElement>,
    val parentData: Any?,
    val parentProtocol: ParentProtocol<*>?,
    val ownElements: List<ParentLayoutElement>,
    val requirements: List<ParentRequirementElement> = emptyList(),
) {
    /** [groupElements], then the node's own. */
    val elements: List<ParentLayoutElement> = if (groupElements.isEmpty()) ownElements else groupElements + ownElements

    /**
     * Refuses parent data, layout elements or a slot that [host] cannot interpret.
     *
     * @param host the container receiving this declaration.
     * @param slot the slot declared alongside the merged parent declaration, or `null` for indexed placement.
     * @param received the layout elements [host] receives.
     * @return the region [slot] names as [host] holds it, or `null` where [slot] is.
     */
    fun checkAcceptedBy(
        host: Container,
        slot: DeclaredSlot<*>?,
        received: List<ParentLayoutElement>,
    ): AcceptedSlot<*>? {
        val layoutHost = host.childHost
        parentProtocol?.let { protocol ->
            checkNotNull(protocol.acceptedHost(layoutHost)) {
                wrongParentHost(layoutHost, ParentDataProtocolElement(protocol))
            }
        }
        received.fastForEach { checkElementAccepted(it, layoutHost) }
        requirements.fastForEach { checkElementAccepted(it, layoutHost) }
        return slot?.let {
            checkNotNull(it.accept(host)) { wrongParentHost(host, SlotParentElement(it.parentProtocol, it.name)) }
        }
    }

    /** This declaration without its own detached layout nodes: itself where it has none. */
    fun withoutDetachedNodes(): MergedDeclaration =
        if (ownElements.fastFirstOrNull { it.isDetachedNode } == null) {
            this
        } else {
            MergedDeclaration(
                groupElements,
                parentData,
                parentProtocol,
                ownElements.filterNot { it.isDetachedNode },
                requirements,
            )
        }
}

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

/** A delegating node that created its layout delegates from elements, which state the key the parent reads them by. */
internal interface LayoutDelegateCreator {
    /** Hands [use] the element that created [delegate], and returns whether this node created it from one. */
    fun ifCreatedFromElement(
        delegate: ParentLayoutNode,
        use: (ParentLayoutNodeElement<*>) -> Unit,
    ): Boolean
}

/** Keeps an element's layout key while the parent reads the node it created. */
internal class LayoutNodeDeclaration(
    private val declared: ParentLayoutElement,
    val node: ParentLayoutNode,
) : ParentLayoutElement by declared {
    override val name: String get() = declared.name

    override val declaredValues: Map<String, Any?> get() = declared.declaredValues
}

internal fun checkLayoutDeclaration(
    node: ParentLayoutNode,
    element: ParentLayoutNodeElement<*>,
) {
    check(node.parentProtocol === element.parentProtocol && node.inheritable == element.inheritable) {
        "${node.javaClass.name} must declare the parentProtocol and inheritable its element " +
            "${element.javaClass.name} declares."
    }
    element.requireInheritableIsNotAdditive()
}

/** Places delegate outputs relative to the modifier's ordinary parent declarations. */
private class DelegatedLayout private constructor(
    private val declarations: List<Input>,
) {
    fun resolve(groups: List<ParentElement>): MergedDeclaration? {
        val ordered = ArrayList<ParentElement>(groups.size + declarations.size)
        ordered.addAll(groups)
        var addedDelegates = false
        declarations.fastForEach { input ->
            when (input) {
                is Input.Declaration -> {
                    ordered.add(input.element)
                }

                is Input.Source -> {
                    val installed = input.node
                    if (!installed.isAttached) return@fastForEach
                    when (installed) {
                        is DelegatingNode<*> -> {
                            val before = ordered.size
                            installed.appendLayout(ordered)
                            addedDelegates = addedDelegates || ordered.size != before
                        }

                        is ParentLayoutNode -> {
                            val element =
                                installed.holder
                                    ?.modifierState
                                    ?.current
                                    ?.elementOf(installed)
                            if (element != null) {
                                ordered.add(LayoutNodeDeclaration(element as ParentLayoutElement, installed))
                            }
                        }
                    }
                }
            }
        }
        if (!addedDelegates) return null
        val resolved = resolveParentDeclarations(ordered)
        return MergedDeclaration(
            emptyList(),
            resolved.parentData,
            resolved.parentProtocol,
            resolved.elements.map { (it as? LayoutNodeDeclaration)?.node ?: it },
            resolved.declarations.filterIsInstance<ParentRequirementElement>(),
        )
    }

    private fun SwingModifier.Node.appendLayout(destination: MutableList<ParentElement>) {
        if (!isAttached) return
        when (this) {
            is ParentLayoutNode -> {
                destination.add(parentLayoutElement)
            }

            is DelegatingNode<*> -> {
                val creator = this as? LayoutDelegateCreator
                forEachImmediateDelegate { delegate ->
                    val layoutDelegate = delegate as? ParentLayoutNode
                    val declared =
                        layoutDelegate != null &&
                            creator?.ifCreatedFromElement(layoutDelegate) {
                                destination.add(LayoutNodeDeclaration(it, layoutDelegate))
                            } == true
                    if (!declared) delegate.appendLayout(destination)
                }
            }
        }
    }

    private sealed interface Input {
        class Declaration(
            val element: ParentElement,
        ) : Input

        class Source(
            val node: SwingModifier.Node,
        ) : Input
    }

    companion object {
        /** Whether a current delegator of [state] has an attached [ParentLayoutNode] among its delegates. */
        fun declaresLayout(state: SwingModifierState): Boolean {
            var declares = false
            state.current.forEachNode { _, node ->
                if (node.isAttached && declaresLayoutThroughDelegates(node)) declares = true
            }
            return declares
        }

        /** Whether [node] is a delegator with an attached [ParentLayoutNode] among its delegates, however deep. */
        private fun declaresLayoutThroughDelegates(node: SwingModifier.Node): Boolean {
            var declares = false
            if (node is DelegatingNode<*>) {
                node.forEachImmediateDelegate {
                    if (it.isAttached && (it is ParentLayoutNode || declaresLayoutThroughDelegates(it))) declares = true
                }
            }
            return declares
        }

        /** Collects from the modifier's declarations and the nodes they carry, which `state` holds. */
        fun collect(state: SwingModifierState): DelegatedLayout? = collect(state.declared, state)

        /**
         * Snapshots what the modifier's declarations and held nodes contribute, in modifier order, where a
         * delegating node with a layout delegate is held. The delegates are read live when it resolves.
         */
        fun collect(
            modifier: SwingModifier,
            state: SwingModifierState,
        ): DelegatedLayout? {
            val current = state.current
            var declares = false
            current.forEachNode { _, node -> if (declaresLayoutThroughDelegates(node)) declares = true }
            if (!declares) return null
            val elements =
                modifier.foldIn(ArrayList<SwingModifier.Element>()) { elements, element ->
                    elements.apply { add(element) }
                }
            val matched = matchModifierNodes(current, elements)
            val layout = ArrayList<Input>()
            var explicitEnd = current.size
            while (explicitEnd > 0 && current.elementAt(explicitEnd - 1) is ImplicitDeclaration) explicitEnd--
            repeat(current.size - explicitEnd) { step ->
                current.nodeAt(current.size - 1 - step)?.let { layout.add(Input.Source(it)) }
            }
            var index = elements.size
            elements.fastForEachReversed { element ->
                val at = matched[--index]
                if (at >= 0) {
                    current.nodeAt(at)?.takeIf { it.isLayoutSource() }?.let { layout.add(Input.Source(it)) }
                } else if (element is ParentElement && element.isDeclaredBesideNodes()) {
                    layout.add(Input.Declaration(element))
                }
            }
            layout.reverse()
            return DelegatedLayout(layout)
        }
    }
}

/** Whether this declaration reaches the parent without a node of its own. */
private fun ParentElement.isDeclaredBesideNodes(): Boolean =
    this !is ParentLayoutNodeElement<*> || this is ParentDataModifier

/** Whether this element is a layout node that is not attached. */
private val ParentLayoutElement.isDetachedNode: Boolean
    get() = this is ParentLayoutNode && !isAttached

/** Whether this element [may be left out][mayBeLeftOut] and [host]'s protocol refuses it. */
internal fun ParentLayoutElement.isLeftOutUnder(host: Container): Boolean =
    mayBeLeftOut && !parentProtocol.accepts(host)

/** Represents folded parent data for the shared acceptance pass. */
private class ParentDataProtocolElement(
    override val parentProtocol: ParentProtocol<*>,
) : ParentLayoutElement {
    override val name: String get() = "parentData"

    override val declaredValues: Map<String, Any?> get() = mapOf("protocol" to parentProtocol)
}

/** Represents a recorded slot for the shared acceptance pass. */
private class SlotParentElement(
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

private fun checkElementAccepted(
    element: ParentElement,
    resolvedHost: Container,
) {
    val mayBeLeftOut = element is ParentLayoutElement && element.mayBeLeftOut
    check(mayBeLeftOut || element.parentProtocol.accepts(resolvedHost)) {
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
    private var elements: List<ParentLayoutElement> = emptyList()

    /** Registers the initial measuring declaration after Swing has added the component. */
    fun attach(
        host: Container,
        parentData: Any?,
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
    }

    /** Publishes a checked declaration while retaining the component's position. */
    fun publish(
        parentData: Any?,
        elements: List<ParentLayoutElement>,
    ) {
        val component = node.component
        val parent = component.parent?.takeIf { it === host && node.attachedToHost } ?: return
        val manager = parent.layout ?: return
        if (manager is MeasurementLayoutManager) {
            val received = elements.filterNot { it.isLeftOutUnder(parent) }
            manager.declareComponentLayout(component, parentData, received)
            this.elements = received
        } else {
            manager.removeLayoutComponent(component)
            if (manager is LayoutManager2) {
                manager.addLayoutComponent(component, parentData)
            } else {
                manager.addLayoutComponent(parentData as? String, component)
            }
            this.elements = emptyList()
        }
        this.parentData = parentData
        parent.revalidate()
    }

    /** Removes only detached nodes from the last publication and returns the affected measuring parent. */
    fun withdrawDetachedNodes(): Container? {
        if (elements.fastFirstOrNull { it.isDetachedNode } == null) return null
        elements = elements.filterNot { it.isDetachedNode }
        val parent = node.component.parent?.takeIf { it === host }
        val manager = parent?.layout as? MeasurementLayoutManager
        return if (manager != null) {
            manager.declareComponentLayout(node.component, parentData, elements)
            parent
        } else {
            null
        }
    }
}
