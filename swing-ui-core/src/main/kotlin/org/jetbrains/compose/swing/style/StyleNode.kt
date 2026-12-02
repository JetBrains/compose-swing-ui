// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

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
import org.jetbrains.compose.swing.modifier.ModifierPositions
import org.jetbrains.compose.swing.modifier.NodeRecord
import org.jetbrains.compose.swing.modifier.ParentLayoutNodeType
import org.jetbrains.compose.swing.modifier.PropertySlotKey
import org.jetbrains.compose.swing.modifier.RecordWriteMark
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.handDeclaredNodes
import org.jetbrains.compose.swing.modifier.runDetachLifecycleReportingCallbackFailure
import org.jetbrains.compose.swing.modifier.updateModifierNodes
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.NodeAttachScope
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.checkParentElementsAccepted
import org.jetbrains.compose.swing.node.invalidateBelow
import org.jetbrains.compose.swing.node.invalidateDemandBelow
import org.jetbrains.compose.swing.node.visitAncestorNodes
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
    // The kind's required type is a Component subclass, and targetType is only read to test and cast components
    // against it, so the widened Class<Component> never receives a value that is not an instance of the real type.
    @Suppress("UNCHECKED_CAST")
    override val targetType: Class<Component> get() = kind.requiredType as Class<Component>

    override val restores: RestorePolicy get() = RestorePolicy.None

    override val name: String get() = "styleable"

    override val declaredValues: Map<String, Any?> get() = mapOf("style" to style, "kind" to kind, "state" to state)

    override fun NodeAttachScope.needsNode(): Boolean =
        this@StyleElement === UnstyledComponent.element || style !== SwingStyle || !kind.defaultAppliesOnlyNestedStyles

    override fun create(): StyleNode = StyleNode()

    override fun reuse(
        node: StyleNode,
        next: SwingModifier.NodeElement<*, *>,
    ): Boolean = !node.resolutionFailed && super.reuse(node, next)

    override fun update(node: StyleNode) {
        node.update(this)
    }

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

