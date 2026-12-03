/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Adapted from androidx.compose.foundation.style.StyleResolverNode and StyleableModifier in AndroidX's foundation; see
 * this module's META-INF/NOTICE for the synced version.
 */

package org.jetbrains.compose.swing.style

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.invalidateProperties
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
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
     * default style and then [style], and returns the scope they ran against: [reusable], the scope of a run with this
     * kind and state, or one built over what [base] returns where it is `null`. The [collector] enforces the kind's
     * write restriction only while its default runs.
     *
     * @param reusable a scope previously created for this kind and state, or `null` to create one.
     * @param collector collects declarations and enforces the default style's restrictions.
     * @param base supplies the component scope for this kind.
     */
    inline fun execute(
        reusable: ComponentStyleScope?,
        collector: StyleCollector,
        base: () -> NestedStyleProviderScope,
    ): ComponentStyleScope {
        // The reusable scope was built by this kind for this state type, so it is an S.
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
    DelegatingNode<Component>(),
    CompositionLocalConsumerModifierNode,
    PropertyModifierNode,
    TraversableNode {
    override val traverseKey: Class<StyleNode> get() = StyleNode::class.java

    private var element: StyleElement<*, *>? = null

    /** Whether the style has to run again; stays set until a resolve completes, so a failed one is retried. */
    private var needsResolution = false

    /** Whether a resolve completed since the node attached. */
    private var hasResolved = false

    /** The descriptor declarations of the last resolve, which this node contributes itself. */
    private var values: List<StyleValue<*>> = emptyList()

    /** What the last completed resolve collected; `null` before the first one and after a refused one. */
    private var resolved: StyleCollection? = null

    /** The kind scope of the last completed resolve, kept while the next one has its kind and state. */
    private val kindScope = KindScopeReuse()

    /**
     * The failure of the style block or of delegating its nodes in the last resolve, which the properties throw.
     */
    private var blockFailure: Throwable? = null

    /** The animations of the descriptor values; created by the first resolve that animates. */
    private var animations: StyleAnimations? = null

    /** The node and layout elements the delegates last took, which animations may show other than as declared. */
    private var shownNodes: List<SwingModifier.NodeElement<*, *>> = emptyList()
    private var shownLayout: List<ParentLayoutElement> = emptyList()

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
        // properties, after later nodes attached. A failing style surfaces from the properties, so the nodes after
        // this one still take their declarations.
        if (hasResolved) resolve()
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
        resolve()
        blockFailure?.let { throw it }
        val running = animations
        val contribute: (StyleValue<*>) -> Unit = { it.contribute(this) }
        if (running == null) {
            values.fastForEach(contribute)
            return
        }
        // Contributing reads the progress first, so a frame whose delegates fail below still runs the next frame.
        running.contributeShown(values, this, contribute)
        Snapshot.withoutReadObservation {
            resolved?.let { collected -> updateOutputs(collected, force = false)?.let { throw it } }
            publish()
        }
    }

    /** What the animations of this node ask of it. */
    private val host =
        object : AnimationHost {
            override val scope: CoroutineScope get() = coroutineScope

            override fun frame() = invalidateProperties()
        }

    /** Resolves this declaration before its property nodes contribute in modifier order. */
    private fun resolve() {
        val declared = element ?: return
        resolveDeclared(declared)
    }

    private fun resolveDeclared(element: StyleElement<*, *>) {
        blockFailure = null
        val (current, publishers) = ancestorsNow()
        if (!needsResolution && current == ancestors) return
        needsResolution = true
        ancestors = current
        val collected =
            runCatching { kindScope.collect(this, element, publishers, current.isFirstOfComponent) }
                .onFailure { blockFailure = it }
                .getOrNull()
        if (collected != null) {
            Snapshot.withoutReadObservation {
                val before = resolved
                resolved = null
                var succeeded = false
                try {
                    if (before != null) {
                        val running = animations ?: StyleAnimations(host).also { animations = it }
                        running.record(before, collected)
                    }
                    blockFailure = updateOutputs(collected, force = true)
                    if (blockFailure == null) {
                        resolved = collected
                        publish()
                        succeeded = true
                    }
                } finally {
                    before?.release()
                    if (resolved !== collected) collected.release()
                    if (!succeeded) animations?.close()
                }
            }
            if (blockFailure == null) {
                needsResolution = false
                hasResolved = true
            }
        }
    }

    /** What the ancestors are now, with the nodes of those that provide styles, nearest first. */
    private fun ancestorsNow(): Pair<Ancestors, List<StyleNode>> {
        val publishers = ArrayList<StyleNode>()
        var isFirst = true
        traverseAncestors(StyleNode::class.java) { ancestor ->
            if (ancestor is StyleNode) {
                if (ancestor.component === component) isFirst = false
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

    /**
     * Gives the node its descriptor values where [force], and the delegates the elements the animations show where
     * they differ from the last ones or [force]. Returns the failure of delegating them, if any, for the properties to
     * throw; a failure of undelegating one is thrown.
     */
    private fun updateOutputs(
        collected: StyleCollection,
        force: Boolean,
    ): Throwable? {
        val declared = collected.values
        if (force) values = declared.toList()
        val running = animations
        val nodes = running?.shownNodeElements(collected.elements) ?: collected.elements.toList()
        val layout = running?.shownLayoutElements(collected.layoutElements) ?: collected.layoutElements.toList()
        if (!force && nodes == shownNodes && layout == shownLayout) return null
        shownNodes = nodes
        shownLayout = layout
        val owned =
            delegates ?: if (nodes.isEmpty() && layout.isEmpty()) {
                null
            } else {
                StyleDelegates(this, Delegation()).also { delegates = it }
            }
        return owned?.update(nodes, layout)
    }

    /**
     * Provides the nested styles and locals of the last resolve, the locals showing what animations display, and asks
     * the descendants again where they differ from the last ones, so they resolve in this update.
     */
    private fun publish() {
        val collected = resolved ?: return
        val locals = animations?.published(collected.locals) ?: collected.locals
        val provides = ProvidedStyles.of(collected.nested, locals, providedStyles)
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

    override fun onReset() {
        kindScope.drop()
    }

    /**
     * Detaches the node-backed delegates and clears what this node provided. The delegates keep their retained
     * entries for the next resolve to attach again in declared order.
     * The first failure of a delegate's detach propagates, with the later ones suppressed on it.
     */
    override fun onDetach() {
        kindScope.drop()
        delegates?.detach()
        needsResolution = false
        hasResolved = false
        ancestors = Ancestors.None
        resolved?.release()
        resolved = null
        animations?.close()
        animations = null
        shownNodes = emptyList()
        shownLayout = emptyList()
        val provided = providedStyles
        providedStyles = ProvidedStyles.Empty
        // Detaching withdraws AllComponents' implicit element and asks the descendants again itself.
        if (provided !== ProvidedStyles.Empty && AllComponents !in provided.nested) invalidateBelow()
    }
}

/**
 * The scope of a style's kind and the collector it delegates to, which the next resolve keeps where it has the same
 * kind and state, so a restyle builds no scope.
 */
private class KindScopeReuse {
    private var element: StyleElement<*, *>? = null
    private var scope: ComponentStyleScope? = null
    private var collector: StyleCollector? = null

    /** Collects [element] for [node] and keeps what it ran against once that completes. */
    fun collect(
        node: StyleNode,
        element: StyleElement<*, *>,
        publishers: List<StyleNode>,
        isFirstOfComponent: Boolean,
    ): StyleCollection {
        val own = this.element
        val reuses = own != null && own.kind === element.kind && own.state === element.state
        val running = if (reuses) checkNotNull(collector) else StyleCollector()
        val reusable = if (reuses) scope else null
        val collected = node.collectObserved(running, element, publishers, isFirstOfComponent, reusable)
        this.element = element
        scope = collected.scope
        collector = running
        return collected
    }

    fun drop() {
        element = null
        scope = null
        collector = null
    }
}

/** Reads only the inputs used by this declaration. */
private fun StyleNode.collectObserved(
    collector: StyleCollector,
    element: StyleElement<*, *>,
    publishers: List<StyleNode>,
    isFirstOfComponent: Boolean,
    reusable: ComponentStyleScope?,
): StyleCollection {
    var result: StyleCollection? = null
    observeReads(OnStyleReadChanged) {
        result = collector.collect(this, element, reusable, publishers, isFirstOfComponent)
    }
    return checkNotNull(result)
}

/** The one callback every observed style resolve shares, so the observer keeps a single scope map for them. */
private val OnStyleReadChanged: (StyleNode) -> Unit = { if (it.isAttached) it.markDirty() }

/** The nested blocks and style locals a node provides. Each key's blocks are observed independently. */
internal class ProvidedStyles private constructor(
    val nested: Map<NestedStyleKey<*>, MutableState<List<SwingStyle<ComponentStyleScope>>>>,
    val locals: Map<String, ProvidedLocal>,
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
            locals: Map<String, ProvidedLocal>,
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
