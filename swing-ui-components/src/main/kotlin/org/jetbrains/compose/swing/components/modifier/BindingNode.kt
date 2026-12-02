// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.modifier

import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import java.awt.Component

/**
 * A [SwingModifier.ComponentNode] holding the value currently bound to the node's component. Exactly one
 * value drives the component at a time; [onDetach] releases whatever is still bound.
 */
internal class BindingNode<C : Component, B : Any>(
    private var attach: (value: B, component: C) -> Unit,
    private var detach: (value: B, component: C) -> Unit,
) : SwingModifier.ComponentNode<C>() {
    /** The bound value; [bind] assigns it with the owning element's latest value. */
    private var value: B? = null
        set(next) {
            if (next === field) return
            field?.let { detach(it, component) }
            field = next
            next?.let { attach(it, component) }
        }

    fun bind(
        value: B,
        attach: (value: B, component: C) -> Unit,
        detach: (value: B, component: C) -> Unit,
    ) {
        if (this.attach !== attach || this.detach !== detach) {
            this.value = null
            this.attach = attach
            this.detach = detach
        }
        this.value = value
    }

    override fun onDetach() {
        value = null
    }
}

/**
 * A [SwingModifier.NodeElement] that binds a value to a component for as long as the element occupies its
 * slot, backed by a [BindingNode]. Built through [binding], which documents the slot contract.
 *
 * Two elements are equal when they require the same component type, take the same slot and hold the
 * *same* value and callbacks - identity, matching what [BindingNode] rebinds on: an equal-looking
 * replacement is still a different value to give the component over to.
 */
internal abstract class BindingElement<C : Component, B : Any>(
    override val name: String,
    private val value: B,
    private val attach: (value: B, component: C) -> Unit,
    private val detach: (value: B, component: C) -> Unit,
) : SwingModifier.NodeElement<C, BindingNode<C, B>>() {
    /** A component holds one value of a binding; a second, different one in the same chain is refused. */
    override val allowsRedeclaration: Boolean get() = false

    override val declaredValues: Map<String, Any?> get() = mapOf(name to value)

    override val restores: RestorePolicy get() = RestorePolicy.None

    override fun create(): BindingNode<C, B> = BindingNode(attach, detach)

    override fun update(node: BindingNode<C, B>) {
        node.bind(value, attach, detach)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BindingElement<*, *>) return false
        if (javaClass !== other.javaClass) return false
        if (value !== other.value) return false
        if (attach !== other.attach) return false
        return detach === other.detach
    }

    override fun hashCode(): Int {
        var result = javaClass.hashCode()
        result = 31 * result + System.identityHashCode(value)
        result = 31 * result + System.identityHashCode(attach)
        result = 31 * result + System.identityHashCode(detach)
        return result
    }
}

/**
 * Binds [value] to the component of the node this modifier is applied to, for as long as the element
 * occupies its slot: [attach] runs when the binding is established and [detach] when it ends.
 *
 * The binding follows the modifier node's lifecycle. A different [value] on a later recomposition
 * detaches the previous one before attaching the new, and the node detaching - the component leaving
 * the composition, or parking while deactivated - detaches outright, so a value never keeps driving a
 * component it no longer belongs to. Both callbacks are handed the
 * component the node is attached to, so a value that has since been bound to another component is
 * left driving that one. A `null` [value] declares no binding at all.
 *
 * Call [binding] once per builder so each binding kind has its own element class. Within one modifier
 * or style block, a second, different declaration of the same kind fails.
 *
 * The target type [C] is checked before either callback runs.
 *
 * Publish the component through `binding` when a caller must reach it - the holder is a handle the
 * caller owns and drives. When the only reader is the component's own composable, have the node act
 * on the component itself instead of publishing it.
 */
internal inline fun <reified C : Component, B : Any> SwingModifier.binding(
    name: String,
    value: B?,
    noinline attach: (value: B, component: C) -> Unit,
    noinline detach: (value: B, component: C) -> Unit,
): SwingModifier {
    if (value == null) return this
    return this then
        object : BindingElement<C, B>(name, value, attach, detach) {
            override val targetType: Class<C> get() = C::class.java
        }
}
