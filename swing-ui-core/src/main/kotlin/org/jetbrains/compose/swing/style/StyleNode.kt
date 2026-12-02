// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.NodeHolder
import org.jetbrains.compose.swing.node.ObservedChange
import org.jetbrains.compose.swing.node.SwingCompositionOwner
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.findNearestAncestor
import org.jetbrains.compose.swing.node.visitAncestorNodes
import org.jetbrains.compose.swing.util.fastForEach
import java.awt.Component
import java.util.WeakHashMap

/**
 * One component style declaration: [kind]'s default style and then [style], run against [kind]'s scope built over
 * [state].
 */
internal open class StyleElement<S : ComponentStyleScope, T>(
    val kind: SwingStyleKind<S, T>,
    val style: SwingStyle<S>,
    val state: T,
) : SwingModifier.NodeElement<Component, StyleNode>() {
    override val key: Any get() = StyleElement::class.java

    override val targetType: Class<Component> get() = Component::class.java

    /** Each property the style writes is a slot of its own, held to its own policy. */
    override val restores: RestorePolicy get() = RestorePolicy.None

    override val heldProperties: Set<String> get() = emptySet()

    override val name: String get() = "styleable"

    override val declaredValues: Map<String, Any?> get() = mapOf("style" to style, "kind" to kind, "state" to state)

    override fun create(): StyleNode = StyleNode(kind)

    override fun update(node: StyleNode) {
        node.resolve(this)
    }

    /**
     * Runs the styles provided for [AllComponents] where this is the component's first style node, then [kind]'s
     * default style and then [style], and returns the scope they ran against: [reusable], the scope of a run with this
     * kind and state, or `null` where one is built over what [base] returns. The [collector] enforces the kind's write
     * restriction only while its default runs.
     *
     * @param reusable a scope previously created for this kind and state, or `null` to create one.
     * @param collector collects declarations and enforces the default style's restrictions.
     * @param appliesAllComponents whether this declaration's node is first on its component.
     * @param base supplies the component scope when creating a scope for this kind.
     */
    inline fun execute(
        reusable: ComponentStyleScope?,
        collector: StyleCollector,
        appliesAllComponents: Boolean,
        base: () -> NestedStyleProviderScope,
    ): ComponentStyleScope {
        // A reusable scope was built by a kind that builds only an S.
        @Suppress("UNCHECKED_CAST")
        val scope = (reusable as S?) ?: kind.scope(base(), state)
        collector.applyDefault(kind, scope, appliesAllComponents)
        with(style) { scope.applyStyle() }
        return scope
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is StyleElement<*, *> && kind === other.kind && style == other.style && state === other.state)

    override fun hashCode(): Int =
        31 * (31 * System.identityHashCode(kind) + style.hashCode()) + System.identityHashCode(state)
}

/** Gives each style declaration its own slot in modifier order. */
internal class OrderedStyleElement<S : ComponentStyleScope, T>(
    element: StyleElement<S, T>,
    ordinal: Int,
) : StyleElement<S, T>(element.kind, element.style, element.state) {
    override val key: Any = StyleKey(ordinal)
}

private data class StyleKey(
    val ordinal: Int,
)

/** Identifies style nodes during ancestor lookup. */
internal data object StyleTraversalKey

/**
 * Resolves a component's style, declares the properties it sets through [declareProperties] and delegates its custom
 * elements and parent-layout elements at its position in the modifier.
 *
 * A resolve runs from the element's `update`, which core observes for a [CompositionLocalConsumerModifierNode], so a
 * snapshot state the style reads, including its ancestors' publications, or a composition local it reads, resolves
 * it again in declaration order.
 *
 * The node holds the nested blocks and style locals its last resolve provided to its descendants.
 */
