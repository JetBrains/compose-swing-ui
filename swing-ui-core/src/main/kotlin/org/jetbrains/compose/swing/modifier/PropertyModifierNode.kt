// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("SwingModifierKt")

package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.runReportingUncaught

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
}

/** Marks this node's contributions for resolution. Fails when the node is detached. */
public fun <N> N.invalidateProperties() where N : SwingModifier.Node, N : PropertyModifierNode {
    checkEventDispatchThread()
    val holder = checkNotNull(holder) { "The modifier node is not attached" }
    checkNotNull(holder.modifierState).invalidateProperties(holder)
}

internal fun SwingModifierState.invalidateProperties(holder: SwingNodeHolder<*>) {
    val slots = propertySlots()
    slots.invalidate()
    if (!propertyUpdates.running) {
        runReportingUncaught { updateProperties(holder) {} }
    }
}
