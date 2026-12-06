// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentElement
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.ParentRequirementElement
import org.jetbrains.compose.swing.layout.ParentSlotElement
import org.jetbrains.compose.swing.layout.requireInheritableIsNotAdditive
import org.jetbrains.compose.swing.modifier.layout.SlotElement
import org.jetbrains.compose.swing.node.DemandScope
import org.jetbrains.compose.swing.node.ImplicitElementKey
import org.jetbrains.compose.swing.node.ImplicitProviders
import org.jetbrains.compose.swing.node.OccurrenceCounter
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.providersAbove
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn
import org.jetbrains.compose.swing.util.fastForEachIndexed

/** Routes a modifier's component and layout elements in declaration order and resolves its parent declarations. */
internal class ModifierPartition(
    capacity: Int = 0,
    private val holder: SwingNodeHolder<*>? = null,
    internal val reask: Boolean = false,
    private val demandProbe: DemandProbe? = null,
) : PartitionEntries(capacity) {
    /** The implicit suffix, including entries kept to wind down, or `null` when the suffix is empty. */
    var implicit: ImplicitEntries? = null
        private set

    /** The retained component and layout elements, excluding parent data and empty style positions. */
    val elements: List<SwingModifier.Element>
        get() = reconciliationElements.filterNot { it is ParentDataModifier || it is UnneededElement }

    /**
     * The entries the reconciliation encounters, including layout values that carry no record and the
     * [UnneededElement]s that hold a node only while it winds down.
     */
    internal val reconciliationElements: List<SwingModifier.Element> get() = this

    var hasDemand = false
        private set

    private var demand: ModifierDemand? = null

    /** A demand or target failure that the pass throws after detaching departed nodes. */
    internal var rejection: Throwable? = null
        private set

    internal var rejectedTarget = false
        private set

    /** An incomplete walk cannot establish which records departed. */
    internal fun throwIfIncomplete(failure: Throwable?) {
        if (failure == null) return
        val target = rejection ?: throw failure
        if (failure !== target) target.addSuppressed(failure)
        throw target
    }

    private val pendingParentDeclarations = ArrayList<ParentElement>()

    internal val hasParentDeclarations: Boolean
        get() = pendingParentDeclarations.isNotEmpty() || reconciliationElements.fastAny { it is ParentElement }

    private var resolvedParentDeclarations: ResolvedParentDeclarations? = NoParentDeclarations

    /** The parent-layout declarations retained after their [key][ParentElement.key] resolution. */
    val parentDeclarations: List<ParentElement>
        get() = resolved().declarations

    /** The parent data folded from the retained [ParentDataModifier]s, or `null` where none is declared. */
    val parentData: Any?
        get() = resolved().parentData

    /** The family of [parentData], or `null` where no parent-data modifier is declared. */
    val parentProtocol: ParentProtocol<*>?
        get() = resolved().parentProtocol

    /** The retained parent-layout declarations a measuring parent still interprets after parent-data folding. */
    val parentLayoutElements: List<ParentLayoutElement>
        get() = resolved().elements

    /** The one retained built-in slot declaration, or `null` when none remains. */
    val slot: SlotElement<*>?
        get() = resolved().slot

    /**
     * The keys the modifier ties its application to, in the order they stand, or `null` where it
     * declares none - which is a key of its own: a modifier that gives its keys up is applied from
     * scratch the way one that changes them is.
     */
    val keys: List<Any?>? get() = if (keyElements.isEmpty()) null else keyElements.flatMap { it.tokens }

    /** The key declarations the walk has taken, so one declared twice is not counted twice. */
    private var keyElements: List<KeyElement> = emptyList()

    /**
     * Routes one entry of the modifier being applied to whatever reads it.
     *
     * @param element the entry to route.
     * @param previousDemand the demand answers accepted for this delegator's earlier declarations.
     */
    fun take(
        element: SwingModifier.Element,
        previousDemand: List<DemandProbe> = emptyList(),
    ) {
        element.requireSingleElementRole()
        when (element) {
            is SwingModifier.NodeElement<*, *> -> {
                takeElement(element, previousDemand)
            }

            is ParentElement -> {
                takeParentElement(element)
            }

            is KeyElement -> {
                takeKeys(element)
            }

            else -> {
                throw IllegalArgumentException(
                    "A modifier entry is either a SwingModifier.NodeElement, which carries the node that " +
                        "writes onto the component, or one of the declarations this library reads itself. " +
                        "${element.javaClass.name} is neither, and nothing would apply it. Extend " +
                        "SwingModifier.NodeElement instead.",
                )
            }
        }
    }

    private fun takeElement(
        given: SwingModifier.NodeElement<*, *>,
        previousDemand: List<DemandProbe>,
    ) {
        val asked = demandOrNull()
        asked?.encounter(given)
        val occurrence = asked?.occurrence ?: 0
        val previous = previousDemand.fastFirstOrNull { it.matches(given, occurrence) }
        val needed = previous?.needed ?: evaluateNeedsNode(given, asked, occurrence)
        if (previous != null) hasDemand = true
        takeComponentElement(given, needed, previous?.readsContext ?: (asked?.readsContext == true))
    }

    /** The demand of this walk, made when the partition encounters its first node declaration. */
    private fun demandOrNull(): ModifierDemand? =
        demand ?: holder?.let { ModifierDemand(it, demandProbe).also { created -> demand = created } }

    private fun takeComponentElement(
        element: SwingModifier.NodeElement<*, *>,
        needed: Boolean,
        askedByScope: Boolean,
    ) {
        if (!element.additive && !element.repeats) {
            val previous = reconciliationElements.findSingleKeyedSlot(element)
            val replaced = if (previous >= 0) reconciliationElements[previous].declaredElement() else null
            element.checkPreviousDeclaration(replaced)
            element.requireRedeclarationAllowed(replaced)
            val component = holder?.component
            if (replaced != null && component != null) {
                val failure = collectFailure(rejection) { checkedTarget(replaced, component) }
                if (rejection == null && failure != null) rejectedTarget = true
                rejection = failure
            }
            if (previous >= 0) removeAt(previous)
        }
        append(if (needed) element else UnneededElement(element), askedByScope)
    }

    /** Appends the inherited declarations and keeps a departing node available to wind down. */
    internal fun takeImplicit(previous: List<ImplicitElementKey>?) {
        val provided = inheritedImplicitKeys()
        if (provided.isEmpty() && previous == null) return
        val keys = ImplicitElementKeys(provided.size + (previous?.size ?: 0))
        provided.fastForEach { if (!masks(it)) keys.add(it) }
        val activeCount = keys.size
        previous?.fastForEach { if (it !in provided && !masks(it)) keys.add(it) }
        if (keys.isEmpty()) return
        implicit = ImplicitEntries(reconciliationElements.size, keys, activeCount)
        keys.fastForEachIn(0 until activeCount) { key ->
            val element = key.element
            val asked = demandOrNull()
            val needed = evaluateNeedsNode(element, asked, 0)
            append(if (needed) element else UnneededElement(element), asked?.readsContext == true)
        }
        keys.fastForEachIn(activeCount until keys.size) { append(UnneededElement(it.element)) }
    }

    private fun inheritedImplicitKeys(): List<ImplicitElementKey> =
        holder
            ?.let { node ->
                node.owner
                    ?.takeIf { it.implicitProvidersOrNull?.isEmpty == false }
                    ?.let(node::providersAbove)
            }.orEmpty()

    private fun evaluateNeedsNode(
        element: SwingModifier.NodeElement<*, *>,
        demand: ModifierDemand?,
        occurrence: Int,
    ): Boolean {
        if (demand == null) return true
        // An ancestor may invalidate a predicate that reads its published value without using the scope.
        hasDemand = true
        var needed = true
        rejection = collectFailure(rejection) { needed = demand.needsNode(element, occurrence) }
        return needed
    }

    private fun takeParentElement(element: ParentElement) {
        if (element is ParentLayoutElement) element.requireInheritableIsNotAdditive()
        resolvedParentDeclarations = null
        pendingParentDeclarations.add(element)
        if (!element.additive) {
            val key = element.key
            val stale =
                run {
                    reconciliationElements.fastForEachIndexed { index, previous ->
                        if (previous !is ParentElement) return@fastForEachIndexed
                        if (previous.isParentPlacementElement && !previous.additive && previous.key == key) {
                            return@run index
                        }
                    }
                    -1
                }
            if (stale >= 0) removeAt(stale)
        }
        if (element.isParentPlacementElement) append(element)
    }

    /** Folds the retained parent data only after key resolution, so replaced declarations cannot contribute. */
    internal fun resolved(): ResolvedParentDeclarations {
        resolvedParentDeclarations?.let { return it }
        val resolved = resolveParentDeclarations(pendingParentDeclarations)
        resolvedParentDeclarations = resolved
        return resolved
    }

    internal val slots: List<ParentSlotElement>
        get() {
            if (pendingParentDeclarations.isEmpty()) return emptyList()
            return pendingParentDeclarations.filterIsInstance<ParentSlotElement>()
        }

    /**
     * Declaring again adds keys, so a builder tying its own writes to a key keeps its caller's. One
     * declaration repeated adds nothing the modifier is not already tied to.
     */
    private fun takeKeys(element: KeyElement) {
        // Last wins the place as well as the value, the way a property key does: a declaration repeated
        // stands where it was declared last, and counts once.
        keyElements = keyElements.filterNot { it == element } + element
    }
}

