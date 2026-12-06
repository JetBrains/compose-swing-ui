// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.compose.swing.core.MotionDurationScale
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.invalidateBelow
import java.awt.Component

/**
 * One component style declaration: [kind]'s default style and then [style], run against [kind]'s scope built over
 * [state].
 */
internal open class StyleElement<S : ComponentStyleScope, T>(
    val kind: SwingStyleKind<S, T>,
    val style: SwingStyle<S>,
    val state: T,
) : SwingModifier.NodeElement<Component, StyleNode>() {
    override val key: Class<StyleElement<*, *>> get() = StyleElement::class.java

    open val inheritsStyleLocals: Boolean get() = true

    override val repeats: Boolean get() = true

    override val targetType: Class<Component> get() = Component::class.java

    /** Each property the style writes is a slot of its own, held to its own policy. */
    override val restores: RestorePolicy get() = RestorePolicy.None

    override val heldProperties: Set<String> get() = emptySet()

    override val name: String get() = "styleable"

    override val declaredValues: Map<String, Any?> get() = mapOf("style" to style, "kind" to kind, "state" to state)

    override fun create(): StyleNode = StyleNode(kind)

    override fun needsNode(scope: NodeDemandScope): Boolean {
        requireKindTarget(kind, scope.component)
        return style !== SwingStyle || !kind.defaultAppliesOnlyNestedStyles || scope.hasStylePublisher()
    }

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
) : AnimatedStyleNode(),
    TraversableNode,
    CompositionLocalConsumerModifierNode {
    override val traverseKey: Class<StyleNode> get() = StyleNode::class.java

    override fun onAttach() {
        requireKindTarget(kind, component)
    }

    /** The style element whose kind and state built the adopted scope. */
    private var ownStyle: StyleElement<*, *>? = null

    /** The adopted scope of [ownStyle]'s kind and state. */
    private var kindScope: ComponentStyleScope? = null

    private var hasDeclaredElements = false

    /** A resolve that a later one replaced before its delegates applied must not publish. */
    private var resolveGeneration = 0

    /** The applied targets while frames still need them. */
    private var resolved: StyleCollection? = null

    /** The scope of the last resolve where [element] has its kind and state; `null` where one must be built. */
    fun reusableScope(element: StyleElement<*, *>): ComponentStyleScope? {
        val own = ownStyle ?: return null
        return if (own.kind === element.kind && own.state === element.state) kindScope else null
    }

    /** This node joins the publication chain while it supplies a block or a local. */
    var publication: StylePublication? = null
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
        resolveGeneration++
        kind = element.kind
        requireKindTarget(kind, component)
        val resolving = StyleCollector(this)
        collector = resolving
        resolved = null
        try {
            resolving.collect(element)
        } finally {
            collector = null
            ownStyle = null
        }
        // Only the style's own reads run it again; what a write reads while it lands on the component does not.
        Snapshot.withoutReadObservation {
            recordAnimations(resolving.collection)
            val collected = resolving.collection
            val slots = animationSlots
            declareProperties(slots?.properties(collected.declarations) ?: collected.declarations)
            val layout = slots?.layout(collected.layoutElements) ?: collected.layoutElements
            val publishes = delegateShown(element, resolving, layout)
            // Without a publisher nothing reaches descendants, so the scope is kept here.
            if (!publishes) rememberResolve(element, resolving)
        }
    }

    private fun delegateShown(
        element: StyleElement<*, *>,
        resolving: StyleCollector,
        layout: List<ParentLayoutElement>,
    ): Boolean {
        val collected = resolving.collection
        val custom = animationSlots?.elements(collected.properties) ?: collected.properties
        val publishes =
            custom.isNotEmpty() || resolving.nested.isNotEmpty() || collected.locals.isNotEmpty() ||
                publication != null || animationSlots?.hasLocalSlots == true
        if (custom.isNotEmpty()) hasDeclaredElements = true
        if (hasDeclaredElements) declareElements(custom)
        declareLayoutElements(layout)
        val generation = resolveGeneration
        if (publishes) {
            afterDeclarationsApply { if (generation == resolveGeneration) publishResolved(element, resolving) }
        }
        return publishes
    }

    /** Updates the animated values together and applies element and layout declarations when they settle. */
    override fun frame(
        settled: Boolean,
        refreshElements: Boolean,
        refreshLayout: Boolean,
    ) {
        val collected = resolved ?: return
        try {
            Snapshot.withoutReadObservation {
                val slots = animationSlots ?: return@withoutReadObservation
                val shown = if (settled) slots.properties(collected.declarations) else slots.frameProperties()
                if (shown != null) declareProperties(shown)
                if (refreshElements) {
                    val custom = slots.elements(collected.properties)
                    if (custom.isNotEmpty()) hasDeclaredElements = true
                    if (hasDeclaredElements) declareElements(custom)
                }
                if (refreshLayout) {
                    declareLayoutElements(slots.layout(collected.layoutElements))
                }
                publishFrameLocals(slots, collected, settled)
            }
        } catch (cancelled: CancellationException) {
            if (resolved === collected) resolved = null
            throw cancelled
        } finally {
            if (resolved === collected && isIdle) resolved = null
        }
    }

    private fun publishFrameLocals(
        slots: AnimationSlots,
        collected: StyleCollection,
        settled: Boolean,
    ) {
        val current = publication
        val published = current?.ownLocals.orEmpty()
        val locals = slots.locals(if (settled) collected.locals else published, published, settled)
        if (locals === published) return
        if (updatePublication(current?.hasOwnBlocks == true || locals.isNotEmpty()) { it.publishLocals(locals) }) {
            invalidateBelow()
        }
    }

    /**
     * Hands the nested styles and locals [resolving] holds to the descendants, which observe them, and keeps [element]
     * and its scope for the next resolve once that succeeded. Runs after the style's other delegates applied.
     */
    private fun publishResolved(
        element: StyleElement<*, *>,
        resolving: StyleCollector,
    ) = Snapshot.withoutReadObservation {
        val collected = resolving.collection
        val nested = resolving.nested
        val current = publication
        val locals = animationSlots?.locals(collected.locals, current?.ownLocals.orEmpty()) ?: collected.locals
        val providedAll = current?.owns(AllComponents) == true
        if (current != null) reconcilePublication()
        val presenceChanged =
            updatePublication(nested.isNotEmpty() || locals.isNotEmpty()) { it.publish(this, nested, locals) }
        val providesAll = AllComponents in nested
        if (providedAll != providesAll) {
            if (providesAll) provideImplicitElement(UnstyledKey) else withdrawImplicitElement(UnstyledKey)
        }
        if (presenceChanged) invalidateBelow()
        rememberResolve(element, resolving)
    }

    private inline fun updatePublication(
        provides: Boolean,
        update: (StylePublication) -> Unit,
    ): Boolean {
        val current = publication
        if (provides) {
            val state =
                current ?: StylePublication().also {
                    it.reparent(nearestPublisher(includeComponent = true)?.reconcilePublication())
                    publication = it
                }
            update(state)
        } else if (current != null) {
            publication = null
            current.withdraw()
        }
        return (current != null) != provides
    }

    private fun rememberResolve(
        element: StyleElement<*, *>,
        resolving: StyleCollector,
    ) {
        ownStyle = element
        kindScope = resolving.scope
        resolved = resolving.collection.takeUnless { isIdle }
    }

    override fun onDeclarationsRefused() {
        resolved = null
        stopAnimations()
    }

    override fun onDetach() {
        // Core detaches the delegates, which attach again with this node, and releases the declared properties.
        super.onDetach()
        resolved = null
        ownStyle = null
        kindScope = null
        if (updatePublication(false) {}) invalidateBelow()
    }
}

