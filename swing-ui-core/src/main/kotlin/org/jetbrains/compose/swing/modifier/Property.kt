// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("SwingModifierKt")

package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import java.awt.Component

/**
 * Declares [descriptor] on the component, [value] for as long as this declaration stands. The property is read as the
 * declaration arrives, and the read value is put back when the last contribution leaves, as the descriptor's
 * [RestorePolicy] allows.
 *
 * Build [descriptor] once, as a top-level `val`, with [ComponentPropertyDescriptor]'s constructors:
 *
 * ```
 * private val DividerSizeProperty =
 *     ComponentPropertyDescriptor<JSplitPane, Int>(
 *         name = "dividerSize",
 *         read = { it.dividerSize },
 *         write = { pane, v -> pane.dividerSize = v },
 *     )
 *
 * private fun SwingModifier.declaredDividerSize(dividerSize: Int?): SwingModifier =
 *     if (dividerSize == null) this else property(DividerSizeProperty, dividerSize)
 * ```
 *
 * Share the descriptor with every modifier and style that sets the property. Build it once, as a top-level `val`: a
 * new instance each update is written again each update.
 *
 * Declarations through descriptors of the same name, or of the same client-property key, share one slot and one
 * original. The original is put back from whichever of them leaves last, and the last one declared wins and writes
 * through its own descriptor. Descriptors tied together this way have to read and write the property alike.
 *
 * What the component is held to once the last contribution leaves follows the descriptor's [RestorePolicy]:
 * [RestorePolicy.EverythingWritten], the default, carries the read answer again. [RestorePolicy.DeclaredPropertyOnly]
 * does too, and holds a diagnostic check to the declared property alone, for a write a look and feel derives other
 * properties from. [RestorePolicy.None] is for a property the component offers no way to give back, such as one
 * whose setter refuses the value its read answered with.
 */
@SwingComponentLibraryApi
public fun <T : Component, V> SwingModifier.property(
    descriptor: ComponentPropertyDescriptor<T, V>,
    value: V,
): SwingModifier = this then PropertyElement(descriptor, value)

/**
 * A declaration of one property. Identified by the property's slot key rather than by its name or an accessor's
 * identity, so declarations that share a slot key share one slot.
 *
 * Two elements are equal when they declare through the same descriptor and their values are equal and of the same
 * class, so a color and an equal `ColorUIResource` differ and the change of ownership is written.
 *
 * A subclass that holds the descriptor's inputs and builds the descriptor on demand overrides `descriptor` and every
 * member that would otherwise read it.
 */
internal open class PropertyElement<V> protected constructor(
    protected val value: V,
    private val given: ComponentPropertyDescriptor<*, V>?,
) : SwingModifier.NodeElement<Component, PropertyElement.Node>() {
    constructor(descriptor: ComponentPropertyDescriptor<*, V>, value: V) : this(value, descriptor)

    /** The property declared; read when a node contributes. */
    internal open val descriptor: ComponentPropertyDescriptor<*, V> get() = checkNotNull(given)

    internal open val slotKey: PropertySlotKey get() = descriptor.slotKey

    internal open fun handlesComponent(componentClass: Class<*>): Boolean = descriptor.handlesComponent(componentClass)

    override val restores: RestorePolicy get() = descriptor.restorePolicy

    override val name: String get() = descriptor.name
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, Any?> get() = slotKey.declaredValues(name, value)

    override fun create(): Node = Node(this)

    override fun update(node: Node) {
        node.element = this
    }

    internal fun contribute(scope: ComponentPropertyScope) {
        scope.set(descriptor, value)
    }

    override fun equals(other: Any?): Boolean =
        other is PropertyElement<*> &&
            other.javaClass === javaClass &&
            descriptor == other.descriptor &&
            samePropertyValue(value, other.value)

    override fun hashCode(): Int = 31 * descriptor.hashCode() + value.hashCode()

    internal class Node(
        var element: PropertyElement<*>,
    ) : SwingModifier.ComponentNode<Component>(),
        PropertyModifierNode {
        override fun ComponentPropertyScope.applyProperties() {
            element.contribute(this)
        }
    }
}

internal fun <V> samePropertyValue(
    first: V,
    second: V,
): Boolean = first == second && first?.javaClass == second?.javaClass

internal fun SwingModifier.NodeElement<*, *>.sameStyleTarget(other: SwingModifier.NodeElement<*, *>): Boolean =
    when (this) {
        is PropertyElement<*> -> other is PropertyElement<*> && slotKey == other.slotKey
        is BindingElement<*, *> -> other is BindingElement<*, *> && bindingKind === other.bindingKind
        else -> other !is PropertyElement<*> && other !is BindingElement<*, *> && javaClass == other.javaClass
    }