/** Asks the elements of one modifier walk whether they need a node, counting the occurrence of each repeating key. */
internal class ModifierDemand(
    private val holder: SwingNodeHolder<*>,
    private val previousProbe: DemandProbe? = null,
) {
    private var scope: DemandScope? = null
    private var occurrences: OccurrenceCounter? = null

    /** The occurrence of the element met last. */
    var occurrence: Int = 0
        private set

    var readsContext = false
        private set

    var probe: DemandProbe? = null
        private set

    fun encounter(element: SwingModifier) {
        if (element !is SwingModifier.NodeElement<*, *>) return
        occurrence =
            if (!element.repeats || element.additive) {
                0
            } else {
                val counter = occurrences ?: OccurrenceCounter().also { occurrences = it }
                counter.next(element.key)
            }
    }

    fun needsNode(
        element: SwingModifier.NodeElement<*, *>,
        at: Int = occurrence,
    ): Boolean {
        val previous = previousProbe
        if (previous != null && previous.element === element && previous.occurrence == at) {
            readsContext = previous.readsContext
            return previous.needed
        }
        val scope = scope ?: DemandScope(holder).also { this.scope = it }
        return scope.ask(element, at).also { readsContext = scope.readsContext }
    }

    fun canReuseDormant(
        applied: SwingModifier.Element,
        next: SwingModifier.Element,
        checking: Boolean,
        last: Boolean,
    ): Boolean {
        if (!checking) return true
        return when {
            !last || applied !is SwingModifier.NodeElement<*, *> || next !is SwingModifier.NodeElement<*, *> -> {
                false
            }

            applied == next -> {
                true
            }

            else -> {
                probe == null && next.key == applied.key &&
                    next.targetType.isInstance(holder.component) && !probe(next)
            }
        }
    }

    fun keepsDemand(
        record: NodeRecord<*, *>,
        next: SwingModifier.Element,
    ): Boolean =
        next !is SwingModifier.NodeElement<*, *> ||
            (probe == null && probe(next) == record.demanded && readsContext == record.askedByScope)

    private fun probe(element: SwingModifier.NodeElement<*, *>): Boolean {
        val needed = needsNode(element)
        probe = DemandProbe(element, occurrence, needed, readsContext)
        return needed
    }
}

