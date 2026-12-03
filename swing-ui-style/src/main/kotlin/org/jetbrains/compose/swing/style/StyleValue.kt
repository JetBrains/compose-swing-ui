// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.SwingModifier

/** What a style animates under: a descriptor slot or a delegated element. */
internal sealed interface AnimationKey

/** The slot a descriptor value is declared in, which every descriptor of the same name shares. */
internal data class SlotKey(
    val slot: String,
) : AnimationKey

/** What a style declares for one animated key: a descriptor value or an element, which animations move between. */
internal sealed interface AnimatedDeclaration {
    /** The value without its type; `null` where nothing is declared. */
    val raw: Any?

    /** The callback that interpolates this declaration, which a different declaration of the key may replace. */
    val interpolator: Function<*>?

    /** What [scope] holds for the key without this declaration. */
    fun below(scope: ComponentPropertyScope): AnimatedDeclaration

    /** What the component keeps for the key once this declaration leaves, given what [scope] holds before it. */
    fun fallback(scope: ComponentPropertyScope): AnimatedDeclaration

    /** Whether a change from [start] to this declaration runs through values between them. */
    fun canInterpolateFrom(start: AnimatedDeclaration): Boolean

    /** The declaration [fraction] of the way from [start] to this one, or `null` where they do not interpolate. */
    fun frameFrom(
        start: AnimatedDeclaration,
        fraction: Float,
    ): AnimatedDeclaration?
}

/**
 * What a style declares through an element, for a node element or a layout element under [key], or nothing where
 * [element] is `null`. It switches between declarations and never interpolates.
 */
internal class ElementDeclaration(
    val key: DelegateKey,
    val element: SwingModifier.Element?,
) : AnimatedDeclaration {
    override val raw: Any? get() = element

    override val interpolator: Function<*>? get() = null

    override fun below(scope: ComponentPropertyScope): ElementDeclaration = ElementDeclaration(key, null)

    override fun fallback(scope: ComponentPropertyScope): ElementDeclaration = ElementDeclaration(key, null)

    override fun canInterpolateFrom(start: AnimatedDeclaration): Boolean = false

    override fun frameFrom(
        start: AnimatedDeclaration,
        fraction: Float,
    ): ElementDeclaration? = null

    override fun equals(other: Any?): Boolean =
        other is ElementDeclaration && key == other.key && element == other.element

    override fun hashCode(): Int = 31 * key.hashCode() + (element?.hashCode() ?: 0)
}

/** One value a style gives a property, which the style node contributes through [ComponentPropertyScope.set]. */
internal class StyleValue<V>(
    val descriptor: ComponentPropertyDescriptor<*, V>,
    private val value: V,
    private val interpolate: ((start: V & Any, stop: V & Any, fraction: Float) -> V & Any)? = null,
) : AnimatedDeclaration {
    override val raw: Any? get() = value

    override val interpolator: Function<*>? get() = interpolate

    /** The slot the value is declared in, which every descriptor of the same name shares. */
    val slot: String get() = descriptor.name

    fun contribute(scope: ComponentPropertyScope) = scope.set(descriptor, value)

    /** The value [scope] holds for the property without this declaration, which interpolates as this one does. */
    override fun below(scope: ComponentPropertyScope): StyleValue<V> =
        StyleValue(descriptor, scope.get(descriptor), interpolate)

    /** The value the component keeps once this declaration leaves, which interpolates as this one does. */
    override fun fallback(scope: ComponentPropertyScope): StyleValue<V> =
        StyleValue(descriptor, scope.fallback(descriptor), interpolate)

    override fun canInterpolateFrom(start: AnimatedDeclaration): Boolean {
        val from = start.raw
        val to = value
        return interpolate != null &&
            to != null &&
            from != null &&
            (interpolate !is SelectiveInterpolation || interpolate.canInterpolate(from, to))
    }

    override fun frameFrom(
        start: AnimatedDeclaration,
        fraction: Float,
    ): StyleValue<V>? {
        // The start has the same descriptor as this value, so it was declared as a V.
        @Suppress("UNCHECKED_CAST")
        val from = start.raw as V
        val to = value
        return if (interpolate != null && from != null && to != null) {
            StyleValue(descriptor, interpolate(from, to, fraction), interpolate)
        } else {
            null
        }
    }

    /** Equal when the descriptor is the same and the value equals and has the same class. */
    override fun equals(other: Any?): Boolean =
        other is StyleValue<*> &&
            descriptor === other.descriptor &&
            value == other.value &&
            value?.javaClass == other.value?.javaClass

    override fun hashCode(): Int = 31 * System.identityHashCode(descriptor) + (value?.hashCode() ?: 0)
}
