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
 * Adapted from androidx.compose.foundation.style.StylePropertyCollector in AndroidX's foundation; see this module's
 * META-INF/NOTICE for the synced version.
 */

package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocal
import org.jetbrains.compose.swing.animation.core.AnimationSpec
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentRequirementElement
import org.jetbrains.compose.swing.layout.ParentSlotElement
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.acceptsProperty
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachReversed

/**
 * Collects one resolve of a style node's style into a [StyleCollection], one element per property, the last write of
 * a property winning, as in a modifier. Descriptor-backed properties come first, then custom elements, each group in
 * write order. One collector serves each style node's kind scope, one collect at a time.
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

    private val inherited = InheritedStyles()

    /** Whether the collected node is the component's first style declaration, so [AllComponents] styles apply. */
    private var isFirstOfComponent = true

    /** The specs of the innermost `animate` block running; `null` outside one. */
    private var animationSpecs: AnimationSpecs? = null

    /** The kind whose default is running; `null` while the caller's style runs. */
    private var defaultKind: SwingStyleKind<*, *>? = null

    /**
     * Collects [node]'s [element] with its inherited styles, and returns what it wrote. The caller
     * [releases][StyleCollection.release] the result once it has read it, which may run other collects.
     *
     * @param node the consumer whose style is resolved.
     * @param element the declaration to collect for this resolve.
     * @param reusable the [scope][StyleCollection.scope] of an earlier collect with this element's kind and state, or
     *   `null`.
     * @param publishers the ancestors that provide styles, nearest first.
     * @param isFirstOfComponent whether no style of the component precedes [node].
     */
    fun collect(
        node: StyleNode,
        element: StyleElement<*, *>,
        reusable: ComponentStyleScope?,
        publishers: List<StyleNode>,
        isFirstOfComponent: Boolean,
    ): StyleCollection {
        check(this.node == null) {
            "A style collect started while the collect of another style node is running. " +
                "A style must not resolve another component's style."
        }
        val result = Collected()
        this.node = node
        collected = result
        try {
            this.isFirstOfComponent = isFirstOfComponent
            inherited.publishers = publishers
            val scope = element.execute(reusable, this) { scopeFor(node) }
            // A component that declares no style keeps inheriting through Swing; it takes only AllComponents.
            if (element !== UnstyledComponent.element) {
                inherited.applyLocals(node, result, result::declare)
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
                        owner.currentValueOf(this)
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

    override fun animate(
        toSpec: AnimationSpec<Float>,
        fromSpec: AnimationSpec<Float>,
        block: () -> Unit,
    ) {
        val outer = animationSpecs
        animationSpecs = AnimationSpecs(toSpec, fromSpec)
        try {
            block()
        } finally {
            animationSpecs = outer
        }
    }

    fun writeElement(element: SwingModifier.Element) = checkNotNull(collected).write(element)

    fun declare(value: StyleValue<*>) = checkNotNull(collected).declare(value)

    /**
     * Declares [value] on this component and provides [local] to descendants.
     *
     * @param value the declaration written on this component.
     * @param local the inherited declaration, with a `null` value to stop inheritance.
     */
    fun declareLocal(
        value: StyleValue<*>,
        local: ProvidedLocal,
    ) {
        declare(value)
        checkNotNull(collected).locals[value.slot] = local
    }

    override val <T> CompositionLocal<T>.currentValue: T
        get() {
            val reading = checkNotNull(node) { "A composition local was read outside a collect" }
            return (inherited.localProvider ?: reading).currentValueOf(this)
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

    /** The collection a collect of this collector writes into. */
    private inner class Collected : StyleCollection {
        override val values: List<StyleValue<*>> get() = declaredValues

        /** Descriptor-backed declarations mutated only by this collection. */
        private val declaredValues = ArrayList<StyleValue<*>>()

        override val elements: List<SwingModifier.NodeElement<*, *>> get() = customElements

        /** Custom element declarations mutated only by this collection. */
        private val customElements = ArrayList<SwingModifier.NodeElement<*, *>>()

        override val layoutElements: List<ParentLayoutElement> get() = declaredLayout

        /** Layout declarations mutated only by this collection. */
        private val declaredLayout = ArrayList<ParentLayoutElement>()

        override val locals = LinkedHashMap<String, ProvidedLocal>()

        override val nested = LinkedHashMap<NestedStyleKey<*>, MutableList<SwingStyle<ComponentStyleScope>>>()

        override var scope: ComponentStyleScope? = null

        override val animations = LinkedHashMap<AnimationKey, AnimationSpecs>()

        /** Records [value] as the last value of its property, and its specs where an `animate` block writes it. */
        fun declare(value: StyleValue<*>) {
            declaredValues.removeAll { it.slot == value.slot }
            declaredValues.add(value)
            animationSpecs?.let { animations[SlotKey(value.slot)] = it }
        }

        /** Records [element] as the last write for its key; rejects parent data modifiers. */
        fun write(element: SwingModifier.Element) {
            element.requireSingleRole()
            when {
                element is SwingModifier.NodeElement<*, *> -> {
                    val target = StyleTarget(element)
                    element.requireRedeclaration(customElements.fastFirstOrNull { StyleTarget(it) == target })
                    customElements.removeAll { StyleTarget(it) == target }
                    customElements.add(element)
                    animationSpecs?.let { animations[target] = it }
                }

                element is ParentLayoutElement && element !is ParentDataModifier && !element.additive -> {
                    val key = element.key
                    declaredLayout.removeAll { it.key == key }
                    declaredLayout.add(element)
                    animationSpecs?.let { animations[LayoutElementKey(key)] = it }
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
            declaredValues.clear()
            customElements.clear()
            declaredLayout.clear()
            locals.clear()
            nested.clear()
            animations.clear()
            scope = null
        }
    }
}

/**
 * Rejects an element that declares both component writes and parent layout data, and a parent requirement that is also
 * a layout element, a slot or a node element.
 */
private fun SwingModifier.Element.requireSingleRole() {
    require(
        this !is ParentRequirementElement ||
            (this !is ParentLayoutElement && this !is ParentSlotElement && this !is SwingModifier.NodeElement<*, *>),
    ) {
        "${javaClass.name} is a parent requirement and cannot also be a layout element, parent data, a slot or " +
            "a SwingModifier.NodeElement."
    }
    require(this !is SwingModifier.NodeElement<*, *> || this !is ParentLayoutElement) {
        "A modifier entry cannot both write a component through SwingModifier.NodeElement and " +
            "declare layout data to its parent through ParentLayoutElement. " +
            "Split it into one entry for each responsibility."
    }
}

/** Refuses a declaration that replaces [previous] where either disallows redeclaration and the two differ. */
private fun SwingModifier.NodeElement<*, *>.requireRedeclaration(previous: SwingModifier.NodeElement<*, *>?) {
    if (previous == null || (allowsRedeclaration && previous.allowsRedeclaration)) return
    check(this == previous) {
        "$name is declared twice on this component with different values; a component holds one: declare it once."
    }
}

/** The ancestor inputs and the nested blocks currently being applied during one style resolution. */
private class InheritedStyles {
    /** The ancestors that provide styles, nearest first. */
    var publishers: List<StyleNode> = emptyList()
    private val blockKeys = ArrayList<NestedStyleKey<*>>()

    val applyingBlock: Boolean get() = blockKeys.isNotEmpty()

    var localProvider: StyleNode? = null
        private set

    /**
     * Writes each local the nearest styled ancestor that set it provided, where the component's own style did not
     * set its property. A local set to `null` stops the walk for that property.
     */
    inline fun applyLocals(
        node: StyleNode,
        collected: StyleCollection,
        declare: (StyleValue<*>) -> Unit,
    ) {
        var stopped: Set<String>? = null
        publishers.fastForEach { style ->
            for ((slot, local) in style.providedStyles.locals) {
                if (collected.values.any { it.slot == slot } || stopped?.contains(slot) == true) continue
                if (local.value == null) {
                    stopped = stopped.orEmpty() + slot
                } else if (node.acceptsProperty(local.value.descriptor)) {
                    declare(local.value)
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
        publishers = emptyList()
        blockKeys.clear()
        localProvider = null
    }
}

/** What a collect wrote, which its caller reads until it [releases][release] it. */
internal interface StyleCollection {
    /** The descriptor-backed values, the last write of a property winning, in write order. */
    val values: List<StyleValue<*>>

    /** The custom node elements, the last write of each [StyleTarget] winning, in write order. */
    val elements: List<SwingModifier.NodeElement<*, *>>

    /** The parent-layout elements, by element key, in write order. */
    val layoutElements: List<ParentLayoutElement>

    /** The values set for style locals. */
    val locals: Map<String, ProvidedLocal>

    /** The nested blocks in declaration order for each key. */
    val nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>>

    /** The scope of the node's kind and state this collect ran against. */
    val scope: ComponentStyleScope?

    /**
     * The specs of the descriptors and elements an `animate` block wrote, the most recent animated write of each
     * winning.
     */
    val animations: Map<AnimationKey, AnimationSpecs>

    /** Returns this collection to its collector for reuse; nothing may read it afterwards. */
    fun release()
}

/** A local's winning property and its value, or `null` to stop inheritance. */
internal data class ProvidedLocal(
    val property: SwingStyleProperty<*>,
    val value: StyleValue<*>?,
)