/** A demand answer that can be reused for the same declaration and occurrence. */
internal class DemandProbe(
    val element: SwingModifier.NodeElement<*, *>,
    val occurrence: Int,
    val needed: Boolean,
    val readsContext: Boolean,
) {
    fun matches(
        next: SwingModifier.NodeElement<*, *>,
        at: Int,
    ): Boolean = occurrence == at && element == next && element.hasSameDemandSlot(next)
}

private fun SwingModifier.NodeElement<*, *>.hasSameDemandSlot(next: SwingModifier.NodeElement<*, *>): Boolean =
    javaClass === next.javaClass && recordRepeated == next.recordRepeated && recordKey == next.recordKey

/** Holds the ordered entries alongside their demand answers. */
internal open class PartitionEntries(
    private val capacity: Int,
) : ArrayList<SwingModifier.Element>(0) {
    private var scopedEntries: BooleanArray? = null

    fun append(
        element: SwingModifier.Element,
        askedByScope: Boolean = false,
    ) {
        if (isEmpty()) ensureCapacity(capacity)
        if (askedByScope || scopedEntries != null) {
            val flags = scopedEntries?.takeIf { size < it.size } ?: growScopedEntries(size)
            flags[size] = askedByScope
        }
        add(element)
    }

    override fun removeAt(index: Int): SwingModifier.Element {
        scopedEntries?.let { it.copyInto(it, index, index + 1, size) }
        return super.removeAt(index)
    }

    private fun growScopedEntries(size: Int): BooleanArray {
        val grown =
            scopedEntries?.copyOf(maxOf(MIN_SCOPED_ENTRIES, size * 2))
                ?: BooleanArray(maxOf(MIN_SCOPED_ENTRIES, size + 1))
        scopedEntries = grown
        return grown
    }

    protected fun masks(key: ImplicitElementKey): Boolean = fastAny { it.declaredElement()?.key == key.element.key }

    fun delegateDemand(
        occurrences: IntArray?,
        declared: List<SwingModifier.Element>,
    ): List<DemandProbe> =
        buildList {
            this@PartitionEntries.fastForEachIndexed { index, entry ->
                // A refused repeated slot has a placeholder in the declaration, not an accepted demand answer.
                if (entry is UnneededElement && entry in declared) return@fastForEachIndexed
                val element = entry.declaredElement() ?: return@fastForEachIndexed
                add(
                    DemandProbe(
                        element,
                        occurrences?.get(index) ?: 0,
                        entry !is UnneededElement,
                        scopedEntries?.get(index) == true,
                    ),
                )
            }
        }

    fun recordDemand(
        index: Int,
        record: NodeRecord<*, *>?,
    ) {
        if (record is ComponentNodeRecord<*, *>) {
            record.askedByScope = scopedEntries?.get(index) == true
            if (!record.demanded && this[index] is SwingModifier.NodeElement<*, *>) record.needsUpdate = true
        }
    }
}

