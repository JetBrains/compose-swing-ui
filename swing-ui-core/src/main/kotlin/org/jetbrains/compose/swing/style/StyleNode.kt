// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyElement
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.PropertySlotKey
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.StyleDelegateFailure
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.invalidateProperties
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.LayoutDelegateCreator
import org.jetbrains.compose.swing.node.NodeAttachScope
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.invalidateBelow
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.node.traverseAncestors
import org.jetbrains.compose.swing.util.fastForEach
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
        this@StyleElement === UnstyledComponent.element || style !== SwingStyle ||
            !kind.defaultAppliesOnlyNestedStyles || hasStylePublisher()

    override fun create(): StyleNode = StyleNode()

    override fun update(node: StyleNode) {
        node.update(this)
    }

    /**
     * Runs the styles provided for [AllComponents] where this is the component's first declaration, then [kind]'s
     * default style and then [style], and returns the scope they ran against, built over what [base] returns. The
     * [collector] enforces the kind's write restriction only while its default runs.
     *
     * @param collector collects declarations and enforces the default style's restrictions.
     * @param base supplies the component scope for this kind.
     */
    inline fun execute(
        collector: StyleCollector,
        base: () -> NestedStyleProviderScope,
    ): ComponentStyleScope {
        val scope = kind.scope(base(), state)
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
    DelegatingNode<Component>(),
    CompositionLocalConsumerModifierNode,
    PropertyModifierNode,
    TraversableNode,
    LayoutDelegateCreator {
    override val traverseKey: Class<StyleNode> get() = StyleNode::class.java

    override fun ifCreatedFromElement(
        delegate: ParentLayoutNode,
        use: (ParentLayoutNodeElement<*>) -> Unit,
    ): Boolean = delegates?.ifCreatedFromElement(delegate, use) == true

    private var element: StyleElement<*, *>? = null

    /** Whether the style has to run again; stays set until a resolve completes, so a failed one is retried. */
    private var needsResolution = false

    /** Whether a resolve completed since the node attached. */
    private var hasResolved = false

    /** The descriptor declarations of the last resolve, which this node contributes itself. */
    private var values: List<PropertyElement<*>> = emptyList()

    /** The retained delegates of the last resolve once the style declared nodes or layout. */
    private var delegates: StyleDelegates? = null

    /** What the ancestors were at the last resolve. */
    private var ancestors = Ancestors.None

    /**
     * What a resolve reads from the ancestors: what they [provided][providers], nearest first, and whether no style
     * of this component precedes the node, so AllComponents applies to it.
     */
    private data class Ancestors(
        val providers: List<ProvidedStyles>,
        val isFirstOfComponent: Boolean,
    ) {
        companion object {
            val None = Ancestors(emptyList(), true)
        }
    }

    /** The nested blocks and locals this node provides, which descendants read as they resolve. */
    var providedStyles: ProvidedStyles = ProvidedStyles.Empty
        private set

    /** Whether the last resolve provided a nested style key or set a style local. */
    internal val providesStyles: Boolean get() = providedStyles !== ProvidedStyles.Empty

    fun markDirty() {
        needsResolution = true
        invalidateProperties()
    }

    fun update(element: StyleElement<*, *>) {
        this.element = element
        markDirty()
        // A current declaration resolves with the update; a first or renewed attachment resolves with the
        // properties, after later nodes attached.
        if (hasResolved) {
            try {
                resolve()
            } catch (failure: StyleDelegateFailure) {
                throw failure.original
            }
        }
    }

    /** The delegation members of this node, which only it can call. */
    inner class Delegation {
        /** Delegates [node] to this node. */
        fun adopt(node: SwingModifier.Node) {
            delegate(node)
        }

        /** Stops delegating to [node]. */
        fun release(node: SwingModifier.Node) {
            undelegate(node)
        }
    }

    override fun ComponentPropertyScope.applyProperties() {
        try {
            resolve()
        } catch (failure: StyleDelegateFailure) {
            // The values were collected before a delegate failed to attach, so they still contribute.
            values.fastForEach { it.contribute(this) }
            throw failure
        }
        values.fastForEach { it.contribute(this) }
    }

    /** Resolves this declaration before its property nodes contribute in modifier order. */
    private fun resolve() {
        val element = element ?: return
        val (current, publishers) = ancestorsNow()
        if (!needsResolution && current == ancestors) return
        needsResolution = true
        ancestors = current
        val collected = collectObserved(StyleCollector(), element, publishers, current.isFirstOfComponent)
        try {
            Snapshot.withoutReadObservation {
                updateOutputs(collected)
                updateProvidedStyles(ProvidedStyles.of(collected.nested, collected.locals, providedStyles))
            }
        } finally {
            collected.release()
        }
        needsResolution = false
        hasResolved = true
    }

    /** What the ancestors are now, with the nodes of those that provide styles, nearest first. */
    private fun ancestorsNow(): Pair<Ancestors, List<StyleNode>> {
        val publishers = ArrayList<StyleNode>()
        var isFirst = true
        traverseAncestors(StyleNode::class.java) { ancestor ->
            if (ancestor is StyleNode) {
                if (ancestor.holder === holder) isFirst = false
                if (ancestor.component !== component && ancestor.providedStyles !== ProvidedStyles.Empty) {
                    publishers.add(ancestor)
                }
            }
            true
        }
        if (publishers.isEmpty()) {
            return (if (isFirst) Ancestors.None else Ancestors(emptyList(), false)) to emptyList()
        }
        return Ancestors(publishers.map { it.providedStyles }, isFirst) to publishers
    }

    private fun updateOutputs(collected: StyleCollection) {
        val all = collected.properties
        val count = collected.declaredCount
        // Only the values ahead of every custom element contribute from this node, which precedes its delegates; a
        // property element written after a custom one is delegated with it, so each read sees what stands before it.
        values =
            if (count == 0) emptyList() else buildList(count) { repeat(count) { add(all[it] as PropertyElement<*>) } }
        val layout = collected.layoutElements
        val owned =
            delegates ?: if (count < all.size || layout.isNotEmpty()) {
                StyleDelegates(this, Delegation()).also { delegates = it }
            } else {
                return
            }
        val failure =
            collectFailure(null) {
                owned.update(if (count == all.size) emptyList() else all.subList(count, all.size), layout)
            }
        if (failure != null) throw StyleDelegateFailure(failure)
    }

    /**
     * Provides what this resolve [provides] and asks the descendants again where it differs from the last one, so
     * they resolve in this update.
     */
    private fun updateProvidedStyles(provides: ProvidedStyles) {
        val previous = providedStyles
        if (provides === previous) return
        providedStyles = provides
        val providesAll = AllComponents in provides.nested
        if (providesAll != (AllComponents in previous.nested)) {
            val key = UnstyledComponent.key
            if (providesAll) provideImplicitElement(key) else withdrawImplicitElement(key)
        }
        invalidateBelow()
    }

    override fun onAttach() {
        if (element != null) markDirty()
    }

    /**
     * Detaches the node-backed delegates and clears what this node provided. The delegates keep their retained
     * entries for the next resolve to attach again in declared order.
     * The first failure of a delegate's detach propagates, with the later ones suppressed on it.
     */
    override fun onDetach() {
        delegates?.detach()
        needsResolution = false
        hasResolved = false
        ancestors = Ancestors.None
        val provided = providedStyles
        providedStyles = ProvidedStyles.Empty
        // Detaching withdraws AllComponents' implicit element and asks the descendants again itself.
        if (provided !== ProvidedStyles.Empty && AllComponents !in provided.nested) invalidateBelow()
    }
}

/** Reads only the inputs used by this declaration. */
private fun StyleNode.collectObserved(
    collector: StyleCollector,
    element: StyleElement<*, *>,
    publishers: List<StyleNode>,
    isFirstOfComponent: Boolean,
): StyleCollection {
    var result: StyleCollection? = null
    observeReads(OnStyleReadChanged) { result = collector.collect(this, element, publishers, isFirstOfComponent) }
    return checkNotNull(result)
}

/** The one callback every observed style resolve shares, so the observer keeps a single scope map for them. */
private val OnStyleReadChanged: (StyleNode) -> Unit = { if (it.isAttached) it.markDirty() }

/** The nested blocks and style locals a node provides. Each key's blocks are observed independently. */
internal class ProvidedStyles private constructor(
    val nested: Map<NestedStyleKey<*>, MutableState<List<SwingStyle<ComponentStyleScope>>>>,
    val locals: Map<PropertySlotKey, ProvidedLocal>,
) {
    companion object {
        /** Provides no nested styles or style locals. */
        val Empty = ProvidedStyles(emptyMap(), emptyMap())

        /**
         * Provides [nested] and [locals], reusing [previous]'s state for retained keys and updating their styles
         * where they differ. Returns [previous] when its keys and locals are unchanged, or [Empty] when both inputs
         * are empty.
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

private fun NodeAttachScope.hasStylePublisher(): Boolean {
    var found = false
    traverseAncestors(StyleNode::class.java) {
        found = it is StyleNode && it.providesStyles
        !found
    }
    return found
}
