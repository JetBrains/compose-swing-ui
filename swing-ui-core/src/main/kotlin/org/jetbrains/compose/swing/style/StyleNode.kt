// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocalMap
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.modifier.ComponentNodeType
import org.jetbrains.compose.swing.modifier.ModifierChanges
import org.jetbrains.compose.swing.modifier.ModifierNodeType
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeType
import org.jetbrains.compose.swing.modifier.PropertySlotKey
import org.jetbrains.compose.swing.modifier.RecordWriteMark
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.handDeclaredNodes
import org.jetbrains.compose.swing.modifier.runDetachLifecycleReportingCallbackFailure
import org.jetbrains.compose.swing.modifier.updateModifierNodes
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.checkParentElementsAccepted
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.node.receivesAllComponents
import org.jetbrains.compose.swing.node.restyleBelow
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component

/**
 * One component style declaration: [kind]'s default style and then [style], run against [kind]'s scope built over
 * [state].
 */
internal class StyleElement<S : ComponentStyleScope, T>(
    val kind: SwingStyleKind<S, T>,
    val style: SwingStyle<S>,
    val state: T,
) : SwingModifier.NodeElement<Component, StyleNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val restores: RestorePolicy get() = RestorePolicy.None

    override val name: String get() = "styleable"

    override val declaredValues: Map<String, Any?> get() = mapOf("style" to style, "kind" to kind, "state" to state)

    override fun create(): StyleNode = StyleNode(kind)

    override fun reuse(
        node: StyleNode,
        next: SwingModifier.NodeElement<*, *>,
    ): Boolean = !node.isStale && super.reuse(node, next)

    override fun update(node: StyleNode) {
        node.resolve(this)
    }

    override fun updateAndInvalidate(node: StyleNode): Boolean = node.resolve(this)

    /**
     * Runs the styles provided for [AllComponents] where this is the component's first declaration, then [kind]'s
     * default style and then [style], and returns the scope they ran against: [reusable], the scope of a run with this
     * kind and state, or `null` where one is built over what [base] returns. The [collector] enforces the kind's write
     * restriction only while its default runs.
     *
     * @param reusable a scope previously created for this kind and state, or `null` to create one.
     * @param collector collects declarations and enforces the default style's restrictions.
     * @param base supplies the component scope when creating a scope for this kind.
     */
    inline fun execute(
        reusable: ComponentStyleScope?,
        collector: StyleCollector,
        base: () -> NestedStyleProviderScope,
    ): ComponentStyleScope {
        // A reusable scope was built by a kind that builds only an S.
        @Suppress("UNCHECKED_CAST")
        val scope = (reusable as S?) ?: kind.scope(base(), state)
        collector.applyDefault(kind, scope)
        with(style) { scope.applyStyle() }
        return scope
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is StyleElement<*, *> && kind === other.kind && style == other.style && state === other.state)

    override fun hashCode(): Int =
        31 * (31 * System.identityHashCode(kind) + style.hashCode()) + System.identityHashCode(state)
}

/**
 * Resolves a component's style into property contributions and parent-layout declarations.
 *
 * A resolve with a style to run or a providing ancestor to read runs inside the node's observed reads, so a
 * snapshot state the style reads, including what a providing ancestor provides, resolves it again. A resolve that
 * can collect nothing builds and observes nothing.
 *
 * The node holds the nested blocks and style locals its last resolve provided to its descendants.
 */