internal class StyleNode(
    private var kind: SwingStyleKind<*, *>,
) : DelegatingNode<Component>(),
    TraversableNode,
    CompositionLocalConsumerModifierNode {
    override val traverseKey: StyleTraversalKey get() = StyleTraversalKey

    override fun onAttach() {
        requireKindTarget(kind, component)
    }

    /** Whether this is the first attached style node of its component, which runs the [AllComponents] blocks. */
    internal var appliesAllComponents = true
        private set

    /** The style element whose kind and state built the adopted scope. */
    private var ownStyle: StyleElement<*, *>? = null

    /** The adopted scope of [ownStyle]'s kind and state. */
    private var kindScope: ComponentStyleScope? = null

    /** Whether the last declaration that staged its delegates included descriptor properties. */
    private var declaresProperties = false

    /** Whether the last declaration included custom elements or a publisher. */
    private var declaresElements = false

    /** The scope of the last resolve where [element] has its kind and state; `null` where one must be built. */
    fun reusableScope(element: StyleElement<*, *>): ComponentStyleScope? {
        val own = ownStyle ?: return null
        return if (own.kind === element.kind && own.state === element.state) kindScope else null
    }

    /** The publication descendants observe, allocated once this node has provided a style; read observed. */
    internal var publication: StylePublication? = null
        private set

    /** The collector of the resolve running now; `null` between resolves. */
    internal var collector: StyleCollector? = null
        private set

    /**
     * Collects [element] using the previous scope when kind and state match, then declares the result.
     * Keeps the scope and publishes to descendants after the component and layout declarations apply.
     *
     * @param element the style declaration to apply.
     */
    fun resolve(element: StyleElement<*, *>) {
        // The node is reused across kinds, so the requirement is that of the element last applied, not of the first.
        kind = element.kind
        requireKindTarget(kind, component)
        // The first match is on this component where an earlier style node stands before this one.
        val preceding =
            findNearestAncestor(StyleTraversalKey)?.let {
                check(it is StyleNode) { "Style traversal key belongs to a style node" }
                it.component
            }
        appliesAllComponents = preceding !== component
        val resolving = StyleCollector(this)
        collector = resolving
        try {
            resolving.collect(element)
        } finally {
            collector = null
            ownStyle = null
        }
        // Only the style's own reads run it again; what a write reads while it lands on the component does not.
        Snapshot.withoutReadObservation {
            declareCollected(element, resolving)
        }
    }

    /** Declares the properties, custom elements and layout for this resolve. */
    private fun declareCollected(
        element: StyleElement<*, *>,
        resolving: StyleCollector,
    ) {
        val collected = resolving.collection
        val declarations = collected.declarations
        val hasProperties = declarations.isNotEmpty()
        // Set before the later steps can throw: the next restyle then releases what this one declared.
        if (hasProperties) declaresProperties = true
        declareProperties(declarations)
        val publishes = delegateElements(element, resolving, collected.layoutElements)
        declaresProperties = hasProperties
        // Without a publisher nothing reaches descendants, so the scope is kept here.
        if (!publishes) rememberResolve(element, resolving)
    }

    /** Delegates the custom elements and the publication last, which returns whether one. */
    private fun delegateElements(
        element: StyleElement<*, *>,
        resolving: StyleCollector,
        layout: List<ParentLayoutElement>,
    ): Boolean {
        val collected = resolving.collection
        val custom = collected.properties
        val provides = resolving.nested.isNotEmpty() || collected.locals.isNotEmpty()
        val publishes = custom.isNotEmpty() || provides || publication != null
        val published = if (publishes) PublishElement(this, element, resolving) else null
        // Elements, layout, then the publisher, in the order a fresh resolve gives them.
        if (published != null || declaresElements) {
            declareElements(custom)
            declareLayoutElements(layout)
            if (published != null) declareElements(custom + published)
        } else {
            declareLayoutElements(layout)
        }
        declaresElements = custom.isNotEmpty() || published != null
        return publishes
    }

    /**
     * Hands the nested styles and locals [resolving] holds to the descendants, which observe them, and keeps [element]
     * and its scope for the next resolve once that succeeded. Runs after the style's other delegates applied.
     */
    internal fun publishResolved(
        element: StyleElement<*, *>,
        resolving: StyleCollector,
    ) = Snapshot.withoutReadObservation {
        val collected = resolving.collection
        val nested = resolving.nested
        val state = publication
        val locals = collected.locals
        val providedAll = state?.provides(AllComponents) ?: false
        val published =
            state ?: if (nested.isNotEmpty() || locals.isNotEmpty()) {
                StylePublication().also { publication = it }
            } else {
                null
            }
        val presenceChanged = published?.publish(nested, locals) == true
        val providesAll = published?.provides(AllComponents) ?: false
        if (providedAll != providesAll || presenceChanged) holder?.refreshStylesBelow()
        rememberResolve(element, resolving)
    }

    private fun rememberResolve(
        element: StyleElement<*, *>,
        resolving: StyleCollector,
    ) {
        ownStyle = element
        kindScope = resolving.scope
    }

    override fun onDetach() {
        // Core detaches the delegates, which attach again with this node, and releases the declared properties.
        ownStyle = null
        kindScope = null
        declaresProperties = false
        if (publication?.clear() == true) holder?.refreshStylesBelow()
    }
}

/** Commits a resolve after its component and layout declarations apply. */
internal class PublishElement(
    private val owner: StyleNode,
    private val element: StyleElement<*, *>,
    private var resolution: StyleCollector?,
) : SwingModifier.NodeElement<Component, PublishElement.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val key: Any get() = owner

    override val name: String get() = "styleResolved"

    override val restores: RestorePolicy get() = RestorePolicy.None

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node()

    // Equal only to itself: every resolve declares a new one, so its update runs on each.
    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun update(node: Node) {
        val pending = resolution ?: return
        owner.publishResolved(element, pending)
        resolution = null
    }

    class Node : SwingModifier.ComponentNode<Component>()
}