/** Resolves styles and provides their declarations to the component and its descendants. */
internal class StyleNode :
    SwingModifier.ComponentNode<Component>(),
    CompositionLocalConsumerModifierNode,
    TraversableNode {
    override val traverseKey: Class<StyleNode> get() = StyleNode::class.java

    internal var previousStyle: StyleNode? = null
        set(value) {
            if ((field == null) != (value == null)) markDirty()
            field = value
        }
    internal var nextStyle: StyleNode? = null

    /** Positions of component elements while this style has declarations that do not need a node. */
    internal var componentPositions: ModifierPositions? = null

    private val componentWrites = RecordWriteMark()
    private val layoutWrites = RecordWriteMark()

    /** Runs [block], the update of the records this style declares of [nodeType], inside the write mark of those. */
    internal inline fun <R> writeRecords(
        nodeType: ModifierNodeType<*>?,
        block: (retrying: Boolean) -> R,
    ): R = (if (nodeType === ParentLayoutNodeType) layoutWrites else componentWrites).write(block)

    private var element: StyleElement<*, *>? = null

    var needsResolution = false
        private set

    var resolutionFailed = false
        private set

    fun markDirty() {
        needsResolution = true
    }

    fun update(element: StyleElement<*, *>) {
        this.element = element
        markDirty()
    }

    /** Whether the last resolve provided a nested style key or set a style local. Read without observation. */
    internal val providesStyles: Boolean
        get() =
            Snapshot.withoutReadObservation {
                (publication?.value ?: ProvidedStyles.Empty) !== ProvidedStyles.Empty
            }

    internal val canBecomeDormant: Boolean
        get() = element?.let { it.style === SwingStyle && it.kind.defaultAppliesOnlyNestedStyles } == true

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

    /** The nested blocks and locals this node provides, read as a descendant resolves. */
    val providedStyles: ProvidedStyles get() = publication?.value ?: ProvidedStyles.Empty

    /** Resolves this declaration before its property nodes contribute in modifier order. */
    fun resolveContribution() {
        val element = element?.takeIf { needsResolution && isAttached } ?: return
        val holder = checkNotNull(holder) { "Node is not attached" }
        val owner = requireOwner()
        needsResolution = false
        val failure =
            collectFailure(null) {
                val collected = collectObserved(owner.styleCollector, element)
                try {
                    Snapshot.withoutReadObservation {
                        val previous = publication?.value ?: ProvidedStyles.Empty
                        ownStyle = null
                        val invalidates = applyCollected(element, collected, previous)
                        if (invalidates) holder.handDeclaredNodes()
                    }
                } finally {
                    collected.release()
                }
            }
        resolutionFailed = failure != null
        failure?.let { throw it }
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
        val inheritedStyle = UnstyledComponent.key
        val beforeAll = inheritedStyle in implicitKeys
        val state = publication
        if (state == null) {
            if (provides !== ProvidedStyles.Empty) {
                publication = mutableStateOf(provides)
            }
        } else if (state.value !== provides) {
            state.value = provides
            requireOwner().onStylePublicationChanged()
        }
        val after = provides !== ProvidedStyles.Empty
        // Descendants that resolved before this node published anything, or AllComponents, have not observed it yet.
        val providesAll = AllComponents in provides.nested
        if (beforeAll != providesAll) {
            if (providesAll) provideImplicitElement(inheritedStyle) else withdrawImplicitElement(inheritedStyle)
        } else if (before != after) {
            invalidateBelow()
        }
    }

    override fun onReset() {
        val records = holder?.modifierState?.records ?: return
        records.fastForEach { if (it.isStandingFor(ComponentNodeType, this)) it.node.reset() }
        records.fastForEach { if (it.isStandingFor(ParentLayoutNodeType, this)) it.node.reset() }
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
        element = null
        needsResolution = false
        resolutionFailed = false
        // Clears what this node provided, so every descendant that read it resolves again.
        failure =
            collectFailure(failure) {
                val provides = providesStyles
                ownStyle = null
                kindScope = null
                publication?.value = ProvidedStyles.Empty
                if (provides && implicitKeys.isEmpty()) holder?.invalidateDemandBelow()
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

/** Reads only the inputs used by this declaration. The component invalidates its own local map directly. */
private fun StyleNode.collectObserved(
    collector: StyleCollector,
    element: StyleElement<*, *>,
): StyleCollection {
    var result: StyleCollection? = null
    requireOwner().snapshotObserver.observeReadsIgnoringLocalMap(
        this,
        OnStyleReadChanged,
        { result = collector.collect(this, element) },
    )
    return checkNotNull(result)
}

/** The one callback every observed style resolve shares, so the observer keeps a single scope map for them. */
private val OnStyleReadChanged: (StyleNode) -> Unit = { node ->
    if (node.isAttached) {
        node.markDirty()
        val holder = checkNotNull(node.holder)
        val state = holder.modifierState
        // A failure leaves its batch running, so a request waits for a batch end that never comes.
        if (state != null && (!state.finished || node.resolutionFailed)) {
            state.updateProperties(holder) {}
        } else {
            holder.owner?.onRequestPropertyUpdate(holder)
        }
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
        inline fun of(
            nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>>,
            locals: Map<PropertySlotKey, ProvidedLocal>,
            previous: ProvidedStyles,
            onBlockChange: () -> Unit,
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
                if (state.value != styles) {
                    state.value = styles.toList()
                    onBlockChange()
                }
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
 * @param collected the resolved declarations.
 * @param previous the previously published styles whose unchanged values may be retained.
 */
private fun StyleNode.applyCollected(
    element: StyleElement<*, *>,
    collected: StyleCollection,
    previous: ProvidedStyles,
): Boolean {
    val holder = checkNotNull(holder)
    val state = checkNotNull(holder.modifierState)
    val properties = collected.properties
    val layoutElements = collected.layoutElements
    var invalidates = holder.updateModifierNodes(properties, this, ComponentNodeType).needsDeclaredNodes
    if (properties.isNotEmpty()) state.invalidatePropertyOrder()
    val declaresLayout =
        declaredLayout.isNotEmpty() ||
            layoutElements.isNotEmpty() ||
            ParentLayoutNodeType.hasRecords(state.records, this)
    if (declaresLayout && declareLayout(holder, layoutElements)) invalidates = true
    val provides =
        ProvidedStyles.of(collected.nested, collected.locals, previous) {
            requireOwner().onStylePublicationChanged()
        }
    updateProvidedStyles(element, collected.scope, provides)
    return invalidates
}

internal fun SwingNodeHolder<*>.hasStylePublisher(): Boolean {
    var found = false
    visitAncestorNodes(StyleNode::class.java) {
        found = it is StyleNode && it.providesStyles
        !found
    }
    return found
}