private const val MIN_SCOPED_ENTRIES = 4

/** The suffix of the partition that belongs to implicit declarations. */
internal class ImplicitEntries(
    private val start: Int,
    private val keys: ImplicitElementKeys,
    private val activeCount: Int,
) {
    fun retained(records: List<NodeRecord<*, *>?>): ImplicitElementKeys? {
        var retained = activeCount
        repeat(keys.size - activeCount) { offset ->
            val index = activeCount + offset
            if (records.getOrNull(start + index) != null) {
                keys[retained] = keys[index]
                retained++
            }
        }
        repeat(keys.size - retained) { keys.removeAt(keys.lastIndex) }
        return keys.takeIf { it.isNotEmpty() }
    }
}

/** A holder's implicit element keys and the provider registry that counts them. */
internal class ImplicitElementKeys(
    capacity: Int,
) : ArrayList<ImplicitElementKey>(capacity) {
    var countedIn: ImplicitProviders? = null
}

/** The node element this entry declares, held by a node or not, or `null` for a layout entry. */
internal fun SwingModifier.declaredElement(): SwingModifier.NodeElement<*, *>? =
    if (this is UnneededElement) element else this as? SwingModifier.NodeElement<*, *>

private fun List<SwingModifier.Element>.findSingleKeyedSlot(element: SwingModifier.NodeElement<*, *>): Int {
    val key = element.key
    fastForEachIndexed { index, candidate ->
        val declared = candidate.declaredElement() ?: return@fastForEachIndexed
        val single = !declared.additive && !declared.repeats
        if (single && declared.key == key) return index
    }
    return -1
}

/**
 * An element whose [needsNode][SwingModifier.NodeElement.needsNode] answers `false`: core holds the declaration, and a
 * node it matches winds down instead of being updated or created. It sits in the partition only so the reconciliation
 * finds it; the layout walk sees it only while it holds the node it winds down.
 */
internal class UnneededElement(
    val element: SwingModifier.NodeElement<*, *>,
) : SwingModifier.Element

/**
 * [declarations] resolved by [key][ParentElement.key]: each non-additive key keeps its last declaration, and the
 * retained parent data folds in declaration order. Refuses parent data of two layout families, and more than one
 * slot.
 */
internal fun resolveParentDeclarations(declarations: List<ParentElement>): ResolvedParentDeclarations {
    if (declarations.isEmpty()) return NoParentDeclarations
    val retained = retainedParentDeclarations(declarations)
    val parentProtocol = parentProtocol(retained)
    var parentData: Any? = null
    var slot: ParentSlotElement? = null
    var slotCount = 0
    val elements = ArrayList<ParentLayoutElement>()
    retained.fastForEach { element ->
        if (element is ParentDataModifier) parentData = element.modifyParentData(parentData)
        if (element is ParentSlotElement) {
            slot = element
            slotCount++
        }
        if (element is ParentLayoutElement && element !is ParentDataModifier) elements.add(element)
    }
    require(slotCount <= 1) {
        "A modifier can retain at most one parent slot declaration."
    }
    require(slot == null || slot is SlotElement<*>) {
        "Parent slot declarations must be created with SwingModifier.slot()."
    }
    return ResolvedParentDeclarations(
        declarations = retained,
        parentData = parentData,
        parentProtocol = parentProtocol,
        elements = elements,
        slot = slot,
    )
}

