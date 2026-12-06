// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.modifier.ComponentNodeRecord
import org.jetbrains.compose.swing.modifier.DeclaredPropertyUpdate
import org.jetbrains.compose.swing.modifier.DemandProbe
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.PropertyFootprint
import org.jetbrains.compose.swing.modifier.StagedProperties
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.SwingModifier.ComponentNode
import org.jetbrains.compose.swing.modifier.SwingModifier.NodeElement
import org.jetbrains.compose.swing.modifier.UnneededElement
import org.jetbrains.compose.swing.modifier.WriteMode
import org.jetbrains.compose.swing.modifier.WriterReplay
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.modifier.checkedTarget
import org.jetbrains.compose.swing.modifier.claimOccurrences
import org.jetbrains.compose.swing.modifier.declaredElement
import org.jetbrains.compose.swing.modifier.detachAndRemove
import org.jetbrains.compose.swing.modifier.recordRepeated
import org.jetbrains.compose.swing.modifier.requireSingleElementRole
import org.jetbrains.compose.swing.modifier.settleDelegateDeclarations
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFilter
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastForEachReversed
import org.jetbrains.compose.swing.util.fastMap
import java.awt.Component

/**
 * Base class for component nodes that declare other nodes and parent-layout elements at their position in the modifier.
 * Its own properties apply before its delegates, which apply in declaration order. Delegates reset before this
 * node and detach in reverse declaration order.
 *
 * When a component moves to another composition, retained delegates reattach with any replacement declarations
 * from the delegator. Layout declared in a callback survives the move when the delegator keeps that declaration.
 */
public open class DelegatingNode<T : Component> : ComponentNode<T>() {
    internal final override val delegatingNode: DelegatingNode<*> get() = this

    internal val declarations = DelegatedDeclarations()

    /** Declarations to release after the delegate callbacks finish, or `null` outside detach. */
    internal var delegatesToReleaseOnDetach: List<ComponentNodeRecord<*, *>>? = null

    /**
     * Declares [element] while this node is attached and returns its node. The component must satisfy the element's
     * target type. The delegate's first update follows this node's own property declarations.
     * Use [updateDelegate] when a delegate already occupies the key.
     */
    protected fun <C : Component, N : ComponentNode<C>> delegate(element: NodeElement<C, N>): N {
        element.requireSingleElementRole()
        val holder = declarationHolder()
        checkedTarget(element, holder.component)
        val node = element.create()
        val key = if (element.additive) null else element.key
        editDeclarations(holder) { add(ComponentNodeRecord(node, element, key, this@DelegatingNode)) }
        return node
    }

    /**
     * Updates [node] with the same element class and [NodeElement.additive] setting that created it.
     * A non-additive delegate also keeps its [NodeElement.key].
     * The node keeps its declaration position. A changed writer also reapplies later property writers.
     *
     * A delegate stays in its slot when you omit its update.
     */
    protected fun <C : Component, N : ComponentNode<C>> updateDelegate(
        node: N,
        element: NodeElement<C, N>,
    ) {
        element.requireSingleElementRole()
        val holder = declarationHolder()
        checkedTarget(element, holder.component)
        editDeclarations(holder) { update(node, element) }
    }

    /**
     * Detaches [node] and releases its declaration. During this node's detach, [node] keeps its place in the
     * reverse declaration order and its declaration is released after the delegates detach.
     */
    protected fun undelegate(node: SwingModifier.Node) {
        val pendingRelease = delegatesToReleaseOnDetach
        if (pendingRelease != null) {
            val record = records.firstOrNull { it.node === node }
            require(record is ComponentNodeRecord<*, *>) { "The node is not a component delegate of this node" }
            delegatesToReleaseOnDetach = pendingRelease + record
        } else {
            editDeclarations { remove(node) }
        }
    }

    /**
     * Replaces this node's component declarations in the given order. Within this node, an element with the
     * same key and class keeps its node. Unequal elements update their nodes, and equal elements skip the update.
     * An element that needs no node holds none once any retiring node is idle.
     *
     * Departed delegates detach first, in reverse order. A refused target fails the declaration before any new
     * delegate attaches. Departed delegates stay detached. Supply a valid declaration to recover.
     *
     * Do not combine with [delegate] on one node.
     */
    protected fun declareElements(elements: List<NodeElement<*, *>>) {
        editDeclarations { replaceElements(elements) }
        declarations.elementsDeclaredInCallback = declarations.collecting
    }

