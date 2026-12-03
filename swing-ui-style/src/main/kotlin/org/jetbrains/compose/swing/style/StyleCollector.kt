// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocal
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.node.traverseAncestors
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastForEachReversed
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

    private val ancestorStyles = ArrayList<StyleNode>()

    /** The nested keys running, innermost last. */
    private val blockKeys = ArrayList<NestedStyleKey<*>>()

    /** The provider whose composition locals the running nested style reads; otherwise `null`. */
    private var localProvider: StyleNode? = null

    /** The kind whose default is running; `null` while the caller's style runs. */
    private var defaultKind: SwingStyleKind<*, *>? = null

    /**
     * Collects [node]'s [element] with its ancestor styles.
     *
     * @param element the declaration to collect for this resolve.
     */
    fun collect(element: StyleElement<*, *>) {
        val component = node.component
        var appliesAllComponents = true
        node.traverseAncestors(StyleTraversalKey) { style ->
            check(style is StyleNode) { "Style traversal key belongs to a style node" }
            if (style.component === component) {
                appliesAllComponents = false
            } else if (style.publication?.publishesAnything() == true) {
                ancestorStyles += style
            }
            true
        }
        val scope =
            element.execute(node.reusableScope(element), this, appliesAllComponents) { OwnedStyleScope(node) }
        // A component that declares no style keeps inheriting through Swing; it takes only AllComponents.
        if (element !== UnstyledStyleElement) inheritLocals(component)
        this.scope = scope
    }

    /**
     * Writes each local the nearest styled ancestor that set it provided, where the component's own style did not
     * set its property. A local set to `null` stops the walk for that property.
     */
    private fun inheritLocals(component: Component) {
        var stopped: Set<String>? = null
        ancestorStyles.fastForEach { style ->
            val locals = style.publication?.locals().orEmpty()
            for ((key, local) in locals) {
                if (collected.declares(key) || stopped?.contains(key) == true) {
                    continue
                }
                if (local.element == null) {
                    stopped = stopped.orEmpty() + key
                } else if (local.element.descriptor.handles(component)) {
                    declare(local.element)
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
        declaration(this@StyleCollector, value)
    }

    fun writeElement(element: SwingModifier.Element) = collected.write(element)

    fun declare(element: ComponentProperty<*>) = collected.declare(element)

    /**
     * Declares [element] on this component and provides [local] to descendants.
     *
     * @param element the declaration written on this component.
     * @param local the inherited declaration, with a `null` element to stop inheritance.
     */
    fun declareLocal(
        element: ComponentProperty<*>,
        local: ProvidedLocal,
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
        ancestorStyles.fastForEachReversed { style ->
            val styles = style.publication?.blocks(key).orEmpty()
            if (styles.isNotEmpty()) {
                val outerProvider = localProvider
                blockKeys.add(key)
                localProvider = style
                try {
                    styles.fastForEach { provided -> with(provided) { consumer.applyStyle() } }
                } finally {
                    localProvider = outerProvider
                    blockKeys.removeAt(blockKeys.lastIndex)
                }
            }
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

        /** Only [declare] assigns this, always an ArrayList it mutates in place. */
        private var multipleDeclarations: List<ComponentProperty<*>>? = null

        override val declarations: List<ComponentProperty<*>>
            get() {
                multipleDeclarations?.let { return it }
                val first = firstDeclaration ?: return emptyList()
                return listOf(first)
            }

        fun declares(name: String): Boolean =
            multipleDeclarations?.any { it.descriptor.name == name } ?: (firstDeclaration?.descriptor?.name == name)

        override val properties: List<SwingModifier.NodeElement<*, *>> get() = propertyElements.orEmpty()

        /** Property declarations mutated only by this collection. */
        private var propertyElements: List<SwingModifier.NodeElement<*, *>>? = null

        override val layoutElements: List<ParentLayoutElement> get() = declaredLayout.orEmpty()

        /** Layout declarations mutated only by this collection. */
        private var declaredLayout: List<ParentLayoutElement>? = null

        private var firstLocalName: String? = null
        private var firstLocal: ProvidedLocal? = null

        /** Only [provide] assigns this, always a LinkedHashMap it mutates in place. */
        private var multipleLocals: Map<String, ProvidedLocal>? = null
        private var singleLocals: Map<String, ProvidedLocal>? = null

        override val locals: Map<String, ProvidedLocal>
            get() {
                multipleLocals?.let { return it }
                singleLocals?.let { return it }
                val name = firstLocalName ?: return emptyMap()
                return Collections.singletonMap(name, checkNotNull(firstLocal)).also { singleLocals = it }
            }

        /** Sets the style local [name] to [local], keeping the position of a name already set. */
        fun provide(
            name: String,
            local: ProvidedLocal,
        ) {
            val multiple = multipleLocals
            val firstName = firstLocalName
            if (multiple != null) {
                (multiple as MutableMap<String, ProvidedLocal>)[name] = local
            } else if (firstName == null || firstName == name) {
                firstLocalName = name
                firstLocal = local
                singleLocals = null
            } else {
                val promoted = LinkedHashMap<String, ProvidedLocal>()
                promoted[firstName] = checkNotNull(firstLocal)
                promoted[name] = local
                multipleLocals = promoted
                firstLocalName = null
                firstLocal = null
            }
        }

        /**
         * Records [element] as the last descriptor declaration for its key, refusing it where a custom element of
         * the key refuses a second different declaration.
         */
        fun declare(element: ComponentProperty<*>) {
            val name = element.descriptor.name
            val previous = properties.fastFirstOrNull { it.key == name }
            check(previous == null || previous.allowsRedeclaration) { redeclarationMessage(name) }
            val multiple = multipleDeclarations
            val first = firstDeclaration
            if (multiple != null) {
                multiple as MutableList<ComponentProperty<*>>
                multiple.removeAll { it.descriptor.name == name }
                multiple.add(element)
            } else if (first == null || first.descriptor.name == name) {
                firstDeclaration = element
            } else {
                multipleDeclarations = arrayListOf(first, element)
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
                        previous == null && key is String && declares(key),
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
    }
}

/**
 * The scope of a [node]'s kind, which the node retains across resolves. It forwards to the collector the node binds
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
}

/** The targets of one resolve, in declaration order. */
internal interface StyleCollection {
    /** Descriptor-backed declarations in write order, with the last declaration of each key retained. */
    val declarations: List<ComponentProperty<*>>

    /** The elements, by element key, in write order, the last write of a property winning. */
    val properties: List<SwingModifier.NodeElement<*, *>>

    /** The parent-layout elements, by element key, in write order. */
    val layoutElements: List<ParentLayoutElement>

    /** The values set for style locals. */
    val locals: Map<String, ProvidedLocal>
}

/** A local's winning property and its element, or `null` to stop inheritance. */
internal class ProvidedLocal(
    val property: SwingStyleProperty<*>,
    val element: ComponentProperty<*>?,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is ProvidedLocal && property === other.property && sameDeclaration(element, other.element))

    override fun hashCode(): Int =
        31 * (31 * System.identityHashCode(property) + System.identityHashCode(element?.descriptor)) +
            (element?.value?.hashCode() ?: 0)
}

internal fun sameDeclaration(
    a: ComponentProperty<*>?,
    b: ComponentProperty<*>?,
): Boolean = a === b || (b != null && a?.let { it.sameOptions(b) && sameValue(it.value, b.value) } == true)

private fun ComponentProperty<*>.sameOptions(other: ComponentProperty<*>): Boolean {
    val sameWriter = descriptor === other.descriptor && rewriteOn == other.rewriteOn
    return sameWriter && restores == other.restores && alsoOverwrites == other.alsoOverwrites
}

private fun <V> sameValue(
    a: V,
    b: V,
): Boolean = a == b && (a is UIResource) == (b is UIResource)
