// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("SwingModifierKt")

package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import java.awt.Component
import javax.swing.plaf.UIResource

/**
 * Declares [descriptor] on the component, [value] for as long as this declaration stands. A style declares a
 * property through [org.jetbrains.compose.swing.style.stylePropertyOf] or
 * [org.jetbrains.compose.swing.style.styleLocalOf], with the same rules. The property is
 * read as the declaration arrives and written back when the declaration leaves, so a widget that
 * outlives it carries what it did before.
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
 * Use this function for a component's own parameter that no style setter covers. Two declarations of one
 * [ComponentPropertyDescriptor.name] - even through two different handles - share one slot: the last one declared
 * wins, and they take one record of what the property stood at before either wrote it, put back from
 * whichever of them leaves last. Every handle of one name has to read and write the property alike.
 *
 * @param descriptor the property being written.
 * @param value the value to write while this declaration stands.
 * @param restores what the component is held to once this declaration leaves.
 *   [RestorePolicy.EverythingWritten], the default, holds it to carrying [descriptor]'s read answer again.
 *   [RestorePolicy.DeclaredPropertyOnly] holds it to [descriptor]'s name alone, for a write a look and
 *   feel derives a property of its own from. [RestorePolicy.None] is for a property the component offers
 *   no way to give back - one whose setter refuses the value read answered with, or rebuilds the
 *   component's UI - and [descriptor]'s own write says what the component keeps instead.
 * @param rewriteOn names a bean property whose announced change means [value] may have been overwritten,
 *   so the node listens for it and writes [value] again. Name the property itself where the component
 *   announces every change of it, its own write included. Reassertion happens only after a matching
 *   `PropertyChangeEvent`; a component or look and feel that mutates it silently cannot be observed or
 *   reasserted. Outside writes by declarations with [rewriteOn], all matching declarations reapply their
 *   values. During such a write and any nested writes, only declarations applied after the
 *   latest [rewriteOn] declaration that wrote may reapply their values. The writing declaration and earlier
 *   declarations ignore these events, so synchronous notifications cannot repeat the same write.
 *   A later declaration of the same property that does not name [rewriteOn] does not win over this one.
 * @param alsoOverwrites properties [descriptor]'s own write lands on besides the one it declares - a
 *   coarse geometry naming each axis it covers, a button's fill keeping its opaque flag in step with it.
 *   Each is held beside the declared one and given back after it, so a removal puts back every property
 *   the write touched, not only the one this declaration names.
 * @return this modifier with [descriptor] declared on it.
 */
@SwingComponentLibraryApi
public fun <T : Component, V> SwingModifier.property(
    descriptor: ComponentPropertyDescriptor<T, V>,
    value: V,
    restores: RestorePolicy = RestorePolicy.EverythingWritten,
    rewriteOn: String? = null,
    alsoOverwrites: List<ComponentPropertyDescriptor<T, *>> = emptyList(),
): SwingModifier = this then PropertyElement(descriptor, value, restores, rewriteOn, alsoOverwrites)

/**
 * A declaration made through [descriptor]. Identified by [descriptor]'s own
 * [ComponentPropertyDescriptor.name] rather than by a class or an accessor's identity, so two declarations
 * of one name - even through two different
 * [ComponentPropertyDescriptor] handles - share one slot and one [PropertyCaptures] hold, the way [descriptor]'s
 * documentation describes.
 *
 * Two elements are equal when they declare the *same* [descriptor] - identity, so a pair allocated once,
 * beside the builder or on the property object, compares equal across passes - and carry an equal
 * [value] - one that is `equals` and is a [UIResource] on both sides or on neither, so a color and an
 * equal `ColorUIResource` differ and the change of ownership is written. [restores], [rewriteEvent] and
 * [alsoOverwrites] take no part in equality.
 * Adopting an equal declaration keeps the existing node without updating it, including the [rewriteEvent]
 * and [alsoOverwrites] supplied when that node was created.
 */
internal class PropertyElement<T : Component, V>(
    private val descriptor: ComponentPropertyDescriptor<T, V>,
    private val value: V,
    override val restores: RestorePolicy,
    internal val rewriteEvent: String?,
    private val alsoOverwrites: List<ComponentPropertyDescriptor<T, *>>,
) : SwingModifier.NodeElement<T, PropertyNode<T, V>>() {
    @Suppress("UNCHECKED_CAST")
    override val targetType: Class<T> get() = descriptor.targetType as Class<T>

    override val name: String get() = descriptor.name

    override val key: Any get() = descriptor.name

    /** Whether a component of [componentClass] is one [descriptor] applies to. */
    fun handles(componentClass: Class<*>): Boolean = descriptor.handles(componentClass)

    override val declaredValues: Map<String, Any?> get() = mapOf(name to value)

    override val heldProperties: Set<String>
        get() = if (alsoOverwrites.isEmpty()) setOf(name) else alsoOverwrites.mapTo(mutableSetOf(name)) { it.name }

    /** The number of additional properties captured by this declaration. */
    internal val overwrittenCount: Int get() = alsoOverwrites.size

    /**
     * Additional captures share ownership by property name.
     *
     * @param index which additional property to name.
     */
    internal fun overwrittenName(index: Int): String = alsoOverwrites[index].name

    /**
     * Captures the declared property on [component].
     *
     * @param component the component whose property is captured.
     * @param captures the captures of the modifier the property belongs to.
     */
    internal fun capture(
        component: Component,
        captures: PropertyCaptures,
    ): PropertyCaptures.Capture<*, *> = descriptor.capture(captures, checkedTarget(this, component))

    /**
     * Captures the additional property at [index] on [component].
     *
     * @param index which additional property to capture.
     * @param component the component whose property is captured.
     * @param captures the captures of the modifier the property belongs to.
     */
    internal fun captureOverwritten(
        index: Int,
        component: Component,
        captures: PropertyCaptures,
    ): PropertyCaptures.Capture<*, *> = alsoOverwrites[index].capture(captures, checkedTarget(this, component))

    /**
     * Writes this declaration to [component].
     *
     * @param component the component the declaration writes to.
     */
    internal fun writeTo(component: Component) {
        descriptor.write(checkedTarget(this, component), value)
    }

    override fun create(): PropertyNode<T, V> =
        PropertyNode(descriptor.name, descriptor.read, descriptor.write, rewriteEvent, alsoOverwrites)

    override fun update(node: PropertyNode<T, V>) {
        node.rebind(descriptor.read, descriptor.write)
        node.apply(value)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PropertyElement<*, *>) return false
        return descriptor === other.descriptor &&
            value == other.value &&
            (value is UIResource) == (other.value is UIResource)
    }

    override fun hashCode(): Int = 31 * System.identityHashCode(descriptor) + (value?.hashCode() ?: 0)
}