    /**
     * Declares layout among the delegates. An empty list reserves its position. `null` withdraws the declaration and
     * its position. With [declareElements], the layout sits after the elements declared before it in the same pass
     * that remain declared. Otherwise it keeps its place.
     *
     * @param elements the layout elements to declare, or `null` to withdraw the declaration.
     */
    protected fun declareLayoutElements(elements: List<ParentLayoutElement>?) {
        require(elements?.fastAny { it is ParentDataModifier || it is ParentLayoutNode } != true) {
            "Declare layout elements or layout node elements. Parent data belongs in the modifier."
        }
        val holder = declarationHolder()
        editDeclarations(holder) {
            val next =
                if (elements == null) {
                    withoutLayout()
                } else {
                    replaceLayout(elements, declarations.elementsDeclaredInCallback)
                }
            if (holder.declaration.hasRefusedLayout(this@DelegatingNode) &&
                next.elements.firstOrNull { it is LayoutElements } ==
                declarations.applied.elements.firstOrNull { it is LayoutElements }
            ) {
                holder.declaration.markLayoutDirty()
            }
            next
        }
    }

    /**
     * Registers [block] to run once after this node's properties, delegates, and layout apply to its modifier.
     * Ordinary Swing installation and the parent's initial layout registration can fail after [block] runs.
     * Call while declaring them. Callbacks run in registration order, with a nested delegator's callbacks before
     * the enclosing node's. A failure during declaration application skips its pending callbacks. Core reports inline
     * callback failures to the thread's uncaught-exception handler. A callback that throws is not retried.
     * When a changed virtual group defers layout, dependent callbacks run after the group publishes that layout.
     * Keep this node's delegate and layout declarations fixed during its callbacks.
     */
    protected fun afterDeclarationsApply(block: () -> Unit) {
        check(declarations.collecting) { "A declaration callback must be staged while collecting declarations" }
        declarations.stageCompletion(block)
    }

    /**
     * Called synchronously when Core refuses a delegate or layout declaration owned by this node. Departed delegates
     * have detached and pending work and completions have been discarded. A combined layout failure notifies each
     * owner whose layout change Core discarded. Property writes that preceded a layout refusal remain applied.
     */
    protected open fun onDeclarationsRefused() {}

    internal fun notifyDeclarationsRefused() = onDeclarationsRefused()

    private fun declarationHolder(): SwingNodeHolder<*> {
        val holder = checkNotNull(holder) { "The delegating node is not attached" }
        val groups = holder.owner?.updateBatch?.changedGroups
        check(groups?.completing !== this) {
            "A declaration callback cannot change delegates or layout"
        }
        return holder
    }

    private inline fun editDeclarations(
        holder: SwingNodeHolder<*> = declarationHolder(),
        edit: DelegateEntries.() -> DelegateEntries,
    ) {
        declarations.replace(declarations.incoming.edit())
        val state = checkNotNull(holder.modifierState)
        val modifier = state.settlingModifier
        if (!declarations.collecting && !state.applyingChain && modifier != null) {
            val owner = holder.owner
            val batch = owner?.updateBatch
            if (batch != null && holder.installation == null && batch.changedGroups.isPublishingFor(holder)) {
                batch.observedChanges.enqueue(
                    object : ObservedChange {
                        override val holder = holder

                        override fun run() {
                            if (holder.owner === owner && holder.installation != null) {
                                holder.settleDelegateDeclarations()
                            }
                        }
                    },
                )
            } else {
                runEveryStep(
                    { holder.applyModifierDiff(modifier, declarationOnly = true) },
                    { holder.owner?.deliverSnapshotChanges {} },
                )
            }
        }
    }

    internal val records: List<NodeRecord<*, *>>
        get() =
            holder
                ?.modifierState
                ?.records
                ?.standing(null, this)
                .orEmpty()

    override val holdsLocalConsumers: Boolean
        get() = super.holdsLocalConsumers || hasDelegate { it.isAttached && it.node.holdsLocalConsumers }

    override val holdsDeclaredNodes: Boolean
        get() = hasDelegate { it.isAttached && (it.key == null || it.node.holdsDeclaredNodes) }

    internal inline fun hasDelegate(matches: (NodeRecord<*, *>) -> Boolean): Boolean =
        holder?.modifierState?.records?.fastAny { it.isStandingFor(null, this) && matches(it) } == true
}

/** Whether each declared element is the very instance of [other], so a record never keeps a stale equal one. */
private fun DelegateEntries.sameInstances(other: DelegateEntries): Boolean {
    elements.fastForEachIndexed { index, element ->
        if (element !is LayoutElements && element !== other.elements[index]) return false
    }
    return true
}

