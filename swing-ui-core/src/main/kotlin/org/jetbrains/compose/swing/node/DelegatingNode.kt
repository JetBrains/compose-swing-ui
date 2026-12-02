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
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.PropertyFootprint
import org.jetbrains.compose.swing.modifier.StagedProperties
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.SwingModifier.ComponentNode
import org.jetbrains.compose.swing.modifier.SwingModifier.NodeElement
import org.jetbrains.compose.swing.modifier.WriteMode
import org.jetbrains.compose.swing.modifier.WriterReplay
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.modifier.checkedTarget
import org.jetbrains.compose.swing.modifier.detachAndRemove
import org.jetbrains.compose.swing.modifier.requireSingleElementRole
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component

/**
 * Base class for component nodes that declare other nodes and parent-layout elements at their position in the modifier.
 * Its delegates reset before it and detach in reverse declaration order.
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
        val holder = checkNotNull(holder) { "The delegating node is not attached" }
        checkedTarget(element, holder.component)
        val node = element.create()
        val key = if (element.additive) null else element.key
        editDeclarations { add(ComponentNodeRecord(node, element, key, this@DelegatingNode)) }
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
        val holder = checkNotNull(holder) { "The delegating node is not attached" }
        checkedTarget(element, holder.component)
        editDeclarations { update(node, element) }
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
     * Declares [elements] as this node's delegates in the order given, replacing the elements it declared before. An
     * element whose key and class match a declared one keeps its node, which is updated when the elements differ.
     * New elements get nodes at their declared position and writes follow declaration order. Departed elements
     * detach first, in reverse order. As in a modifier chain, one non-additive key keeps its last element.
     * An incompatible target is refused after departures and before any new node attaches.
     * Do not combine with [delegate] on one node.
     */
    protected fun declareElements(elements: List<NodeElement<*, *>>) {
        editDeclarations { replaceElements(elements) }
        declarations.elementsDeclaredInCallback = declarations.collecting
    }

    /**
     * Declares layout among the delegates, replacing the layout it declared before, even if initially empty. With
     * [declareElements], the layout sits after those of the elements declared before it in the same pass that remain
     * declared; otherwise it keeps its place.
     */
    protected fun declareLayoutElements(elements: List<ParentLayoutElement>) {
        require(!elements.fastAny { it is ParentDataModifier || it is ParentLayoutNode }) {
            "Declare layout elements or layout node elements. Parent data belongs in the modifier."
        }
        editDeclarations { replaceLayout(elements, declarations.elementsDeclaredInCallback) }
    }

    private inline fun editDeclarations(edit: DelegateEntries.() -> DelegateEntries) {
        val holder = checkNotNull(holder) { "The delegating node is not attached" }
        declarations.replace(declarations.incoming.edit())
        val state = checkNotNull(holder.modifierState)
        val modifier = state.settlingModifier
        if (!declarations.collecting && !state.applyingChain && modifier != null) {
            runEveryStep(
                { holder.applyModifierDiff(modifier, declarationOnly = true) },
                { holder.owner?.deliverSnapshotChanges {} },
            )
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

/** Holds the declarations at one node's position and any replacement awaiting the chain walk. */
internal class DelegatedDeclarations {
    private var applied = DelegateEntries()
    private var pending: DelegateEntries? = null
    private var properties: StagedProperties? = null
    var collecting = false
        private set

    var elementsDeclaredInCallback = false

    val incoming: DelegateEntries get() = pending ?: applied
    val hasPending: Boolean get() = pending != null
    val hasLayout: Boolean get() = applied.hasLayout
    val hasStagedProperties: Boolean get() = properties != null

    fun replace(entries: DelegateEntries) {
        if (entries != incoming) pending = entries.takeUnless { it == applied }
    }

    fun accept(entries: DelegateEntries) {
        applied = entries
        if (pending === entries) pending = null
    }

    /** Drops the update and the properties it staged; the applied declarations stay. */
    fun discard() {
        pending = null
        properties = null
    }

    fun clear() {
        applied = DelegateEntries()
        pending = null
        properties = null
    }

    fun removeFailedRecord(record: NodeRecord<*, *>) {
        applied = applied.withoutRecord(record)
        pending = pending?.withoutRecord(record)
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
        var completed = false
        try {
            return block().also { completed = true }
        } finally {
            collecting = false
            elementsDeclaredInCallback = false
            if (!completed) {
                pending = previous
                properties = staged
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
    val hasLayout: Boolean get() = elements.fastAny { it is LayoutElements && it.values.isNotEmpty() }

    fun replaceElements(incoming: List<NodeElement<*, *>>): DelegateEntries {
        check(explicit.isEmpty()) { "Use either declareElements or delegate on one node." }
        val layout = elements.firstOrNull { it is LayoutElements }
        if (layout == null) return DelegateEntries(incoming.toList(), declarative = true)
        val preceding = elements.takeWhile { it !== layout }
        val last =
            incoming.indices.lastOrNull { index ->
                val element = incoming[index]

                fun sameDeclaration(other: SwingModifier.Element) =
                    other is NodeElement<*, *> && other.javaClass === element.javaClass &&
                        other.additive == element.additive &&
                        if (element.additive) other == element else other.key == element.key
                // An additive element is matched by occurrence: one beyond those that preceded the layout is new.
                val occurrence = if (element.additive) incoming.take(index + 1).count(::sameDeclaration) else 1
                preceding.count(::sameDeclaration) >= occurrence
            } ?: -1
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

    fun replaceLayout(
        incoming: List<ParentLayoutElement>,
        afterComponents: Boolean,
    ): DelegateEntries {
        val layout = LayoutElements(incoming.toList())
        val index = elements.indexOfFirst { it is LayoutElements }
        val ordered = elements.toMutableList()
        if (index < 0 || afterComponents) {
            if (index >= 0) ordered.removeAt(index)
            ordered.add(layout)
        } else {
            ordered[index] = layout
        }
        return copy(elements = ordered)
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