/** Validates the entire parent-data family before any declaration folds its data. */
private fun parentProtocol(declarations: List<ParentElement>): ParentProtocol<*>? {
    var parentProtocol: ParentProtocol<*>? = null
    var compatible = true
    declarations.fastForEach { element ->
        if (compatible && element is ParentDataModifier) {
            if (parentProtocol == null) parentProtocol = element.parentProtocol
            if (element.parentProtocol !== parentProtocol) compatible = false
        }
    }
    require(compatible) {
        val types = ArrayList<String>()
        declarations.fastForEach { element ->
            if (element is ParentDataModifier) {
                val description = element.parentProtocol.description
                if (description !in types) types.add(description)
            }
        }
        "A child declares parent data for incompatible layout families: ${types.joinToString()}. " +
            "Apply declarations only from the scope of its immediate parent."
    }
    return parentProtocol
}

/** Keeps each non-additive key's final declaration without moving it across additive declarations. */
internal fun retainedParentDeclarations(declarations: List<ParentElement>): List<ParentElement> =
    retainedParentDeclarations(declarations) { it }

/** Resolves the keys of [declarations] while retaining their associated values. */
internal inline fun <T> retainedParentDeclarations(
    declarations: List<T>,
    declarationOf: (T) -> ParentElement,
): List<T> {
    if (declarations.isEmpty()) return emptyList()
    val retained = ArrayList<T>(declarations.size)
    val seenKeys = HashSet<Any>()
    declarations.asReversed().fastForEach { value ->
        val element = declarationOf(value)
        if (element.additive || seenKeys.add(element.key)) retained.add(value)
    }
    retained.reverse()
    return retained
}

/**
 * What [resolveParentDeclarations] keeps of a list of parent declarations.
 *
 * @property declarations the retained declarations, in declaration order.
 * @property parentData the parent data the retained [ParentDataModifier]s fold to, or `null` where none is declared.
 * @property parentProtocol the family of [parentData], or `null` without a parent-data modifier.
 * @property elements the retained parent-layout declarations that fold no parent data.
 * @property slot the one retained slot declaration, or `null` when none remains.
 */
internal class ResolvedParentDeclarations(
    val declarations: List<ParentElement>,
    val parentData: Any?,
    val parentProtocol: ParentProtocol<*>?,
    val elements: List<ParentLayoutElement>,
    val slot: SlotElement<*>?,
)

/** What a list declaring no parent element resolves to. */
private val NoParentDeclarations =
    ResolvedParentDeclarations(
        declarations = emptyList(),
        parentData = null,
        parentProtocol = null,
        elements = emptyList(),
        slot = null,
    )

/**
 * Whether this element is positional, its node matched by position: an additive [SwingModifier.NodeElement], or a
 * [ParentLayoutNodeElement] that folds no parent data.
 */
internal val SwingModifier.Element.isPositionalElement: Boolean
    get() =
        if (this is SwingModifier.NodeElement<*, *>) {
            additive
        } else {
            this is ParentLayoutNodeElement<*> && this !is ParentDataModifier
        }

/** Whether the modifier keeps this element in the ordered parent-placement pass. */
internal val SwingModifier.Element.isParentPlacementElement: Boolean
    get() = this is ParentLayoutElement || this is ParentRequirementElement

/** Whether the layout walk consumes this entry without applying a modifier node. */
internal val SwingModifier.Element.isLayoutOnlyElement: Boolean
    get() =
        this is ParentDataModifier || this is ParentRequirementElement ||
            (this is ParentLayoutElement && this !is ParentLayoutNodeElement<*>)

/** Rejects an element that declares both component writes and parent layout data. */
internal fun SwingModifier.Element.requireSingleElementRole() {
    require(
        this !is ParentRequirementElement ||
            (this !is ParentLayoutElement && this !is ParentSlotElement && this !is SwingModifier.NodeElement<*, *>),
    ) {
        "${javaClass.name} is a parent requirement and cannot also be a layout element, parent data, a slot or " +
            "a SwingModifier.NodeElement."
    }
    require(this !is SwingModifier.NodeElement<*, *> || this !is ParentLayoutElement) {
        "A modifier entry cannot both write a component through SwingModifier.NodeElement and " +
            "declare layout data to its parent through ParentLayoutElement. " +
            "Split it into one entry for each responsibility."
    }
}