internal class StyleNode(
    private var kind: SwingStyleKind<*, *>,
) : SwingModifier.ComponentNode<Component>() {
    internal var previousStyle: StyleNode? = null
        set(value) {
            if ((field == null) != (value == null)) isStale = true
            field = value
        }
    internal var nextStyle: StyleNode? = null

    private val componentWrites = RecordWriteMark()
    private val layoutWrites = RecordWriteMark()

    /** Runs [block], the update of the records this style declares of [nodeType], inside the write mark of those. */
    internal inline fun <R> writeRecords(
        nodeType: ModifierNodeType<*>?,
        block: (retrying: Boolean) -> R,
    ): R = (if (nodeType === ParentLayoutNodeType) layoutWrites else componentWrites).write(block)

    /**
     * Whether the last resolve read a composition local through the style. A replaced local map refreshes only
     * such a node: a change of a dynamic local the node reads already resolves it again through its observed reads.
     */
    internal var readsLocal = false
        private set

    override val refreshesOnLocalMap: Boolean get() = readsLocal

    override val holdsLocalConsumers: Boolean
        get() = readsLocal || componentReadsLocals || layoutRefreshesOnLocalMap

    private val componentReadsLocals: Boolean
        get() {
            val records = holder?.modifierState?.records ?: return false
            return records.fastFirstOrNull {
                it.isStandingFor(ComponentNodeType, this) && it.node.refreshesOnLocalMap
            } != null
        }

    /** Whether a change to an observed input invalidated the last resolution. */
    internal var isStale = false
        private set

    /** Records that the style reads a composition local on the resolve running. */
    fun readLocal() {
        readsLocal = true
    }

    /** Whether the last resolve ran under observed reads, so a resolve that reads nothing clears them once. */
    private var observed = false

    /** Whether the last resolve provided a nested style key or set a style local. Read without observation. */
    internal val providesStyles: Boolean
        get() =
            Snapshot.withoutReadObservation {
                (publication?.value ?: ProvidedStyles.Empty) !== ProvidedStyles.Empty
            }

    /** Whether the last resolve provided a style for [AllComponents]. Read without observation. */
    internal val providesAllComponents: Boolean
        get() = Snapshot.withoutReadObservation { publication?.value?.nested?.containsKey(AllComponents) == true }

    /** The parent-layout values declared by the last layout reconciliation. */
    internal var declaredLayout: List<ParentLayoutElement> = emptyList()
        private set

    /** [declaredLayout] with node declarations replaced by the shared store's retained nodes. */
    internal val layoutElements: List<ParentLayoutElement>
        get() {
            if (declaredLayout.isEmpty()) return declaredLayout
            return declaredLayout.mapNotNull {
                if (it is ParentLayoutNodeElement<*>) {
                    holder
                        ?.modifierState
                        ?.records
                        ?.get(ParentLayoutNodeType, this, it.key)
                        ?.node
                } else {
                    it
                }
            }
        }

    /** Attached layout nodes in the order declared by this style. */
    internal val layoutNodes: List<ParentLayoutNode>
        get() =
            holder
                ?.modifierState
                ?.records
                ?.mapNotNull { record ->
                    val ownsLayout = record.declaringNode === this && record.nodeType === ParentLayoutNodeType
                    if (ownsLayout && record.isAttached) {
                        ParentLayoutNodeType.typed(record).node
                    } else {
                        null
                    }
                }.orEmpty()

    /** Whether a layout slot's node reads composition locals. */
    internal val layoutRefreshesOnLocalMap: Boolean
        get() {
            val records = holder?.modifierState?.records ?: return false
            return records.fastFirstOrNull {
                it.isStandingFor(ParentLayoutNodeType, this) && it.node.refreshesOnLocalMap
            } != null
        }

    /** The style element of the last resolve. */
    private var ownStyle: StyleElement<*, *>? = null

    /** The scope of [ownStyle]'s kind and state, built over the collector of the composition this node is in. */
    private var kindScope: ComponentStyleScope? = null

    /** The scope of the last resolve where [element] has its kind and state; `null` where one must be built. */
    fun reusableScope(element: StyleElement<*, *>): ComponentStyleScope? {
        val own = ownStyle ?: return null
        return if (own.kind === element.kind && own.state === element.state) kindScope else null
    }

    /** The value descendants observe; null until this node first publishes a nested style or local. */
    private var publication: MutableState<ProvidedStyles>? = null

    /** The local map is observed only by styles that read a local from this node's context. */
    private var localMapState: MutableState<CompositionLocalMap>? = null

    /**
     * The composition locals at this node, observed when a nested style reads them. The first read uses the
     * holder's current map; writes update the observed map only after that first read.
     */
    var localMap: CompositionLocalMap
        get() {
            val map =
                localMapState ?: mutableStateOf(checkNotNull(holder).compositionLocalMap).also { localMapState = it }
            return map.value
        }
        set(value) {
            localMapState?.value = value
        }

    /** The nested blocks and locals this node provides, read as a descendant resolves. */
    val providedStyles: ProvidedStyles get() = publication?.value ?: ProvidedStyles.Empty

    override fun onAttach() {
        val holder = checkNotNull(holder)
        requireKindTarget(kind, holder.component)
        // A style added to a node that has children already reaches them.
        if (holder.children.isNotEmpty()) {
            holder.restyleBelow()
        }
    }

    /** Resolves [element] against the component's style providers and observed inputs. */
    fun resolve(element: StyleElement<*, *>): Boolean {
        val holder = checkNotNull(holder) { "Node is not attached" }
        kind = element.kind
        requireKindTarget(kind, holder.component)
        val owner = checkNotNull(holder.owner) { "Node is not attached to a composition" }
        if (!isStale && !readsLocal && element == ownStyle) return false
        readsLocal = false
        val collected =
            if (element.collectsNothingUnder(holder)) {
                if (observed) owner.snapshotObserver.clear(this)
                observed = false
                null
            } else {
                observed = true
                collectObserved(owner.styleCollector, element, holder)
            }
        isStale = false
        ownStyle = null
        return try {
            Snapshot.withoutReadObservation {
                applyCollected(element, collected, publication?.value ?: ProvidedStyles.Empty)
            }
        } finally {
            collected?.release()
        }
    }

    /**
     * Provides [element], what it [provides] and the [scope] it ran against. A state is written only where it
     * changes, so an equal resolve resolves no descendant again.
     *
     * @param element the successfully resolved declaration.
     * @param scope the scope used for this resolve, or `null` when no style ran.
     * @param provides the nested styles and locals descendants may consume.
     */
    internal fun updateProvidedStyles(
        element: StyleElement<*, *>,
        scope: ComponentStyleScope?,
        provides: ProvidedStyles,
    ) {
        ownStyle = element
        kindScope = scope
        val before = providesStyles
        val beforeAll = providesAllComponents
        val state = publication
        if (state == null) {
            if (provides !== ProvidedStyles.Empty) {
                publication = mutableStateOf(provides)
            }
        } else if (state.value !== provides) {
            state.value = provides
        }
        val after = provides !== ProvidedStyles.Empty
        // Descendants that resolved before this node published anything, or AllComponents, have not observed it yet.
        if (before != after || beforeAll != providesAllComponents) holder?.restyleBelow()
    }

    override fun onReset() {
        val records = holder?.modifierState?.records ?: return
        records.fastForEach { if (it.isStandingFor(ComponentNodeType, this)) it.node.reset() }
        records.fastForEach { if (it.isStandingFor(ParentLayoutNodeType, this)) it.node.reset() }
    }

    /** Marks this style stale and, when requested, resolves it against its current ancestors. */
    fun restyle(replay: Boolean = true) {
        isStale = true
        if (replay && isAttached) holder?.modifierState?.refreshLocalConsumer(this)
    }

    /**
     * Detaches every slot and clears what this node provided, even when a step throws. Property slots keep their
     * nodes across moves. The next resolve attaches the declared property slots again in declared order.
     * Layout declarations rebuild against the new parent on that resolve. A style its holder's modifier drops
     * declares the holder's layout again without it; a style detached as the whole modifier comes apart only
     * withdraws its detached layout nodes from what the host last received.
     * The first failure propagates, with the later ones suppressed on it.
     */
    override fun onDetach() {
        val diagnostics = holder?.owner?.diagnostics
        var failure: Throwable? = null
        val records = holder?.modifierState?.records
        records?.fastForEachReversed {
            if (it.isStandingFor(ComponentNodeType, this) && it.node.isAttached) {
                failure = collectFailure(failure) { it.runDetachLifecycleReportingCallbackFailure(diagnostics) }
            }
        }
        val departingLayout = records?.attachedLayoutNodes(this)
        departingLayout?.fastForEach {
            failure = collectFailure(failure) { it.runDetachLifecycleReportingCallbackFailure(diagnostics) }
        }
        records?.fastForEachReversed {
            if (it.isStandingFor(ComponentNodeType, this) && it.node.isAttached) {
                failure = collectFailure(failure) { it.node.detach() }
            }
        }
        departingLayout?.fastForEach { failure = collectFailure(failure) { it.node.detach() } }
        if (departingLayout != null) failure = collectFailure(failure) { holder?.handDeclaredNodes() }
        if (declaredLayout.isNotEmpty()) {
            failure =
                collectFailure(failure) {
                    val styled = holder
                    if (styled != null && styled.owner?.updateBatch?.diffingState === styled.modifierState) {
                        styled.declaration.restateStyleLayout(this) {
                            declaredLayout = emptyList()
                            false
                        }
                    } else {
                        declaredLayout = emptyList()
                        styled?.declaration?.withdrawLayoutNodes()
                    }
                }
        }
        declaredLayout = emptyList()
        records?.clear(ParentLayoutNodeType, this)
        observed = false
        // Clears what this node provided, so every descendant that read it resolves again.
        failure =
            collectFailure(failure) {
                val provides = providesStyles
                ownStyle = null
                kindScope = null
                publication?.value = ProvidedStyles.Empty
                if (provides) holder?.restyleBelow()
            }
        failure?.let { throw it }
    }

    /**
     * Reconciles layout nodes while publishing the incoming declaration even after a failed update.
     *
     * @param holder the component declaring the layout elements to its parent.
     * @param declared the replacement layout declarations in write order.
     */
    internal fun declareLayout(
        holder: SwingNodeHolder<*>,
        declared: List<ParentLayoutElement>,
    ): Boolean {
        val elements =
            when (declared.size) {
                0 -> emptyList()
                1 -> listOf(declared[0])
                else -> Array(declared.size) { declared[it] }.asList()
            }
        holder.checkDeclaredPlacement(null, elements)
        holder.declaration.checkParentElementsAccepted(elements)
        val previousNodes = layoutNodes
        var changes = ModifierChanges.None
        holder.declaration.restateStyleLayout(this) {
            try {
                changes =
                    holder.updateModifierNodes(
                        elements.filterIsInstance<ParentLayoutNodeElement<*>>(),
                        this,
                        ParentLayoutNodeType,
                    )
            } finally {
                declaredLayout = elements
            }
            changes.parentLayoutUpdated
        }
        return changes.needsDeclaredNodes || previousNodes != layoutNodes
    }
}