/** Holds the declarations at one node's position and any replacement awaiting the chain walk. */
internal class DelegatedDeclarations {
    var applied = DelegateEntries.Empty
        private set
    private var pending: DelegateEntries? = null
    private var properties: StagedProperties? = null
    private var completions: List<() -> Unit>? = null
    var collecting = false
        private set

    var elementsDeclaredInCallback = false

    val incoming: DelegateEntries get() = pending ?: applied

    val forExpansion: DelegateEntries?
        get() = incoming.takeIf { it.hasEffectiveElements || hasPending || hasCompletion }

    val hasPending: Boolean get() = pending != null
    val hasCompletion: Boolean get() = completions != null

    val hasLayout: Boolean get() = applied.hasLayout
    val hasStagedProperties: Boolean get() = properties != null
    val hasStagedWork: Boolean get() = hasPending || hasCompletion || hasStagedProperties

    fun replace(entries: DelegateEntries) {
        if (entries != incoming || !entries.sameInstances(incoming)) {
            pending = if (entries == applied && entries.sameInstances(applied) && !hasCompletion) null else entries
        }
    }

    fun stageCompletion(block: () -> Unit) {
        completions = completions?.plus(block) ?: listOf(block)
        if (pending == null) pending = applied
    }

    inline fun complete(
        flushLayout: () -> Unit,
        run: (List<() -> Unit>) -> Unit,
    ) {
        val blocks = completions ?: return
        if (hasPending) return
        flushLayout()
        completions = null
        run(blocks)
        check(!hasPending) { "A declaration callback cannot change delegates or layout" }
    }

    fun acceptEmpty() {
        val entries = pending ?: return
        if (!applied.hasEffectiveElements && !entries.hasEffectiveElements) accept(entries)
    }

    fun accept(
        entries: DelegateEntries,
        demand: List<DemandProbe> = emptyList(),
    ) {
        if (entries.demand !== demand) entries.demand = demand
        applied = entries
        if (pending === entries) pending = null
    }

    /** Drops the update and the properties it staged; the applied declarations stay. */
    fun discard() {
        pending = null
        properties = null
        completions = null
    }

    fun clear() {
        applied = DelegateEntries.Empty
        discard()
    }

    fun removeFailedRecord(
        record: NodeRecord<*, *>,
        rejectedReplacement: Boolean = false,
    ) {
        if (rejectedReplacement) {
            applied = applied.withoutDeparted(record)
        } else {
            applied = applied.withoutRecord(record)
            pending = pending?.withoutRecord(record)
        }
    }

    fun stage(staged: StagedProperties) {
        properties = properties?.replacedBy(staged) ?: staged
    }

    /**
     * Nested calls join the outer collection, which owns rollback if its block throws.
     */
    fun collect(block: () -> Boolean): Boolean {
        if (collecting) return block()
        collecting = true
        val previous = pending
        val staged = properties
        val afterApply = completions
        var completed = false
        try {
            return block().also { completed = true }
        } finally {
            collecting = false
            elementsDeclaredInCallback = false
            if (!completed) {
                pending = previous
                properties = staged
                completions = afterApply
            }
        }
    }

    fun flush(
        node: DelegatingNode<*>,
        replay: WriterReplay,
        within: PropertyFootprint?,
    ) {
        if (hasPending) return
        val staged = properties ?: return
        val table = checkNotNull(node.propertyDeclarations)
        properties = null
        val footprint = staged.footprint ?: within
        val mode =
            when {
                footprint != null -> WriteMode.ReuseEqual
                replay.mode(writer = true).rewritesEqual -> WriteMode.RewriteEqual
                else -> staged.mode
            }
        val written = DeclaredPropertyUpdate.withTable(table) { it.resolveStaged(staged.elements, mode, footprint) }
        if (written && footprint == null) replay.include(true)
    }
}

