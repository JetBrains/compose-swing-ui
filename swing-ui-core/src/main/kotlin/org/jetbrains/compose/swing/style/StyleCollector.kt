// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocal
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.PropertyElement
import org.jetbrains.compose.swing.modifier.PropertySlotKey
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.requireSingleElementRole
import org.jetbrains.compose.swing.modifier.sameStyleTarget
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.node.traverseAncestors
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachReversed

/**
 * Collects one resolve of a style node's style into a [StyleCollection], one element per property, the last write of
 * a property winning, as in a modifier. Descriptor-backed properties come first, then custom elements, each group in
 * write order. One collector serves every node of a composition, one collect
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

    private val inherited = InheritedStyles()

    /** Whether the collected node is the component's first style declaration, so [AllComponents] styles apply. */
    private var isFirstOfComponent = true

    /** The kind whose default is running; `null` while the caller's style runs. */
    private var defaultKind: SwingStyleKind<*, *>? = null

    /**
     * Collects [node]'s [element] with its inherited styles, and returns what it wrote. The caller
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
            isFirstOfComponent = inherited.collect(node)
            val scope =
                element.execute(
                    node.reusableScope(element),
                    this,
                ) { scopeFor(node) }
            // A component that declares no style keeps inheriting through Swing; it takes only AllComponents.
            if (element !== UnstyledComponent.element) {
                inherited.applyLocals(checkNotNull(node.holder).component.javaClass, result, result::write)
            }
            result.scope = scope
            return result
        } finally {
            this.node = null
            collected = null
            inherited.clear()
        }
    }

    private fun scopeFor(owner: StyleNode): NestedStyleProviderScope =
        object : NestedStyleProviderScope by this {
            override val <T> CompositionLocal<T>.currentValue: T
                get() =
                    if (this@StyleCollector.node === owner) {
                        with(this@StyleCollector) { currentValue }
                    } else {
                        val holder = checkNotNull(owner.holder) { "Node is not attached" }
                        holder.observedCompositionLocals.read(this)
                    }
        }

    /**
     * Applies the styles provided for [AllComponents] where the collected node is the component's first style
     * declaration, then the kind's default with its write restriction, restoring the running kind on failure too.
     */
    fun <S : ComponentStyleScope> applyDefault(
        kind: SwingStyleKind<S, *>,
        scope: S,
    ) {
        if (isFirstOfComponent) inherited.applyBlocks(scope, AllComponents)
        val previous = defaultKind
        defaultKind = kind
        try {
            with(kind.default) { scope.applyStyle() }
        } finally {
            defaultKind = previous
        }
    }

    override fun <V> SwingStyleProperty<V>.provide(value: V) {
        check(defaultKind?.defaultAppliesOnlyNestedStyles != true || inherited.applyingBlock) {
            "The default of a nesting kind may only apply nested styles, but it provides a property outside one. " +
                "Build the kind with the SwingStyleKind constructor instead of nestingStyleKind."
        }
        declaration(this@StyleCollector, value)
    }

    fun writeElement(element: SwingModifier.Element) = checkNotNull(collected).write(element)

    fun declare(element: PropertyElement<*>) = checkNotNull(collected).declare(element)

    /**
     * Declares [element] on this component and provides [local] to descendants.
     *
     * @param element the declaration written on this component.
     * @param local the inherited declaration, with a `null` element to stop inheritance.
     */
    fun declareLocal(
        element: PropertyElement<*>,
        local: ProvidedLocal,
    ) {
        declare(element)
        checkNotNull(collected).locals[element.slotKey] = local
    }

    override val <T> CompositionLocal<T>.currentValue: T
        get() {
            val reading = checkNotNull(node) { "A composition local was read outside a collect" }
            val provider = inherited.localProvider ?: return reading.currentValueOf(this)
            val holder = checkNotNull(provider.holder) { "Node is not attached" }
            return holder.observedCompositionLocals.read(this)
        }

    /** Runs the styles the ancestors provide for [key] against this scope, farthest first. */
    override fun <S : ComponentStyleScope> S.applyNestedStyle(key: NestedStyleKey<in S>) {
        this@StyleCollector.inherited.applyBlocks(this, key)
    }

    override fun <S : ComponentStyleScope> provideNestedStyle(
        key: NestedStyleKey<S>,
        style: SwingStyle<S>,
    ) {
        check(!inherited.applyingBlock) {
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
        override val properties: List<SwingModifier.NodeElement<*, *>> get() = propertyElements

        /** Property declarations mutated only by this collection. */
        private val propertyElements = ArrayList<SwingModifier.NodeElement<*, *>>()

        override val layoutElements: List<ParentLayoutElement> get() = declaredLayout

        /** Layout declarations mutated only by this collection. */
        private val declaredLayout = ArrayList<ParentLayoutElement>()

        override val locals = LinkedHashMap<PropertySlotKey, ProvidedLocal>()

        override val nested = LinkedHashMap<NestedStyleKey<*>, MutableList<SwingStyle<ComponentStyleScope>>>()

        override var scope: ComponentStyleScope? = null

        /** The leading entries of [propertyElements] written through [declare]. */
        private var declaredCount = 0

        /** Records [element] as the last descriptor-backed value of its property, ahead of every custom element. */
        fun declare(element: PropertyElement<*>) {
            for (index in declaredCount - 1 downTo 0) {
                if (propertyElements[index].sameStyleTarget(element)) {
                    propertyElements.removeAt(index)
                    declaredCount--
                }
            }
            propertyElements.add(declaredCount++, element)
        }

        /** Records [element] as the last write for its key; rejects parent data modifiers. */
        fun write(element: SwingModifier.Element) {
            element.requireSingleElementRole()
            when {
                element is SwingModifier.NodeElement<*, *> -> {
                    element.requireRedeclarationAllowed(
                        propertyElements.fastFirstOrNull { it.sameStyleTarget(element) },
                    )
                    for (index in propertyElements.lastIndex downTo declaredCount) {
                        if (propertyElements[index].sameStyleTarget(element)) propertyElements.removeAt(index)
                    }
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
            propertyElements.clear()
            declaredCount = 0
            declaredLayout.clear()
            locals.clear()
            nested.clear()
            scope = null
            spare = this
        }
    }
}

/** The ancestor inputs and the nested blocks currently being applied during one style resolution. */
private class InheritedStyles {
    private val publishers = ArrayList<StyleNode>()
    private val blockKeys = ArrayList<NestedStyleKey<*>>()

    val applyingBlock: Boolean get() = blockKeys.isNotEmpty()

    var localProvider: StyleNode? = null
        private set

    fun collect(node: StyleNode): Boolean {
        var isFirstOfComponent = true
        node.traverseAncestors(StyleNode::class.java) { ancestor ->
            if (ancestor is StyleNode) {
                if (ancestor.holder === node.holder) {
                    isFirstOfComponent = false
                } else if (ancestor.providedStyles !== ProvidedStyles.Empty) {
                    publishers.add(ancestor)
                }
            }
            true
        }
        return isFirstOfComponent
    }

    /**
     * Writes each local the nearest styled ancestor that set it provided, where the component's own style did not
     * set its property. A local set to `null` stops the walk for that property.
     */
    inline fun applyLocals(
        componentClass: Class<*>,
        collected: StyleCollection,
        declare: (PropertyElement<*>) -> Unit,
    ) {
        var stopped: Set<PropertySlotKey>? = null
        publishers.fastForEach { style ->
            for ((key, local) in style.providedStyles.locals) {
                if (
                    collected.properties.any {
                        it is PropertyElement<*> && it.slotKey == key
                    } || stopped?.contains(key) == true
                ) {
                    continue
                }
                if (local.element == null) {
                    stopped = stopped.orEmpty() + key
                } else if (local.element.handlesComponent(componentClass)) {
                    declare(local.element)
                }
            }
        }
    }

    fun applyBlocks(
        consumer: ComponentStyleScope,
        key: NestedStyleKey<*>,
    ) {
        check(key !in blockKeys) {
            "applyNestedStyle($key) runs inside a provideNestedStyle block for $key, which it would run again " +
                "without end. Remove applyNestedStyle($key) from that block."
        }
        publishers.fastForEachReversed { style ->
            val blocks = style.providedStyles.nested[key]?.value
            if (blocks != null) {
                val outerProvider = localProvider
                blockKeys.add(key)
                localProvider = style
                try {
                    blocks.fastForEach { provided -> with(provided) { consumer.applyStyle() } }
                } finally {
                    localProvider = outerProvider
                    blockKeys.removeAt(blockKeys.lastIndex)
                }
            }
        }
    }

    fun clear() {
        publishers.clear()
        blockKeys.clear()
        localProvider = null
    }
}

/** What a collect wrote, which its caller reads until it [releases][release] it. */
internal interface StyleCollection {
    /**
     * The elements, by element key, the last write of a property winning: descriptor-backed properties first, then
     * custom elements, each group in write order.
     */
    val properties: List<SwingModifier.NodeElement<*, *>>

    /** The parent-layout elements, by element key, in write order. */
    val layoutElements: List<ParentLayoutElement>

    /** The values set for style locals. */
    val locals: Map<PropertySlotKey, ProvidedLocal>

    /** The nested blocks in declaration order for each key. */
    val nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>>

    /** The scope of the node's kind and state this collect ran against. */
    val scope: ComponentStyleScope?

    /** Hands this collection back to its collector for reuse; nothing may read it afterwards. */
    fun release()
}

/** A local's winning property and its element, or `null` to stop inheritance. */
internal data class ProvidedLocal(
    val property: SwingStyleProperty<*>,
    val element: PropertyElement<*>?,
)
