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
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.NodeRecords
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeRecord
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeType
import org.jetbrains.compose.swing.modifier.ResolvedParentDeclarations
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.layout.SlotElement
import org.jetbrains.compose.swing.modifier.resolveParentDeclarations
import org.jetbrains.compose.swing.modifier.retainedParentDeclarations
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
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
 * declare more, outermost first and ahead of the node's own. The node's styles declare layout last.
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
    internal var modifierLayoutPass: ModifierLayoutPass? = null

    private var layoutDirty = false
    private val writtenLayoutNodes = ArrayList<ParentLayoutNode>()
    private var inLayoutPass = false

    /** [own] merged with its virtual ancestors at the most recent check. */
    private var merged: MergedDeclaration = own.mergedWith(emptyList())

    /** The host the applier attached the component to. */
    internal val attachedHost: Container? get() = publication.host

    /** The declarations of the groups the node is composed in now. */
    private val groups: List<ParentElement> get() = node.parent?.childGroupDeclarations.orEmpty()

    /** The current declaration before installation, or the checked one while installed. */
    private val placementDeclaration: MergedDeclaration
        get() = if (node.awaitingAttachment || node.installation == null) own.mergedWith(groups) else merged

    /** The data the retained parent-data declarations fold to, or `null` for indexed placement. */
    val parentData: Any? get() = placementDeclaration.parentData

    /** The family that produced [parentData], or `null` without a parent-data declaration. */
    val parentProtocol: ParentProtocol<*>? get() = placementDeclaration.parentProtocol

    /**
     * The declarations that a measuring parent interprets after parent-data declarations have folded: those of the
     * enclosing groups, then the node's own in modifier declaration order, then its styles. The last non-additive
     * declaration of a key wins. Each [ParentLayoutNodeElement] is represented by its node.
     * [layoutElementsUnder] leaves out declarations the parent cannot interpret.
     */
    val parentLayoutElements: List<ParentLayoutElement>
        get() = placementDeclaration.layoutElements(node)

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
        val host = publication.host?.takeIf { node.attachedToHost }
        val checked = host?.let { checkedElements(next, it) }
        val previousOwn = own
        val previousMerged = merged
        own = incoming
        merged = next
        if (host != null && checked != null) {
            val received = layoutElementsUnder(host, checked.received)
            val wrote = written?.filter { held -> received.fastAny { it === held } }.orEmpty()
            publication.publish(
                next,
                received,
                force = wrote.isNotEmpty(),
                revalidateForced = wrote.any { it.shouldAutoInvalidate },
            ) {
                own = previousOwn.withoutDetachedNodes()
                merged = previousMerged.withoutDetachedNodes()
            }
        }
    }

    /** Checks [next] against [host], and returns what [host] accepted of it: its layout elements and the region. */
    private fun checkedElements(
        next: MergedDeclaration,
        host: Container,
    ): CheckedPlacement {
        val received = next.layoutElements(node)
        return CheckedPlacement(received, next.checkAcceptedBy(host, node.declaredSlot, received))
    }

    /** Marks a change to the modifier's parent declaration. */
    fun markLayoutDirty() {
        layoutDirty = true
    }

    /** Marks a write before calling the node, so a failed update also reaches the parent. */
    fun markLayoutWrite(node: ParentLayoutNode) {
        markLayoutDirty()
        writtenLayoutNodes.add(node)
    }

    /** Publishes pending layout just before a component callback or as the enclosing pass ends. */
    fun flushLayout(
        keepDetachedLayout: Boolean = false,
        withdrawLayout: Boolean = false,
    ) {
        val withdrawing = withdrawLayout || node.deactivated
        if (!inLayoutPass || (!layoutDirty && !withdrawing)) return
        val written = writtenLayoutNodes.takeIf { it.isNotEmpty() }?.toList()
        writtenLayoutNodes.clear()
        layoutDirty = false
        val incoming =
            modifierLayoutPass?.resolve() ?: run {
                own.refreshNodeElements()
                if (keepDetachedLayout) own else own.withoutDetachedNodes()
            }
        if (withdrawing) {
            own = incoming
            merged = merged.withoutDetachedNodes()
            val parent = publication.withdrawDetachedNodes()
            if (!withdrawLayout) parent?.revalidate()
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
        if (inLayoutPass) return apply()
        inLayoutPass = true
        try {
            val result = runCatching(apply)
            val failure = collectFailure(result.exceptionOrNull()) { flushLayout(keepDetachedLayout, withdrawLayout) }
            failure?.let { throw it }
            return result.getOrThrow()
        } finally {
            inLayoutPass = false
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
        merged = own.mergedWith(groups)
        publication.attach(host, merged.parentData, merged.parentProtocol, layoutElementsUnder(host, received))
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
        val checked = checkedElements(own.mergedWith(groups), host)
        node.checkLayoutElementsUnder(host, checked.received)
        return checked
    }

    /**
     * Re-applies this component's layout declaration without changing its place among siblings, merged with the
     * groups it is composed in now and checked against the host. A node that waits for [GroupDeclarationEffect]
     * reapplies its declaration in that effect.
     */
    fun reapply() {
        if (!node.attachedToHost || node.awaitsGroupEffect) return
        publication.host?.let { host ->
            val next = own.mergedWith(groups)
            val checked = checkedElements(next, host)
            merged = next
            publication.publish(
                next,
                layoutElementsUnder(host, checked.received),
                force = true,
            )
        }
    }
}

/** Keeps the old relative order of retained declarations until the walk reaches each one. */
internal class ModifierLayoutPass(
    private val declaration: ParentDeclaration,
    private val incoming: ResolvedParentDeclarations,
    private val ordered: List<SwingModifier.Element>,
    layoutRecords: List<ParentLayoutNodeRecord?>,
) {
    private val matched = arrayOfNulls<LayoutPassEntry>(ordered.size)
    private val currentOrder = ArrayList<LayoutPassEntry>(ordered.size)
    private var next = 0

    init {
        val previous = declaration.own
        val retained = arrayOfNulls<LayoutPassEntry>(previous.orderedElements.size)
        var nextRecord = 0
        ordered.fastForEachIndexed incoming@{ index, element ->
            val record = if (element.isLayoutNodeElement) layoutRecords[nextRecord++] else null
            previous.orderedElements.fastForEachIndexed match@{ oldIndex, old ->
                if (retained[oldIndex] != null) return@match
                val oldRecord = previous.layoutRecordAt(oldIndex)
                val matches =
                    if (element.isLayoutNodeElement) {
                        record != null && record === oldRecord
                    } else {
                        !old.isLayoutNodeElement && old.matchesLayoutPosition(element)
                    }
                if (matches) {
                    val entry = LayoutPassEntry(old, oldRecord)
                    retained[oldIndex] = entry
                    matched[index] = entry
                    return@incoming
                }
            }
        }
        previous.orderedElements.fastForEachIndexed { index, _ ->
            val entry = retained[index]
            if (entry == null) declaration.markLayoutDirty() else currentOrder.add(entry)
        }
    }

    fun encounter(
        element: SwingModifier.Element,
        record: NodeRecord<*, *>?,
    ) {
        val entry = ordered.getOrNull(next) ?: return
        if (entry !== element) return
        val retained = matched[next]
        if (retained !== currentOrder.getOrNull(next) || retained == null || retained.element != entry) {
            declaration.markLayoutDirty()
            if (retained != null) currentOrder.remove(retained)
            currentOrder.add(next, LayoutPassEntry(entry, record as? ParentLayoutNodeRecord))
        }
        next++
    }

    fun resolve(): OwnDeclaration {
        val elements = ArrayList<SwingModifier.Element>(currentOrder.size)
        val records = ArrayList<ParentLayoutNodeRecord?>()
        currentOrder.fastForEach { entry ->
            elements.add(entry.element)
            if (entry.element.isLayoutNodeElement) records.add(entry.record)
        }
        val data = elements.filterIsInstance<ParentDataModifier>()
        val last = declaration.own
        if (data == last.dataDeclarations && !data.fastAny { it.parentProtocol !== last.parentProtocol }) {
            return OwnDeclaration.resolve(incoming, elements, records, reuseDataFrom = last)
        }
        val resolved = if (next == ordered.size) incoming else resolveParentDeclarations(data)
        return OwnDeclaration.resolve(resolved, elements, records)
    }
}

private class LayoutPassEntry(
    val element: SwingModifier.Element,
    val record: ParentLayoutNodeRecord?,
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
internal fun ParentDeclaration.checkParentElementsAccepted(elements: List<ParentElement>) {
    val resolvedHost = checkedHost() ?: return
    elements.fastForEach { checkElementAccepted(it, resolvedHost) }
}

/** The host an incoming declaration is checked against now, or `null` where it is checked later. */
private fun ParentDeclaration.checkedHost(): Container? =
    attachedHost?.takeUnless { node.awaitingAttachment || node.deactivated }

/**
 * What a node's own modifier declares to its parent before applying style overrides.
 *
 * @property parentData what the retained parent-data declarations fold to.
 * @property parentProtocol the family of [parentData].
 */
internal class OwnDeclaration private constructor(
    declarations: List<SwingModifier.Element>,
    val parentData: Any?,
    val parentProtocol: ParentProtocol<*>?,
    /** The layout records and resolution metadata retained by this declaration. */
    private val retainedNodes: List<RetainedLayoutDeclaration> = emptyList(),
) {
    private val mutableDeclarations = declarations.toMutableList()
    internal val orderedElements: List<SwingModifier.Element> get() = mutableDeclarations
    internal val dataDeclarations: List<ParentDataModifier> = declarations.filterIsInstance<ParentDataModifier>()

    /** The retained [ParentRequirementElement]s, which only the parent check sees. */
    val requirements: List<ParentRequirementElement> = declarations.filterIsInstance<ParentRequirementElement>()

    /** This declaration as a node in no group declares it. */
    private var alone: MergedDeclaration? = null

    /** Whether the incoming parent data and the order of the declarations match. */
    fun matches(
        ordered: List<SwingModifier.Element>,
        resolved: ResolvedParentDeclarations,
    ): Boolean = mutableDeclarations == ordered && parentProtocol === resolved.parentProtocol

    /** The layout record held at a declaration position, if it carries one. */
    fun layoutRecordAt(index: Int): ParentLayoutNodeRecord? =
        retainedNodes.fastFirstOrNull { it.index == index }?.record

    /** Whether an in-place update preserves the layout declaration's resolution. */
    fun canWriteInPlace(
        record: ParentLayoutNodeRecord,
        element: ParentLayoutNodeElement<*>,
    ): Boolean = retainedNodes.any { it.record === record && it.matches(element) }

    /** Refreshes declarations whose resolution stays the same. */
    fun refreshNodeElements() {
        retainedNodes.fastForEach {
            if (it.record.isAttached) mutableDeclarations[it.index] = it.record.element
        }
    }

    /** Removes detached layout nodes and their declarations, keeping the folded parent data. */
    fun withoutDetachedNodes(): OwnDeclaration {
        val detachedRetained = retainedNodes.fastAny { !it.record.isAttached }
        if (!detachedRetained && !mutableDeclarations.fastAny { it.isDetachedLayoutNode() }) return this
        val retained = ArrayList<SwingModifier.Element>(mutableDeclarations.size)
        val keptNodes = ArrayList<RetainedLayoutDeclaration>(retainedNodes.size)
        var next = 0
        mutableDeclarations.fastForEachIndexed { index, declaration ->
            val retainedNode = retainedNodes.getOrNull(next)?.takeIf { it.index == index }
            if (retainedNode != null) next++
            if (retainedNode?.record?.isAttached != false && !declaration.isDetachedLayoutNode()) {
                retainedNode?.let { keptNodes.add(it.atIndex(retained.size)) }
                retained.add(declaration)
            }
        }
        return OwnDeclaration(retained, parentData, parentProtocol, keptNodes)
    }

    /** Visits the component's layout declarations and the values currently supplied by their nodes. */
    internal inline fun forEachLayout(visit: (ParentLayoutElement, ParentLayoutElement) -> Unit) {
        var next = 0
        mutableDeclarations.fastForEachIndexed { index, declaration ->
            if (declaration is ParentLayoutElement && declaration !is ParentDataModifier) {
                val record = retainedNodes.getOrNull(next)?.takeIf { it.index == index }?.record
                if (record != null) next++
                visit(declaration, record?.node ?: declaration)
            }
        }
    }

    /**
     * This declaration with [groups], the declarations of the groups the node is composed in, outermost first, ahead of
     * it. Refuses parent data of two layout families.
     */
    fun mergedWith(groups: List<ParentElement>): MergedDeclaration {
        if (groups.isEmpty()) {
            return alone ?: MergedDeclaration(emptyList(), parentData, parentProtocol, this).also {
                alone = it
            }
        }
        val declarations = mutableDeclarations.filterIsInstance<ParentElement>()
        val resolved = resolveParentDeclarations(groups + declarations)
        // The node's own declarations are retained already and come last, so resolution keeps them whole at the end.
        val fromGroups = resolved.declarations.subList(0, resolved.declarations.size - declarations.size)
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
        /**
         * Resolves node-backed declarations from the attached modifier chain. Unattached nodes contribute neither
         * an element nor a key that could replace a group declaration.
         *
         * @param resolved the incoming retained declarations and folded parent data.
         * @param ordered the retained parent declarations in modifier order.
         * @param records the modifier's layout records, with gaps for nodes not installed.
         * @param reuseDataFrom the declaration holding the fold when the parent-data elements are unchanged.
         */
        fun resolve(
            resolved: ResolvedParentDeclarations,
            ordered: List<SwingModifier.Element>,
            records: List<ParentLayoutNodeRecord?>,
            reuseDataFrom: OwnDeclaration? = null,
        ): OwnDeclaration {
            val parentData = if (reuseDataFrom == null) resolved.parentData else reuseDataFrom.parentData
            val parentProtocol = if (reuseDataFrom == null) resolved.parentProtocol else reuseDataFrom.parentProtocol
            return when {
                ordered.isEmpty() -> {
                    None
                }

                records.isEmpty() -> {
                    OwnDeclaration(ordered, parentData, parentProtocol)
                }

                else -> {
                    val declarations = ArrayList<SwingModifier.Element>(ordered.size)
                    val retainedNodes = ArrayList<RetainedLayoutDeclaration>(records.size)
                    var next = 0
                    ordered.fastForEach { declaration ->
                        if (declaration is ParentLayoutNodeElement<*> && declaration !is ParentDataModifier) {
                            val record = records.getOrNull(next++)
                            if (record != null && record.isStanding && record.isAttached) {
                                retainedNodes.add(RetainedLayoutDeclaration(record, declarations.size))
                                declarations.add(record.element)
                            }
                        } else {
                            declarations.add(declaration)
                        }
                    }
                    OwnDeclaration(declarations, parentData, parentProtocol, retainedNodes)
                }
            }
        }

        /** What a node whose modifier has declared nothing to its parent declares. */
        val None = OwnDeclaration(emptyList(), null, null)
    }
}

/** A retained record's place and the resolution metadata accepted at that place. */
internal class RetainedLayoutDeclaration(
    val record: ParentLayoutNodeRecord,
    val index: Int,
    private val key: Any = record.element.key,
    private val additive: Boolean = record.element.additive,
    private val protocol: ParentProtocol<*> = record.element.parentProtocol,
    private val inheritable: Boolean = record.element.inheritable,
) {
    fun atIndex(index: Int): RetainedLayoutDeclaration =
        RetainedLayoutDeclaration(record, index, key, additive, protocol, inheritable)

    fun matches(element: ParentLayoutNodeElement<*>): Boolean =
        element.key == key && element.additive == additive &&
            element.parentProtocol === protocol && element.inheritable == inheritable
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
    private val own: OwnDeclaration,
) {
    private val modifierElements: List<ParentLayoutElement> =
        buildList {
            addAll(groupElements)
            own.forEachLayout { _, value -> add(value) }
        }

    /** The layout values retained by key in group and modifier declaration order. */
    fun layoutElements(node: SwingNodeHolder<*>): List<ParentLayoutElement> {
        var hasStyleLayout = false
        node.modifierState?.forEachStyle(node) { if (it.declaredLayout.isNotEmpty()) hasStyleLayout = true }
        if (!hasStyleLayout) return modifierElements
        val layout = ArrayList<LayoutDeclarationValue>(groupElements.size)
        groupElements.fastForEach { layout.add(LayoutDeclarationValue(it, it)) }
        own.forEachLayout { declaration, value -> layout.add(LayoutDeclarationValue(declaration, value)) }
        val state = node.modifierState
        state?.forEachStyle(node) { style ->
            style.forEachLayout(state.records) { declaration, value ->
                layout.add(LayoutDeclarationValue(declaration, value))
            }
        }
        return retainedParentDeclarations(layout) { it.declaration }.map { it.value }
    }

    /**
     * Refuses parent data, layout elements or a slot that [host] cannot interpret.
     *
     * @param host the container receiving this declaration.
     * @param slot the slot declared alongside the merged parent declaration, or `null` for indexed placement.
     * @param received the layout elements retained after resolving their keys.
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
        own.requirements.fastForEach { checkElementAccepted(it, layoutHost) }
        return slot?.let {
            checkNotNull(it.accept(host)) { wrongParentHost(host, SlotParentElement(it.parentProtocol, it.name)) }
        }
    }

    /** This declaration with only attached layout nodes. */
    fun withoutDetachedNodes(): MergedDeclaration {
        val attached = own.withoutDetachedNodes()
        return if (attached === own) this else MergedDeclaration(groupElements, parentData, parentProtocol, attached)
    }
}

/** A layout declaration's key and the value the parent reads. */
private class LayoutDeclarationValue(
    val declaration: ParentLayoutElement,
    val value: ParentLayoutElement,
)

private inline fun StyleNode.forEachLayout(
    records: NodeRecords?,
    visit: (ParentLayoutElement, ParentLayoutElement) -> Unit,
) {
    declaredLayout.fastForEach { declaration ->
        if (declaration is ParentLayoutNodeElement<*>) {
            val value = records?.get(ParentLayoutNodeType, this, declaration.key)?.node
            if (value != null) visit(declaration, value)
        } else {
            visit(declaration, declaration)
        }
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

/** Whether this element is a layout node that is not attached. */
private val ParentLayoutElement.isDetachedNode: Boolean
    get() = this is ParentLayoutNode && !isAttached

private fun SwingModifier.Element.isDetachedLayoutNode(): Boolean =
    this is ParentLayoutNode && this !is ParentDataModifier && isDetachedNode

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
    fun publish(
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
