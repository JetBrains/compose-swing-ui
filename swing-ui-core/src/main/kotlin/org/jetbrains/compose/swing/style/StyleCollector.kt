// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocal
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.requireSingleElementRole
import org.jetbrains.compose.swing.node.readCompositionLocal
import org.jetbrains.compose.swing.node.visitAncestorNodes
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component
import javax.swing.plaf.UIResource

/**
 * Collects one resolve of a style node's style into a [StyleCollection], one element per property in write order, the
 * last write of a property winning, as in a modifier. One collector serves every node of a composition, one collect
 * at a time.
 *
 * The order is the styles provided for [AllComponents], once per component, then the kind's default style, then
 * the caller's style, then each style local an ancestor provided that none of them set. The ancestors are the styled
 * nodes along the component's parent links.
 *
 * A nested block runs against the consuming scope, with composition locals from its provider.
 */
internal class StyleCollector : NestedStyleProviderScope {
    /** The node whose style is being collected; `null` between collects. */
    private var node: StyleNode? = null

    /** What the running collect writes into; `null` between collects. */
    private var collected: Collected? = null

    /** A cleared collection a collect takes, so one owner allocates one for the collects that do not overlap. */
    private var spare: Collected? = null

    private val ancestorStyles = ArrayList<StyleNode>()

    /** The nested keys running, innermost last. */
    private val blockKeys = ArrayList<NestedStyleKey<*>>()

    /** The provider whose composition locals the running nested style reads; otherwise `null`. */
    private var localProvider: StyleNode? = null

    /** The kind whose default is running; `null` while the caller's style runs. */
    private var defaultKind: SwingStyleKind<*, *>? = null

    /**
     * Collects [node]'s [element] with its ancestor styles and returns what it wrote. The caller
     * [releases][StyleCollection.release] the result once it has read it, which may run other collects.
     *
     * @param node the consumer whose style is resolved.
     * @param element the declaration to collect for this resolve.
     */
    fun collect(
        node: StyleNode,
        element: StyleElement<*, *>,
    ): StyleCollection {
        check(this.node == null) {
            "A style collect started while the collect of another style node is running. " +
                "A style must not resolve another component's style."
        }
        val result = spare ?: Collected()
        spare = null
        this.node = node
        collected = result
        try {
            checkNotNull(node.holder).visitAncestorNodes(StyleTraversalKey) { style ->
                check(style is StyleNode) { "Style traversal key belongs to a style node" }
                if (style.readPublication { published -> published !== ProvidedStyles.Empty }) {
                    ancestorStyles += style
                }
                true
            }
            val scope = element.execute(node.reusableScope(element), this) { scopeFor(node) }
            // A component that declares no style keeps inheriting through Swing; it takes only AllComponents.
            if (element !== UnstyledComponent) inheritLocals(checkNotNull(node.holder).component)
            result.scope = scope
            return result
        } finally {
            this.node = null
            ancestorStyles.clear()
            collected = null
            blockKeys.clear()
            localProvider = null
        }
    }

    private fun scopeFor(owner: StyleNode): NestedStyleProviderScope =
        object : NestedStyleProviderScope by this {
            override val <T> CompositionLocal<T>.currentValue: T
                get() =
                    if (this@StyleCollector.node === owner) {
                        with(this@StyleCollector) { currentValue }
                    } else {
                        this@StyleCollector.node?.readsCompositionLocals = true
                        checkNotNull(owner.holder).readCompositionLocal(this)
                    }
        }