/** A delegating node's component and layout declarations in declaration order. */
internal data class DelegateEntries(
    val elements: List<SwingModifier.Element> = emptyList(),
    val explicit: List<ComponentNodeRecord<*, *>> = emptyList(),
    val declarative: Boolean = false,
) {
    companion object {
        val Empty = DelegateEntries()
        private val EmptyDeclarative = DelegateEntries(declarative = true)
        private val EmptyLayoutElements = listOf(LayoutElements(emptyList()))
        private val EmptyLayout = DelegateEntries(EmptyLayoutElements)
        private val EmptyDeclarativeLayout = DelegateEntries(EmptyLayoutElements, declarative = true)
    }

    var demand: List<DemandProbe> = emptyList()

    val hasLayout: Boolean get() = elements.fastAny { it is LayoutElements && it.values.isNotEmpty() }
    val hasEffectiveElements: Boolean get() = elements.fastAny { it !is LayoutElements || it.values.isNotEmpty() }

    fun replaceElements(incoming: List<NodeElement<*, *>>): DelegateEntries {
        check(explicit.isEmpty()) { "Use either declareElements or delegate on one node." }
        val layout = elements.firstOrNull { it is LayoutElements }
        if (layout == null) {
            return if (incoming.isEmpty()) EmptyDeclarative else DelegateEntries(incoming.toList(), declarative = true)
        }
        val preceding = elements.takeWhile { it !== layout }
        val last = lastPrecedingElementIndex(incoming, preceding)
        val ordered =
            buildList {
                if (last < 0) add(layout)
                incoming.fastForEachIndexed { index, element ->
                    add(element)
                    if (index == last) add(layout)
                }
            }
        return DelegateEntries(ordered, declarative = true)
    }

    private fun lastPrecedingElementIndex(
        incoming: List<NodeElement<*, *>>,
        preceding: List<SwingModifier.Element>,
    ): Int {
        val precedingOccurrences = claimOccurrences(preceding)
        val incomingOccurrences = claimOccurrences(incoming)
        return incoming.indices.lastOrNull { index ->
            val element = incoming[index]

            fun sameDeclaration(other: SwingModifier.Element) =
                other is NodeElement<*, *> && other.javaClass === element.javaClass &&
                    other.additive == element.additive && other.recordRepeated == element.recordRepeated &&
                    if (element.additive) other == element else other.key == element.key
            if (element.recordRepeated) {
                val occurrence = incomingOccurrences?.get(index) ?: 0
                preceding.fastForEachIndexed { precedingIndex, other ->
                    if (sameDeclaration(other) && (precedingOccurrences?.get(precedingIndex) ?: 0) == occurrence) {
                        return@lastOrNull true
                    }
                }
                false
            } else {
                val occurrence = if (element.additive) incoming.take(index + 1).count(::sameDeclaration) else 1
                preceding.count(::sameDeclaration) >= occurrence
            }
        } ?: -1
    }

    fun replaceLayout(
        incoming: List<ParentLayoutElement>,
        afterComponents: Boolean,
    ): DelegateEntries {
        val index = elements.indexOfFirst { it is LayoutElements }
        val emptyReplacement =
            when {
                incoming.isNotEmpty() -> null
                elements.isNotEmpty() && (index != 0 || elements.size != 1) -> null
                declarative -> EmptyDeclarativeLayout
                else -> EmptyLayout
            }
        if (emptyReplacement != null) return emptyReplacement
        val layout = LayoutElements(incoming.toList())
        val ordered = elements.toMutableList()
        if (index < 0 || afterComponents) {
            if (index >= 0) ordered.removeAt(index)
            ordered.add(layout)
        } else {
            ordered[index] = layout
        }
        return copy(elements = ordered)
    }

    fun withoutLayout(): DelegateEntries {
        val index = elements.indexOfFirst { it is LayoutElements }
        return when {
            index < 0 -> this
            elements.size == 1 -> if (declarative) EmptyDeclarative else Empty
            else -> copy(elements = elements.toMutableList().also { it.removeAt(index) })
        }
    }

    fun add(record: ComponentNodeRecord<*, *>): DelegateEntries {
        check(!declarative) { "Use either declareElements or delegate on one node." }
        val replaced =
            explicit.indexOfFirst { existing ->
                if (record.key == null) {
                    existing.key == null && existing.isStanding && !existing.isAttached &&
                        NodeRecord.canUpdate(existing, record.element)
                } else {
                    existing.key == record.key
                }
            }
        if (replaced < 0) return DelegateEntries(elements + record.element, explicit + record)
        val previous = explicit[replaced]
        require(previous.isStanding && !previous.isAttached) {
            "A delegate with this key is already declared. Call updateDelegate to change it."
        }
        return DelegateEntries(
            elements.toMutableList().also { it[elementIndex(replaced)] = record.element },
            explicit.toMutableList().also { it[replaced] = record },
        )
    }

    fun update(
        node: SwingModifier.Node,
        element: NodeElement<*, *>,
    ): DelegateEntries {
        val position = indexOf(node)
        val record = explicit[position]
        require(
            NodeRecord.canUpdate(record, element) && (record.key == null) == element.additive &&
                (record.key == null || record.key == element.key),
        ) { "A delegate requires an element of its original class and identity" }
        return copy(elements = elements.toMutableList().also { it[elementIndex(position)] = element })
    }

    fun remove(node: SwingModifier.Node): DelegateEntries = removeAt(indexOf(node))

    private fun removeAt(position: Int): DelegateEntries =
        DelegateEntries(
            elements.toMutableList().also { it.removeAt(elementIndex(position)) },
            explicit.toMutableList().also { it.removeAt(position) },
        )

    fun withoutRecord(record: NodeRecord<*, *>): DelegateEntries {
        val position = explicit.indexOfFirst { it === record }
        return if (position < 0) this else removeAt(position)
    }

    private fun indexOf(node: SwingModifier.Node): Int =
        explicit.indexOfFirst { it.node === node }.also {
            require(it >= 0) { "The node is not a component delegate of this node" }
        }

    private fun elementIndex(position: Int): Int {
        var next = 0
        return elements.indexOfFirst { it is NodeElement<*, *> && next++ == position }
    }
}