/** Whether this declaration would collect anything from its own style or from its ancestors. */
internal fun StyleElement<*, *>.collectsNothingUnder(holder: SwingNodeHolder<*>): Boolean {
    val unstyled = this === UnstyledStyleElement
    if (!unstyled && (style !== SwingStyle || !kind.defaultAppliesOnlyNestedStyles)) return false
    var hasPublisher = false
    holder.visitAncestorNodes(StyleTraversalKey) { ancestor ->
        check(ancestor is StyleNode) { "Style traversal key belongs to a style node" }
        val publication = ancestor.publication
        hasPublisher =
            if (unstyled) publication?.provides(AllComponents) == true else publication?.hasPublication() == true
        !hasPublisher
    }
    return !hasPublisher
}

private fun SwingNodeHolder<*>.refreshStylesBelow() {
    val owner = owner ?: return
    if (owner.isReleased || deactivated || modifierState?.attachingFresh == true) return
    owner.updateBatch.observedChanges.enqueue(StyleRefresh(this, owner, includeRoot = false))
    owner.updateBatch.observedChanges.awaitApply(owner)
}

internal fun NodeHolder.refreshMovedStyles(previousOwner: SwingCompositionOwner?) {
    val owner = owner ?: return
    if (owner.traversalKeys.hasNodes(StyleTraversalKey) ||
        previousOwner?.traversalKeys?.hasNodes(StyleTraversalKey) == true
    ) {
        owner.updateBatch.observedChanges.enqueue(StyleRefresh(this, owner, includeRoot = true))
    }
}

/** Rechecks which styles a subtree applies when its ancestor publications change. */
private data class StyleRefresh(
    override val holder: NodeHolder,
    private val owner: SwingCompositionOwner,
    private val includeRoot: Boolean,
) : ObservedChange {
    override fun run() {
        refresh(holder, includeRoot)
    }

    private fun refresh(
        node: NodeHolder,
        include: Boolean,
    ) {
        if (node.owner !== owner || node.deactivated) return
        var failure: Throwable? = null
        if (include && node is SwingNodeHolder<*>) {
            val state = node.modifierState
            if (state != null && state.finished && node.isAttached) {
                state.records?.fastForEach {
                    if (it.isStanding && it.isAttached && it.node is StyleNode) it.needsUpdate = true
                }
                failure = collectFailure(failure) { node.applyModifierDiff(state.declared, declarationOnly = true) }
            }
        }
        node.children.fastForEach { child -> failure = collectFailure(failure) { refresh(child, include = true) } }
        failure?.let { throw it }
    }
}

/**
 * The nested blocks and style locals one node provides, observed through values this publication owns: whether
 * anything is provided, the locals, and the blocks of each key, so a reader wakes only for what it read.
 */
internal class StylePublication {
    private var present: MutableState<Boolean>? = null
    private val provided = mutableStateOf<Map<String, ProvidedLocal>>(emptyMap())

    /**
     * A value for each key a reader asked about or a publish provided; empty where no block is provided. A key
     * nothing else references is dropped with its value.
     */
    private var blocks: WeakHashMap<NestedStyleKey<*>, MutableState<List<SwingStyle<ComponentStyleScope>>>>? = null

    private var keys: Set<NestedStyleKey<*>> = emptySet()

    fun publishesAnything(): Boolean {
        val state = present ?: mutableStateOf(hasPublication()).also { present = it }
        return state.value
    }

    /** Whether there is anything to inherit without recording a snapshot read. */
    fun hasPublication(): Boolean = keys.isNotEmpty() || Snapshot.withoutReadObservation { provided.value.isNotEmpty() }

    fun locals(): Map<String, ProvidedLocal> = provided.value

    fun blocks(key: NestedStyleKey<*>): List<SwingStyle<ComponentStyleScope>> = blockState(key).value

    /** Whether the last publish provided blocks for [key]; not observed. */
    fun provides(key: NestedStyleKey<*>): Boolean = key in keys

    private fun blockState(key: NestedStyleKey<*>): MutableState<List<SwingStyle<ComponentStyleScope>>> {
        val states =
            blocks ?: WeakHashMap<NestedStyleKey<*>, MutableState<List<SwingStyle<ComponentStyleScope>>>>().also {
                blocks = it
            }
        return states.getOrPut(key) { mutableStateOf(emptyList()) }
    }

    /** Returns whether the publication became empty or gained its first value. */
    fun publish(
        nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>>,
        locals: Map<String, ProvidedLocal>,
    ): Boolean {
        val wasPresent = hasPublication()
        val hasNested = nested.isNotEmpty()
        if (hasNested) {
            for ((key, styles) in nested) blockState(key).value = styles
        }
        blocks?.let { states ->
            for ((key, state) in states) if (key !in nested) state.value = emptyList()
        }
        keys = if (hasNested) nested.keys.toSet() else emptySet()
        return wasPresent != updateLocals(locals)
    }

    private fun updateLocals(locals: Map<String, ProvidedLocal>): Boolean {
        val next = keys.isNotEmpty() || locals.isNotEmpty()
        provided.value = locals
        present?.value = next
        return next
    }

    /** Withdraws everything provided and returns whether anything was. */
    fun clear(): Boolean = publish(emptyMap(), emptyMap())
}