/** Owns animation runs and the targets a later transition can start from. */
internal abstract class AnimatedStyleNode :
    DelegatingNode<Component>(),
    AnimationHost {
    final override var animations: StyleAnimations? = null
    private var previous: StyleCollection? = null

    protected val animationSlots: AnimationSlots? get() = animations?.slots

    final override val isIdle: Boolean get() = animations?.isEmpty() != false

    final override val scope: CoroutineScope get() = coroutineScope

    final override fun <V> valueBelow(descriptor: ComponentPropertyDescriptor<*, V>): V? =
        propertyValueBelow(descriptor)

    protected fun recordAnimations(collected: StyleCollection) {
        val before = previous
        previous = collected.animationTargets()
        if (before == null) return
        val active = animations
        val canAnimate =
            active?.isEmpty() == false ||
                !collected.animation?.animating.isNullOrEmpty() ||
                !before.animation?.animating.isNullOrEmpty()
        if (!canAnimate) return
        if (coroutineScope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            active?.let {
                it.close()
                animationsSettled(it)
            }
        } else {
            StyleAnimations.record(this, component, before, collected)
        }
    }

    final override fun animationsSettled(animations: StyleAnimations) {
        if (this.animations === animations) {
            this.animations = null
            idle()
        }
    }

    override fun onDetach() {
        stopAnimations()
    }

    protected fun stopAnimations() {
        animations?.close()
        animations = null
        previous = null
    }
}

internal fun NodeDemandScope.hasStylePublisher(key: NestedStyleKey<*>? = null): Boolean {
    var found = false
    traverseAncestors(StyleNode::class.java) { candidate ->
        val publication = if (candidate is StyleNode) candidate.publication else null
        // A move can leave inherited publication links stale until styles resolve.
        found = publication != null && (key == null || publication.owns(key))
        !found
    }
    return found
}
