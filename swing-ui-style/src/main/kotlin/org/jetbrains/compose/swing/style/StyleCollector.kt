// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.animation.core.AnimationSpec
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.node.traverseAncestors
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import java.awt.Component
import java.util.Collections
import javax.swing.plaf.UIResource

/**
 * Collects one resolve of a style node's style into a [StyleCollection], one element per property in write order, the
 * last write of a property winning, as in a modifier. A collector serves one resolve of [node] through publication.
 *
 * The order is the styles provided for [AllComponents], once per component, then the kind's default style, then
 * the caller's style, then each style local an ancestor provided that none of them set. The ancestors are the styled
 * nodes along the component's parent links.
 *
 * A nested block runs against the consuming scope, with composition locals from its provider.
 */
internal class StyleCollector(
    /** The node whose style is collected. */
    private val node: StyleNode,
) : NestedStyleProviderScope {
    /** What the collect writes into. */
    private val collected = Collected()

    val collection: StyleCollection get() = collected

    lateinit var scope: ComponentStyleScope
        private set

    private var nestedStyles: Map<NestedStyleKey<*>, MutableList<SwingStyle<ComponentStyleScope>>>? = null

    val nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>> get() = nestedStyles.orEmpty()

    private var publication: StylePublication? = null

    /** The nested keys running, innermost last. */
    private val blockKeys = ArrayList<NestedStyleKey<*>>()

    /** The provider whose composition locals the running nested style reads; otherwise `null`. */
    private var localProvider: StyleNode? = null

    /** The kind whose default is running; `null` while the caller's style runs. */
    private var defaultKind: SwingStyleKind<*, *>? = null

    private var activeSpecs: AnimationSpecs? = null

    /** The property being written, for its interpolation. */
    private var writing: SwingStyleProperty<*>? = null

    /**
     * Collects [node]'s [element] with its ancestor styles.
     *
     * @param element the declaration to collect for this resolve.
     */
    fun collect(element: StyleElement<*, *>) {
        val component = node.component
        var appliesAllComponents = true
        publication =
            Snapshot.withoutReadObservation {
                var publisher: StyleNode? = null
                node.traverseAncestors(StyleNode::class.java) { ancestor ->
                    if (ancestor !is StyleNode) return@traverseAncestors true
                    if (ancestor.component === component) {
                        appliesAllComponents = false
                    } else if (ancestor.publication != null) {
                        publisher = ancestor
                    }
                    publisher == null
                }
                publisher?.reconcilePublication()
            }
        publication?.observedShape
        val scope =
            element.execute(node.reusableScope(element), this, appliesAllComponents) { OwnedStyleScope(node) }
        // A component that declares no style keeps inheriting through Swing; it takes only AllComponents.
        if (element.inheritsStyleLocals) inheritLocals(component)
        this.scope = scope
    }

    /**
     * Writes each local the nearest styled ancestor that set it provided, where the component's own style did not
     * set its property. A local set to `null` stops the walk for that property.
     */
    private fun inheritLocals(component: Component) {
        publication?.visitLocals { local ->
            when {
                collected.declaration(local.descriptor.name) != null || local.value == null -> {
                    true
                }

                !local.descriptor.handles(component) -> {
                    false
                }

                else -> {
                    writing = local.property
                    try {
                        declare(local.declaration())
                    } finally {
                        writing = null
                    }
                    true
                }
            }
        }
    }

    /**
     * Applies the styles provided for [AllComponents] where [appliesAllComponents], then the kind's default with its
     * write restriction, restoring the running kind on failure too.
     */
    fun <S : ComponentStyleScope> applyDefault(
        kind: SwingStyleKind<S, *>,
        scope: S,
        appliesAllComponents: Boolean,
    ) {
        if (appliesAllComponents) applyProvidedStyles(scope, AllComponents)
        val previous = defaultKind
        defaultKind = kind
        try {
            with(kind.default) { scope.applyStyle() }
        } finally {
            defaultKind = previous
        }
    }

    override fun <V> SwingStyleProperty<V>.provide(value: V) {
        check(defaultKind?.defaultAppliesOnlyNestedStyles != true || blockKeys.isNotEmpty()) {
            "The default of a nesting kind may only apply nested styles, but it provides a property outside one. " +
                "Build the kind with the SwingStyleKind constructor instead of nestingStyleKind."
        }
        writing = this
        try {
            declaration(this@StyleCollector, value)
        } finally {
            writing = null
        }
    }

    /**
     * Runs [block] so that the properties it writes animate under [toSpec] and [fromSpec]; the innermost block's
     * specs win.
     */
    override fun animate(
        toSpec: AnimationSpec<Float>,
        fromSpec: AnimationSpec<Float>,
        block: () -> Unit,
    ) {
        val previous = activeSpecs
        activeSpecs = AnimationSpecs(toSpec, fromSpec)
        try {
            block()
        } finally {
            activeSpecs = previous
        }
    }

    fun writeElement(element: SwingModifier.Element) {
        collected.write(element)
        val specs = activeSpecs
        when {
            element is SwingModifier.NodeElement<*, *> -> {
                val key = element.key
                (key as? String)?.let { collected.writeInterpolation(it, null) }
                if (specs != null) collected.animationWrites().write(key, specs)
            }

            element is ParentLayoutElement && specs != null -> {
                collected.animationWrites().write(LayoutAnimationKey(element.key), specs)
            }
        }
    }

    fun declare(element: ComponentProperty<*>) {
        collected.declare(element)
        val name = element.descriptor.name
        collected.writeInterpolation(name, writing?.interpolate)
        activeSpecs?.let { collected.animationWrites().write(name, it) }
    }

    /**
     * Declares [element] on this component and provides [local] to descendants.
     *
     * @param element the declaration written on this component.
     * @param local the inherited declaration, with a `null` element to stop inheritance.
     */
    fun declareLocal(
        element: ComponentProperty<*>,
        local: ProvidedLocal<*>,
    ) {
        declare(element)
        collected.provide(element.descriptor.name, local)
    }

    override val <T> CompositionLocal<T>.currentValue: T
        get() {
            return (localProvider ?: node).currentValueOf(this)
        }

    /** Runs the styles the ancestors provide for [key] against this scope, farthest first. */
    override fun <S : ComponentStyleScope> S.applyNestedStyle(key: NestedStyleKey<in S>) {
        // The block would run the providers of key again, and so itself, without end.
        check(key !in this@StyleCollector.blockKeys) {
            "applyNestedStyle($key) runs inside a provideNestedStyle block for $key, which it would run again " +
                "without end. Remove applyNestedStyle($key) from that block."
        }
        this@StyleCollector.applyProvidedStyles(this, key)
    }

    private fun applyProvidedStyles(
        consumer: ComponentStyleScope,
        key: NestedStyleKey<*>,
    ) {
        val providers = publication?.blocks(key) ?: return
        providers.observe()
        val outerProvider = localProvider
        blockKeys.add(key)
        try {
            providers.farthestFirst { provided ->
                localProvider = provided.provider
                provided.styles.fastForEach { style -> with(style) { consumer.applyStyle() } }
            }
        } finally {
            localProvider = outerProvider
            blockKeys.removeAt(blockKeys.lastIndex)
        }
    }

    override fun <S : ComponentStyleScope> provideNestedStyle(
        key: NestedStyleKey<S>,
        style: SwingStyle<S>,
    ) {
        check(blockKeys.isEmpty()) {
            "provideNestedStyle($key) cannot run inside a provideNestedStyle block. " +
                "Provide the inner key from the component's own style instead."
        }
        // applyNestedStyle accepts only a subtype of the invariant key's scope S.
        @Suppress("UNCHECKED_CAST")
        val provided = style as SwingStyle<ComponentStyleScope>
        // Only this method assigns nestedStyles, always a LinkedHashMap.
        val existing = nestedStyles as MutableMap<NestedStyleKey<*>, MutableList<SwingStyle<ComponentStyleScope>>>?
        val styles = existing ?: LinkedHashMap<NestedStyleKey<*>, MutableList<SwingStyle<ComponentStyleScope>>>()
        nestedStyles = styles
        styles.getOrPut(key) { ArrayList() }.add(provided)
    }

    /** The collection a collect of this collector writes into. */
    private class Collected : StyleCollection {
        private var firstDeclaration: ComponentProperty<*>? = null

        private var multipleDeclarations: MultipleDeclarations? = null

        private var declarationSnapshot: List<ComponentProperty<*>>? = null

        override val declarations: List<ComponentProperty<*>>
            get() {
                declarationSnapshot?.let { return it }
                val multiple = multipleDeclarations?.byName
                if (multiple != null) return multiple.values.toList().also { declarationSnapshot = it }
                val first = firstDeclaration ?: return emptyList()
                return listOf(first)
            }

        override fun declaration(name: String): ComponentProperty<*>? =
            multipleDeclarations?.byName?.get(name) ?: firstDeclaration?.takeIf { it.descriptor.name == name }

        override val properties: List<SwingModifier.NodeElement<*, *>> get() = propertyElements.orEmpty()

        /** Property declarations mutated only by this collection. */
        private var propertyElements: List<SwingModifier.NodeElement<*, *>>? = null

        override val layoutElements: List<ParentLayoutElement> get() = declaredLayout.orEmpty()

        /** Layout declarations mutated only by this collection. */
        private var declaredLayout: List<ParentLayoutElement>? = null

        private var firstLocalName: String? = null
        private var firstLocal: ProvidedLocal<*>? = null

        /** Only [provide] assigns this, always a LinkedHashMap it mutates in place. */
        private var multipleLocals: Map<String, ProvidedLocal<*>>? = null
        private var singleLocals: Map<String, ProvidedLocal<*>>? = null

        override val locals: Map<String, ProvidedLocal<*>>
            get() {
                multipleLocals?.let { return it }
                singleLocals?.let { return it }
                val name = firstLocalName ?: return emptyMap()
                return Collections.singletonMap(name, checkNotNull(firstLocal)).also { singleLocals = it }
            }

        /** Sets the style local [name] to [local], keeping the position of a name already set. */
        fun provide(
            name: String,
            local: ProvidedLocal<*>,
        ) {
            val multiple = multipleLocals
            val firstName = firstLocalName
            if (multiple != null) {
                (multiple as MutableMap<String, ProvidedLocal<*>>)[name] = local
            } else if (firstName == null || firstName == name) {
                firstLocalName = name
                firstLocal = local
                singleLocals = null
            } else {
                val promoted = LinkedHashMap<String, ProvidedLocal<*>>()
                promoted[firstName] = checkNotNull(firstLocal)
                promoted[name] = local
                multipleLocals = promoted
                firstLocalName = null
                firstLocal = null
            }
        }

        override var animation: AnimationWrites? = null
            private set

        private var interpolationKey: String? = null
        private var firstInterpolation: ErasedInterpolation? = null

        override fun interpolation(key: String): ErasedInterpolation? =
            if (key == interpolationKey) firstInterpolation else animation?.interpolations?.get(key)

        fun writeInterpolation(
            key: String,
            interpolate: ErasedInterpolation?,
        ) {
            val writes = animation
            val firstKey = interpolationKey
            if (writes != null && writes.interpolations.isNotEmpty()) {
                writes.writeInterpolation(key, interpolate)
            } else if (firstKey == null || firstKey == key) {
                interpolationKey = if (interpolate == null) null else key
                firstInterpolation = interpolate
            } else if (interpolate != null) {
                val first = checkNotNull(firstInterpolation)
                val promoted = animationWrites()
                promoted.writeInterpolation(firstKey, first)
                promoted.writeInterpolation(key, interpolate)
                interpolationKey = null
                firstInterpolation = null
            }
        }

        override fun animationTargets(): StyleCollection {
            val first = firstDeclaration ?: return this
            val local = firstLocal
            return when {
                animation != null || propertyElements != null || declaredLayout != null -> this

                interpolationKey != null && interpolationKey != first.descriptor.name -> this

                local != null && firstLocalName == first.descriptor.name && local.declaration() === first &&
                    local.interpolation(first.descriptor.name) === firstInterpolation -> local

                else -> SinglePropertyTargets(first, locals, firstInterpolation)
            }
        }

        fun animationWrites(): AnimationWrites = animation ?: AnimationWrites().also { animation = it }

        /**
         * Records [element] as the last descriptor declaration for its key, refusing it where a custom element of
         * the key refuses a second different declaration.
         */
        fun declare(element: ComponentProperty<*>) {
            val name = element.descriptor.name
            val previous = properties.fastFirstOrNull { it.key == name }
            check(previous == null || previous.allowsRedeclaration) { redeclarationMessage(name) }
            val multiple = multipleDeclarations?.byName
            val first = firstDeclaration
            if (multiple != null) {
                multiple.remove(name)
                multiple[name] = element
                declarationSnapshot = null
            } else if (first == null || first.descriptor.name == name) {
                firstDeclaration = element
            } else {
                multipleDeclarations =
                    MultipleDeclarations().also {
                        it.byName[first.descriptor.name] = first
                        it.byName[name] = element
                    }
                firstDeclaration = null
            }
        }

        private fun redeclarationMessage(name: String) =
            "$name is declared twice on this component with different values; a component holds one: declare it once."

        /** Refuses [element] where it replaces a declaration of its key that either side disallows replacing. */
        private fun requireRedeclarationAllowed(
            element: SwingModifier.NodeElement<*, *>,
            previous: SwingModifier.NodeElement<*, *>?,
            declaredBefore: Boolean,
        ) {
            val refused =
                if (previous != null) {
                    !(element.allowsRedeclaration && previous.allowsRedeclaration) && element != previous
                } else {
                    declaredBefore && !element.allowsRedeclaration
                }
            check(!refused) { redeclarationMessage(element.name) }
        }

        /** Records [element] as the last write for its key; rejects additive elements and parent data modifiers. */
        fun write(element: SwingModifier.Element) {
            when {
                element is SwingModifier.NodeElement<*, *> -> {
                    require(element !is ParentLayoutElement) {
                        "A style property built ${element.javaClass.name}, which both writes a component through " +
                            "SwingModifier.NodeElement and declares layout data to its parent through " +
                            "ParentLayoutElement. Split it into one element for each responsibility."
                    }
                    require(!element.additive) {
                        "A style property built ${element.javaClass.name}, an additive element, which a style would " +
                            "collapse with another of its key. Declare it in the component's modifier instead."
                    }
                    val key = element.key
                    val existing = properties
                    val previousIndex = existing.firstMatchingIndex { it.key == key }
                    val previous = existing.getOrNull(previousIndex)
                    requireRedeclarationAllowed(
                        element,
                        previous,
                        previous == null && key is String && declaration(key) != null,
                    )
                    // Only this branch assigns propertyElements, always an ArrayList.
                    val current = propertyElements as ArrayList<SwingModifier.NodeElement<*, *>>?
                    val elements = current ?: ArrayList<SwingModifier.NodeElement<*, *>>()
                    propertyElements = elements
                    if (previousIndex >= 0) elements.removeAt(previousIndex)
                    elements.add(element)
                }

                element is ParentLayoutElement && element !is ParentDataModifier && !element.additive -> {
                    val key = element.key
                    // Only this branch assigns declaredLayout, always an ArrayList.
                    val current = declaredLayout as ArrayList<ParentLayoutElement>?
                    val elements = current ?: ArrayList<ParentLayoutElement>()
                    declaredLayout = elements
                    val previousIndex = elements.firstMatchingIndex { it.key == key }
                    if (previousIndex >= 0) elements.removeAt(previousIndex)
                    elements.add(element)
                }

                else -> {
                    throw IllegalArgumentException(
                        "A style property built ${element.javaClass.name}, but a style property's element is a " +
                            "SwingModifier.NodeElement or a ParentLayoutElement that folds no parent data and is not " +
                            "additive. Declare it in the component's modifier instead.",
                    )
                }
            }
        }

        private inline fun <T> List<T>.firstMatchingIndex(matches: (T) -> Boolean): Int {
            fastForEachIndexed { index, value -> if (matches(value)) return index }
            return -1
        }

        private class MultipleDeclarations {
            val byName = LinkedHashMap<String, ComponentProperty<*>>()
        }
    }
}