private fun List<NodeRecord<*, *>>.attachedLayoutNodes(style: StyleNode): List<NodeRecord<*, *>>? {
    if (fastFirstOrNull { it.isStandingFor(ParentLayoutNodeType, style) && it.node.isAttached } == null) return null
    val departing = ArrayList<NodeRecord<*, *>>()
    fastForEachReversed { record ->
        if (record.isStandingFor(ParentLayoutNodeType, style) && record.node.isAttached) departing.add(record)
    }
    return departing
}

/** Collects [element] with [collector], recording the reads so a change of one resolves it again. */
private fun StyleNode.collectObserved(
    collector: StyleCollector,
    element: StyleElement<*, *>,
    holder: SwingNodeHolder<*>,
): StyleCollection {
    var collected: StyleCollection? = null
    // From the publisher above, so a provider never receives its own nested styles.
    observeReads(OnStyleReadChanged) { collected = collector.collect(this, element, holder.publisherAbove) }
    return checkNotNull(collected) { "The observed collect did not run" }
}

/**
 * Whether resolving this element yields nothing: no style to run, a default that only nests, no key to apply. The
 * unstyled declaration applies only [AllComponents], so it yields nothing unless an ancestor provides that key.
 */
internal fun StyleElement<*, *>.collectsNothingUnder(holder: SwingNodeHolder<*>): Boolean =
    if (this === UnstyledComponent) {
        !holder.receivesAllComponents
    } else {
        style === SwingStyle && kind.defaultAppliesOnlyNestedStyles && holder.publisherAbove == null
    }

