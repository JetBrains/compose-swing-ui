// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocal
import org.jetbrains.compose.swing.animation.core.AnimationSpec
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier

/**
 * A [DslMarker] used to ensure that a member of an outer style scope does not resolve inside a nested block. Applied
 * to every style scope.
 */
@DslMarker
public annotation class SwingStyleMarker

/** The base interface for all style scopes, and the receiver of every style. */
@SwingStyleMarker
public interface SwingStyleScope {
    /**
     * Animates a change of the properties that [block] writes, as `animate` does in androidx. The first style
     * resolution of a component writes them at once. After that, a descriptor-backed property animates from the
     * component's current value to the new one under [toSpec]. The spec receives the previous run's velocity
     * when it starts.
     * Changing [toSpec] alone restarts it. When [block] stops writing a property, it animates under [fromSpec] to
     * the value the style still gives it, or, when the style no longer writes it, to the value the component shows
     * without the style, which the exit follows if that value changes meanwhile; unless the new style supplies a
     * spec of its own for the property.
     *
     * The spec of a property is the `toSpec` of the block that writes it, else the `fromSpec` of the previous style
     * resolution, else this resolution's `fromSpec`, else a
     * [spring][org.jetbrains.compose.swing.animation.core.spring]; a default spring `toSpec` gives way to the previous
     * `fromSpec`. A block nested in another one applies its own specs to its writes. A later plain write of a property
     * keeps the spec of its most recent animated write.
     * An incoming non-default [fromSpec] takes precedence over an outgoing default spring [fromSpec] when the
     * incoming [toSpec] is absent or uses the default spring.
     *
     * Only a property that declares an `interpolate` passes through values between two present values. Any other
     * property, a property built from an element, and a change from or to `null` or to a property with no value
     * below the style, keep the old value and switch to the new one once, when the animation ends. The animation
     * does not track a value set from outside on a property it holds: that property follows the style's
     * declarations as it would without an animation. Built-in fonts interpolate only changes of size.
     * Look-and-feel color ownership changes at the end. A scope whose motion duration scale is 0 writes the end
     * value at once.
     *
     * A frame write failure other than cancellation stops the style's running animations, attempts to apply the
     * style's final values if any animations were still running, and reports the failure to the thread's uncaught
     * exception handler. Cancellation stops the running animations at their displayed values.
     *
     * @param toSpec the spec of the animation to the values [block] writes.
     * @param fromSpec the spec of the animation from the values [block] wrote once it stops writing them.
     * @param block writes the properties to animate.
     */
    public fun animate(
        toSpec: AnimationSpec<Float>,
        fromSpec: AnimationSpec<Float>,
        block: () -> Unit,
    )
}

/**
 * The scope of a style for any component; every component's own style scope extends it. A style runs when the
 * component is applied, never in composition. A snapshot state it reads runs it again when that state changes.
 *
 * Animated changes to [bounds], [location], [size], [x], [y], [width], [height], [minimumSize], [maximumSize], and
 * [preferredSize] interpolate between present values.
 * Animated changes to [background] and [foreground] interpolate between different colors in Oklab.
 */
public interface ComponentStyleScope : SwingStyleScope {
    /**
     * Sets [value] for this property. The last write wins.
     *
     * @param value the value to write to this property.
     */
    public fun <V> SwingStyleProperty<V>.provide(value: V)

    /**
     * An extension property that accesses the current value of this composition local in the context of this scope:
     * where the styled component was declared, or for a nested style where its provider was declared. A change of a
     * dynamic local runs the style again.
     */
    public val <T> CompositionLocal<T>.currentValue: T

    /**
     * Runs every style the ancestors provided for [key], farthest first, against this scope. If no ancestor provides a
     * style for [key], calling this is equivalent to an empty style. A scope that is not a subtype of the key's scope
     * does not compile. Applying the same key recursively is prohibited.
     *
     * @param key the key whose nested styles run against this scope.
     */
    public fun <S : ComponentStyleScope> S.applyNestedStyle(key: NestedStyleKey<in S>)
}

/**
 * The scope of a component that holds children, which may provide a nested style that a styleable descendant
 * component reads and applies.
 */
public interface NestedStyleProviderScope : ComponentStyleScope {
    /**
     * Provides [style] to every descendant that applies [key] through [applyNestedStyle], at any depth. It does not
     * apply to this component. Several ancestors that provide one key all apply, farthest first, so the nearest wins
     * per property.
     *
     * The nested block executes against the consumer's scope and reads composition locals from its provider.
     * A provided nested block cannot publish another nested block. Every composition root starts a separate style
     * chain, including hosted compositions.
     *
     * A descendant may already have applied [style] when the provider's initial parent-layout declaration is refused.
     *
     * @param key the key that selects the descendants the style applies to.
     * @param style the style each matching descendant runs.
     */
    public fun <S : ComponentStyleScope> provideNestedStyle(
        key: NestedStyleKey<S>,
        style: SwingStyle<S>,
    )
}

/**
 * A style: a block over the scope [S], semantically like a lambda executed on [S]. A property the style sets is
 * written onto the component, and a property it stops setting gets back the value the component held before the
 * style wrote it.
 *
 * A style must not synchronously resolve another component's style.
 * The companion is the empty style, which sets nothing.
 */
public fun interface SwingStyle<in S : SwingStyleScope> {
    /** Applies this style to the receiving scope. */
    public fun S.applyStyle()

    /** The empty style. */
    public companion object : SwingStyle<SwingStyleScope> {
        override fun SwingStyleScope.applyStyle() {}
    }
}

/**
 * Defines a style property whose value can be provided within a style scope. Its type names only the value; the
 * component it applies to is checked when the style is applied.
 *
 * Build one with [stylePropertyOf] or [styleLocalOf], once, as a top-level `val`.
 */