/**
 * The scope of a style node's kind, which the node retains across resolves. It forwards to the collector the node binds
 * while it resolves, and refuses a style call made at any other time.
 */
internal class OwnedStyleScope(
    private val owner: StyleNode,
) : NestedStyleProviderScope {
    private val collector: StyleCollector
        get() = checkNotNull(owner.collector) { "A style property was provided outside a collect" }

    override fun <V> SwingStyleProperty<V>.provide(value: V) {
        with(collector) { this@provide.provide(value) }
    }

    override val <T> CompositionLocal<T>.currentValue: T
        get() = owner.collector?.let { with(it) { this@currentValue.currentValue } } ?: owner.currentValueOf(this)

    override fun <S : ComponentStyleScope> S.applyNestedStyle(key: NestedStyleKey<in S>) {
        with(this@OwnedStyleScope.collector) { this@applyNestedStyle.applyNestedStyle(key) }
    }

    override fun <S : ComponentStyleScope> provideNestedStyle(
        key: NestedStyleKey<S>,
        style: SwingStyle<S>,
    ) = collector.provideNestedStyle(key, style)

    override fun animate(
        toSpec: AnimationSpec<Float>,
        fromSpec: AnimationSpec<Float>,
        block: () -> Unit,
    ) = collector.animate(toSpec, fromSpec, block)
}