/** The one callback every observed style resolve shares, so the observer keeps a single scope map for them. */
private val OnStyleReadChanged: (StyleNode) -> Unit = { node ->
    node.restyle(replay = false)
    val holder = node.holder
    val batch = holder?.owner?.updateBatch
    if (holder != null && batch != null && holder.modifierState?.finished != false) {
        batch.holdForRestyle(holder)
    } else {
        node.restyle()
    }
}

/** The nested blocks and style locals a node provides. Each key's blocks are observed independently. */
internal class ProvidedStyles private constructor(
    val nested: Map<NestedStyleKey<*>, MutableState<List<SwingStyle<ComponentStyleScope>>>>,
    val locals: Map<PropertySlotKey, ProvidedLocal>,
) {
    companion object {
        /** Provides no nested styles or style locals. */
        val Empty = ProvidedStyles(emptyMap(), emptyMap())

        /**
         * Publishes [nested] and [locals], reusing [previous]'s state for retained keys and updating their styles.
         * Returns [previous] when its keys and locals are unchanged, or [Empty] when both inputs are empty.
         */
        fun of(
            nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>>,
            locals: Map<PropertySlotKey, ProvidedLocal>,
            previous: ProvidedStyles,
        ): ProvidedStyles {
            if (nested.isEmpty() && locals.isEmpty()) return Empty
            val sameKeys = previous.nested.keys == nested.keys
            val sameLocals = previous.locals == locals
            val blocks =
                if (sameKeys) {
                    previous.nested
                } else {
                    nested.mapValues { (key, styles) -> previous.nested[key] ?: mutableStateOf(styles.toList()) }
                }
            for ((key, styles) in nested) {
                val state = blocks.getValue(key)
                if (state.value != styles) state.value = styles.toList()
            }
            return if (sameKeys && sameLocals) {
                previous
            } else {
                ProvidedStyles(blocks, if (sameLocals) previous.locals else LinkedHashMap(locals))
            }
        }
    }
}

/**
 * Applies collected property and layout declarations before publishing styles to descendants.
 *
 * @param element the declaration to retain after a successful apply.
 * @param collected the resolved declarations, or `null` when no style ran.
 * @param previous the previously published styles whose unchanged values may be retained.
 */
private fun StyleNode.applyCollected(
    element: StyleElement<*, *>,
    collected: StyleCollection?,
    previous: ProvidedStyles,
): Boolean {
    val holder = checkNotNull(holder)
    val state = checkNotNull(holder.modifierState)
    val properties = collected?.properties.orEmpty()
    val layoutElements = collected?.layoutElements.orEmpty()
    var invalidates = holder.updateModifierNodes(properties, this, ComponentNodeType).needsDeclaredNodes
    val declaresLayout =
        declaredLayout.isNotEmpty() ||
            layoutElements.isNotEmpty() ||
            ParentLayoutNodeType.hasRecords(state.records, this)
    if (declaresLayout && declareLayout(holder, layoutElements)) invalidates = true
    val provides =
        if (collected == null) {
            ProvidedStyles.Empty
        } else {
            ProvidedStyles.of(collected.nested, collected.locals, previous)
        }
    updateProvidedStyles(element, collected?.scope, provides)
    return invalidates
}