    /**
     * Writes each local the nearest styled ancestor that set it provided, where the component's own style did not
     * set its property. A local set to `null` stops the walk for that property.
     */
    private fun inheritLocals(component: Component) {
        var stopped: Set<String>? = null
        ancestorStyles.fastForEach { style ->
            val locals = style.readPublication { it.locals }
            for ((key, local) in locals) {
                if (
                    checkNotNull(collected) { "A style property was provided outside a collect" }.declarations.any {
                        it.descriptor.name == key
                    } || stopped?.contains(key) == true
                ) {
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

    fun writeElement(element: SwingModifier.Element) = checkNotNull(collected).write(element)

    fun declare(element: ComponentProperty<*>) = checkNotNull(collected).declare(element)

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
        checkNotNull(collected).locals[element.descriptor.name] = local
    }

    override val <T> CompositionLocal<T>.currentValue: T
        get() {
            val reading = checkNotNull(node) { "A composition local was read outside a collect" }
            reading.readsCompositionLocals = true
            return checkNotNull((localProvider ?: reading).holder).readCompositionLocal(this)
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
            val styles = style.readPublication { it.nested[key] }?.value
            if (styles != null) {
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
        checkNotNull(collected) { "A style property was provided outside a collect" }
            .nested
            .getOrPut(key) { ArrayList() }
            .add(provided)
    }

    /** The collection a collect of this collector writes into, recycled through [spare] once released. */
    private inner class Collected : StyleCollection {
        override val declarations = ArrayList<ComponentProperty<*>>()

        override val properties: List<SwingModifier.NodeElement<*, *>> get() = propertyElements

        /** Property declarations mutated only by this collection. */
        private val propertyElements = ArrayList<SwingModifier.NodeElement<*, *>>()

        override val layoutElements: List<ParentLayoutElement> get() = declaredLayout

        /** Layout declarations mutated only by this collection. */
        private val declaredLayout = ArrayList<ParentLayoutElement>()

        override val locals = LinkedHashMap<String, ProvidedLocal>()

        override val nested = LinkedHashMap<NestedStyleKey<*>, MutableList<SwingStyle<ComponentStyleScope>>>()

        override var scope: ComponentStyleScope? = null

        /**
         * Records [element] as the last descriptor declaration for its key, refusing it where a custom element of
         * the key refuses a second different declaration.
         */
        fun declare(element: ComponentProperty<*>) {
            val name = element.descriptor.name
            val previous = propertyElements.fastFirstOrNull { it.key == name }
            check(previous == null || previous.allowsRedeclaration) { redeclarationMessage(name) }
            declarations.removeAll { it.descriptor.name == name }
            declarations.add(element)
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
            element.requireSingleElementRole()
            when {
                element is SwingModifier.NodeElement<*, *> -> {
                    require(!element.additive) {
                        "A style property built ${element.javaClass.name}, an additive element, which a style would " +
                            "collapse with another of its key. Declare it in the component's modifier instead."
                    }
                    val key = element.key
                    val previous = propertyElements.fastFirstOrNull { it.key == key }
                    requireRedeclarationAllowed(
                        element,
                        previous,
                        previous == null && declarations.fastFirstOrNull { it.descriptor.name == key } != null,
                    )
                    propertyElements.removeAll { it.key == key }
                    propertyElements.add(element)
                }

                element is ParentLayoutElement && element !is ParentDataModifier && !element.additive -> {
                    val key = element.key
                    declaredLayout.removeAll { it.key == key }
                    declaredLayout.add(element)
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

        override fun release() {
            declarations.clear()
            propertyElements.clear()
            declaredLayout.clear()
            locals.clear()
            nested.clear()
            scope = null
            spare = this
        }
    }
}

/** What a collect wrote, which its caller reads until it [releases][release] it. */
internal interface StyleCollection {
    /** Descriptor-backed declarations in write order, with the last declaration of each key retained. */
    val declarations: List<ComponentProperty<*>>

    /** The elements, by element key, in write order, the last write of a property winning. */
    val properties: List<SwingModifier.NodeElement<*, *>>

    /** The parent-layout elements, by element key, in write order. */
    val layoutElements: List<ParentLayoutElement>

    /** The values set for style locals. */
    val locals: Map<String, ProvidedLocal>

    /** The nested blocks in declaration order for each key. */
    val nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>>

    /** The scope of the node's kind and state this collect ran against. */
    val scope: ComponentStyleScope?

    /** Hands this collection back to its collector for reuse; nothing may read it afterwards. */
    fun release()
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