/** The targets and animation options of one resolve, in declaration order. */
internal interface StyleCollection {
    /** Descriptor-backed declarations in write order, with the last declaration of each key retained. */
    val declarations: List<ComponentProperty<*>>

    fun declaration(name: String): ComponentProperty<*>?

    /** The elements, by element key, in write order, the last write of a property winning. */
    val properties: List<SwingModifier.NodeElement<*, *>>

    /** The parent-layout elements, by element key, in write order. */
    val layoutElements: List<ParentLayoutElement>

    /** The values set for style locals. */
    val locals: Map<String, ProvidedLocal<*>>

    fun local(name: String): ProvidedLocal<*>? = locals[name]

    /** Animation options, allocated for animated writes or multiple interpolating properties. */
    val animation: AnimationWrites?

    fun interpolation(key: String): ErasedInterpolation?

    fun animationTargets(): StyleCollection = this
}

private class SinglePropertyTargets(
    private val property: ComponentProperty<*>,
    override val locals: Map<String, ProvidedLocal<*>>,
    private val interpolate: ErasedInterpolation?,
) : StyleCollection {
    override val declarations: List<ComponentProperty<*>> get() = listOf(property)
    override val properties: List<SwingModifier.NodeElement<*, *>> get() = emptyList()
    override val layoutElements: List<ParentLayoutElement> get() = emptyList()
    override val animation: AnimationWrites? get() = null

    override fun declaration(name: String): ComponentProperty<*>? = property.takeIf { it.descriptor.name == name }

    override fun interpolation(key: String): ErasedInterpolation? =
        if (key == property.descriptor.name) interpolate else null
}