private fun DelegateEntries.withoutDeparted(record: NodeRecord<*, *>): DelegateEntries {
    val element = record.element
    val remaining =
        when {
            element is ParentLayoutElement -> {
                val remaining =
                    elements.fastMap { entry ->
                        if (entry is LayoutElements) {
                            LayoutElements(
                                entry.values.fastFilter { it !== element },
                            )
                        } else {
                            entry
                        }
                    }
                copy(elements = remaining)
            }

            !declarative -> {
                withoutRecord(record)
            }

            record.repeated -> {
                withoutRepeated(record as ComponentNodeRecord<*, *>)
            }

            record.key != null -> {
                val remaining =
                    elements.fastFilter {
                        val declared = it.declaredElement()
                        declared == null || declared.additive || declared.repeats || declared.key != record.key
                    }
                copy(elements = remaining)
            }

            else -> {
                val position = elements.indexOfLast { it === element }
                if (position < 0) this else copy(elements = elements.toMutableList().also { it.removeAt(position) })
            }
        }
    if (remaining !== this && demand.isNotEmpty()) remaining.demand = demand.withoutDemandFor(record)
    return remaining
}

private fun List<DemandProbe>.withoutDemandFor(record: NodeRecord<*, *>): List<DemandProbe> =
    if (record is ComponentNodeRecord<*, *>) fastFilter { !it.matches(record.element, record.occurrence) } else this

private fun DelegateEntries.withoutRepeated(record: ComponentNodeRecord<*, *>): DelegateEntries {
    var occurrence = 0
    val position =
        elements.indexOfFirst {
            val element = it.declaredElement()
            element != null && !element.additive && element.repeats && element.key == record.key &&
                occurrence++ == record.occurrence
        }
    // Keep the occurrence of later live delegates until the owner supplies a new list.
    return if (position < 0) {
        this
    } else {
        copy(elements = elements.toMutableList().also { it[position] = UnneededElement(record.element) })
    }
}

/** The layout declarations occupy one place even when their list is empty. */
internal data class LayoutElements(
    val values: List<ParentLayoutElement>,
) : SwingModifier.Element

/** Runs every delegate's detach callback while its siblings and delegator are still attached. */
internal fun DelegatingNode<*>.detachDelegateLifecycles(
    diagnostics: SwingCompositionDiagnostics?,
    reportCallbackFailure: Boolean,
) {
    delegatesToReleaseOnDetach = emptyList()
    var failure: Throwable? = null
    records.fastForEachReversed { record ->
        if (record.isAttached && !record.pendingAttach) {
            failure = collectFailure(failure) { record.runDetachLifecycle(diagnostics, reportCallbackFailure) }
        }
    }
    failure?.let { throw it }
}

internal fun DelegatingNode<*>.detachDelegates() {
    val stateRecords = holder?.modifierState?.records
    var failure: Throwable? = null
    try {
        records.fastForEachReversed { record ->
            if (record.isAttached) failure = collectFailure(failure) { record.node.detach() }
        }
        delegatesToReleaseOnDetach?.fastForEach { record ->
            if (record.isStanding && !record.isAttached) {
                failure = collectFailure(failure) { stateRecords?.detachAndRemove(record, diagnostics = null) }
            }
        }
    } finally {
        delegatesToReleaseOnDetach = null
    }
    failure?.let { throw it }
}
