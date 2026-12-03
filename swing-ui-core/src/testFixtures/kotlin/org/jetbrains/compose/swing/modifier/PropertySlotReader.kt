// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import java.awt.Component

/** Records what [ComponentPropertyScope.get] returns for [property] at its position in the modifier. */
class PropertySlotReader<V>(
    private val property: ComponentPropertyDescriptor<*, V>,
    private val reads: MutableList<V>,
) : SwingModifier.NodeElement<Component, ReaderNode<V>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, String> get() = mapOf("property" to property.name)

    override fun create(): ReaderNode<V> = ReaderNode(property, reads)

    override fun update(node: ReaderNode<V>) = Unit

    override fun equals(other: Any?): Boolean =
        other is PropertySlotReader<*> && property === other.property && reads === other.reads

    override fun hashCode(): Int = 31 * System.identityHashCode(property) + System.identityHashCode(reads)
}

/** The node of a [PropertySlotReader]. */
class ReaderNode<V>(
    private val property: ComponentPropertyDescriptor<*, V>,
    private val reads: MutableList<V>,
) : SwingModifier.ComponentNode<Component>(),
    PropertyModifierNode {
    override fun ComponentPropertyScope.applyProperties() {
        reads += get(property)
    }
}
