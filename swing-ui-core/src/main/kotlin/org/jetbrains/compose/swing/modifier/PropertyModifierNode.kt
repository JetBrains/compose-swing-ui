// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("SwingModifierKt")

package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.node.SwingNodeHolder

/** Implemented by a [SwingModifier.Node] subtype that contributes component properties. */
public interface PropertyModifierNode {
    /**
     * Contributes application-owned values during resolution. Snapshot reads here are observed.
     * Use the scope to change shared properties.
     */
    public fun ComponentPropertyScope.applyProperties()
}

/** Collects the property values declared by a component's modifier nodes. */
public sealed interface ComponentPropertyScope {
    /** Contributes [value] for [property]. The last contribution wins. */
    public fun <V> set(
        property: ComponentPropertyDescriptor<*, V>,
        value: V,
    )

    /** The value earlier contributors set in this resolution, or the property's original. */
    public fun <V> get(property: ComponentPropertyDescriptor<*, V>): V

    /**
     * The value the component keeps for [property] if the contribution being made leaves, given what was contributed
     * before it in this resolution: the next earlier contribution's value, else the property's original when its
     * [RestorePolicy] restores it, else, for [RestorePolicy.None], the value the component shows now.
     *
     * Ask before contributing [property] from the same node; a later call includes that contribution.
     */
    public fun <V> fallback(property: ComponentPropertyDescriptor<*, V>): V
}

/**
 * Marks this node's contributions for resolution.
 *
 * If the component is collecting contributions, the collection reruns once it finishes.
 *
 * @throws IllegalStateException if the node is detached.
 */
public fun <N> N.invalidateProperties() where N : SwingModifier.Node, N : PropertyModifierNode {
    checkEventDispatchThread()
    val holder = checkNotNull(holder) { "The modifier node is not attached" }
    checkNotNull(holder.modifierState).invalidateProperties(holder)
}

/**
 * Whether this node's attached component accepts [property]: its target type and its descriptor predicate.
 *
 * @throws IllegalStateException if this node is not attached.
 */
public fun SwingModifier.Node.acceptsProperty(property: ComponentPropertyDescriptor<*, *>): Boolean {
    val holder = checkNotNull(holder) { "Node is not attached" }
    return property.handlesComponent(holder.component.javaClass)
}

internal fun SwingModifierState.invalidateProperties(holder: SwingNodeHolder<*>) {
    propertySlots().invalidate()
    holder.owner?.onRequestPropertyUpdate(holder)
}