public class SwingStyleProperty<V> internal constructor(
    interpolate: ((start: V & Any, stop: V & Any, fraction: Float) -> V & Any)?,
    internal val declaration: (StyleCollector, V) -> Unit,
) {
    // The animation invokes this callback only on present values of its descriptor's declared type.
    @Suppress("UNCHECKED_CAST")
    internal val interpolate: ErasedInterpolation? = interpolate as ErasedInterpolation?
}

/**
 * Creates a style property with the restore and rewrite options of
 * [SwingModifier.property][org.jetbrains.compose.swing.modifier.property].
 * A style property and a modifier property with the same descriptor name share the original value to restore.
 *
 * @param descriptor the descriptor of the component property to set.
 * @param restores the restoration policy when the style stops setting the property.
 * @param rewriteOn the rewrite option of [SwingModifier.property][org.jetbrains.compose.swing.modifier.property];
 *   `null` by default.
 * @param alsoOverwrites the other properties affected by this write.
 * @param interpolate how an animated change of the value passes from one value to another, given two present values and
 *   the fraction of the way between them, which a spring may take outside 0..1. `null` by default: the property holds
 *   its value and switches to the new one at the end of the animation. A change from or to `null` always switches at
 *   the end.
 * @return the style property for [descriptor].
 */
public fun <V> stylePropertyOf(
    descriptor: ComponentPropertyDescriptor<*, V>,
    restores: RestorePolicy = RestorePolicy.EverythingWritten,
    rewriteOn: String? = null,
    alsoOverwrites: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
    interpolate: ((start: V & Any, stop: V & Any, fraction: Float) -> V & Any)? = null,
): SwingStyleProperty<V> =
    SwingStyleProperty(interpolate) { collector, value ->
        collector.declare(ComponentProperty(descriptor, value, restores, rewriteOn, alsoOverwrites))
    }

/**
 * Local style properties inherit their values down the component hierarchy. As [stylePropertyOf], for a property a
 * descendant inherits: a styled descendant that sets no value takes the value of the nearest styled ancestor that
 * set one, where [descriptor] handles the descendant's class. An ancestor that sets `null` stops the inheritance;
 * its descendants keep their own value. This holds for a nullable style local, since a non-null one such as
 * `componentOrientation` cannot be set to `null`. Locals with the same descriptor name share one property; the last
 * declaration wins for the component and its descendants.
 *
 * @param descriptor the descriptor of the inherited component property.
 * @param restores the values restored once the style stops setting the property, as in
 *   [SwingModifier.property][org.jetbrains.compose.swing.modifier.property].
 * @param rewriteOn the rewrite option of [SwingModifier.property][org.jetbrains.compose.swing.modifier.property];
 *   `null` by default.
 * @param alsoOverwrites the other properties written by this declaration, as in
 *   [SwingModifier.property][org.jetbrains.compose.swing.modifier.property].
 * @param interpolate how an animated change of the value passes from one value to another, given two present values and
 *   the fraction of the way between them, which a spring may take outside 0..1. `null` by default: the property holds
 *   its value and switches to the new one at the end of the animation. A change from or to `null` always switches at
 *   the end.
 * @return the style property that sets the inherited property through [descriptor].
 */
public fun <V> styleLocalOf(
    descriptor: ComponentPropertyDescriptor<*, V>,
    restores: RestorePolicy = RestorePolicy.EverythingWritten,
    rewriteOn: String? = null,
    alsoOverwrites: List<ComponentPropertyDescriptor<*, *>> = emptyList(),
    interpolate: ((start: V & Any, stop: V & Any, fraction: Float) -> V & Any)? = null,
): SwingStyleProperty<V> {
    lateinit var property: SwingStyleProperty<V>
    property =
        SwingStyleProperty(interpolate) { collector, value ->
            val element = ComponentProperty(descriptor, value, restores, rewriteOn, alsoOverwrites)
            collector.declareLocal(element, ProvidedLocal(property, element))
        }
    return property
}

/**
 * Creates a style property whose value is applied by a custom element.
 * A declaration replaces an earlier one with the same key. An element that disallows redeclaration is refused only
 * against another declaration in the same styleable block; see [SwingModifier.NodeElement.allowsRedeclaration].
 * Against a declaration of another source, the later wins, and `runComposeSwingTest` reports the conflict once the
 * pass settles.
 * The element's equality, target constraints and restoration behavior apply as in a modifier.
 * A style writes its descriptor-backed properties before its custom elements.
 * Each group follows declaration order.
 *
 * [element] must return a [SwingModifier.NodeElement] or a [ParentLayoutElement] that folds no parent data.
 * Returning any other element causes the style to fail when it runs.
 * Additive elements are rejected; declare listeners in the component's modifier.
 * A layout element takes the style's place in the modifier. The last declaration of a key wins.
 * An inheritable layout element is omitted when the parent's protocol refuses it.
 *
 * @param element builds the element that applies a value of this property.
 * @return the style property for [element].
 */
public fun <V> stylePropertyOf(element: (V) -> SwingModifier.Element): SwingStyleProperty<V> =
    SwingStyleProperty(interpolate = null) { collector, value -> collector.writeElement(element(value)) }

/**
 * Identifies the styles an ancestor provides for descendants of one kind. Identity is the instance.
 *
 * A style provided under the key runs against [S]; only a scope that is a subtype of [S] can apply the key.
 *
 * @param label the name the key shows in [toString].
 */
public class NestedStyleKey<S : ComponentStyleScope>(
    private val label: String,
) {
    override fun toString(): String = "NestedStyleKey($label)"
}