/** The published value and write options of a style local. A null value stops inheritance. */
internal class ProvidedLocal<V>(
    val property: SwingStyleProperty<*>,
    private val element: ComponentProperty<V>,
) : StyleCollection {
    val descriptor: ComponentPropertyDescriptor<*, V> get() = element.descriptor
    val value: V get() = element.value

    override val declarations: List<ComponentProperty<*>> get() = listOf(element)
    override val properties: List<SwingModifier.NodeElement<*, *>> get() = emptyList()
    override val layoutElements: List<ParentLayoutElement> get() = emptyList()
    override val locals: Map<String, ProvidedLocal<*>> get() = Collections.singletonMap(descriptor.name, this)
    override val animation: AnimationWrites? get() = null

    override fun declaration(name: String): ComponentProperty<*>? = element.takeIf { descriptor.name == name }

    override fun local(name: String): ProvidedLocal<*>? = takeIf { descriptor.name == name }

    override fun interpolation(key: String): ErasedInterpolation? =
        if (key == descriptor.name) property.interpolate else null

    fun declaration(): ComponentProperty<V> = element

    fun matches(element: ComponentProperty<*>): Boolean =
        sameValue(value, element.value) &&
            (value == null || this.element.sameOptions(element))

    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is ProvidedLocal<*> && property === other.property && sameValue(value, other.value) &&
                    (
                        value == null ||
                            (
                                descriptor === other.descriptor && element.rewriteOn == other.element.rewriteOn &&
                                    element.restores == other.element.restores &&
                                    element.alsoOverwrites == other.element.alsoOverwrites
                            )
                    )
            )

    override fun hashCode(): Int =
        listOf(
            System.identityHashCode(property),
            System.identityHashCode(descriptor.takeIf { value != null }),
            value?.hashCode() ?: 0,
            element.restores.takeIf { value != null },
            element.rewriteOn.takeIf { value != null },
            element.alsoOverwrites.takeIf { value != null },
        ).hashCode()
}

internal fun ComponentProperty<*>.sameOptions(other: ComponentProperty<*>): Boolean {
    val sameWriter = descriptor === other.descriptor && rewriteOn == other.rewriteOn
    return sameWriter && restores == other.restores && alsoOverwrites == other.alsoOverwrites
}

internal fun <V> sameValue(
    a: V,
    b: V,
): Boolean = a == b && (a is UIResource) == (b is UIResource)
