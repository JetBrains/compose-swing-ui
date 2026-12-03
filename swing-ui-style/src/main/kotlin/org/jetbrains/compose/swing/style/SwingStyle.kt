/*
 * Copyright 2025 The Android Open Source Project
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
 * Adapted from androidx.compose.foundation.style.CustomStyle, StyleScopeMarker, NestedStyles, StyleProperty and
 * StyleScope in AndroidX's foundation; see this module's META-INF/NOTICE for the synced version.
 */

@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocal
import org.jetbrains.compose.swing.animation.core.AnimationSpec
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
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
     * value it shows to the new one under [toSpec]. The spec receives the previous run's velocity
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
     * Only a property that declares an `interpolate` runs through values between two present values. Any other
     * property, a property built from an element, and a change from or to `null` or to a property with no value
     * below the style, keep the old value and switch to the new one once, when the animation reaches half of its
     * progress. A spring that reverses can cross that point twice. The animation
     * does not track a value set from outside on a property it holds: that property follows the style's
     * declarations as it would without an animation. Built-in fonts interpolate only changes of size.
     * Built-in color properties change look-and-feel ownership at the end. A scope whose motion duration scale is 0
     * writes the end value at once.
     *
     * A frame that fails goes to the thread's uncaught exception handler; a failure before the write leaves that
     * frame unwritten, the animations keep running, and the next valid declaration restores them.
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
     * Reads a composition local where the styled component was declared. A nested style reads it where the
     * nested style was provided. The style follows changes to the local.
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
     * series, including hosted compositions.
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
 * A style is a block over the scope [S]. The style writes its property values to the component.
 * When the final contribution to a property leaves, its
 * [restore policy][org.jetbrains.compose.swing.modifier.RestorePolicy] determines what the component keeps.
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
    internal val declaration: (StyleCollector, V) -> Unit,
)

/**
 * Creates a style property that contributes to [descriptor].
 *
 * @param descriptor the property the style property writes.
 * @param interpolate how an animated change of the value moves from one value to another, given two present values and
 *   the fraction of the way between them, which a spring may take outside 0..1. `null` by default: the property holds
 *   its value and switches to the new one at half of the animation's progress. A change from or to `null` always
 *   switches there too.
 */
public fun <V> stylePropertyOf(
    descriptor: ComponentPropertyDescriptor<*, V>,
    interpolate: ((start: V & Any, stop: V & Any, fraction: Float) -> V & Any)? = null,
): SwingStyleProperty<V> =
    SwingStyleProperty { collector, value -> collector.declare(StyleValue(descriptor, value, interpolate)) }

/**
 * Local style properties inherit their values down the component hierarchy. As [stylePropertyOf], for a property a
 * descendant inherits: a styled descendant that sets no value takes the value of the nearest styled ancestor that
 * set one, where [descriptor] handles the descendant's class. An ancestor that sets `null` stops the inheritance;
 * its descendants keep their own value. This holds for a nullable style local, since a non-null one such as
 * `componentOrientation` cannot be set to `null`. Locals that share a descriptor set the same property; the last
 * declaration wins for the component and its descendants.
 *
 * @param descriptor the descriptor of the inherited component property.
 * @param interpolate how an animated change of the value moves from one value to another, given two present values and
 *   the fraction of the way between them, which a spring may take outside 0..1. `null` by default: the property holds
 *   its value and switches to the new one at half of the animation's progress. A change from or to `null` always
 *   switches there too.
 * @return the style property that sets the inherited property through [descriptor].
 */
public fun <V> styleLocalOf(
    descriptor: ComponentPropertyDescriptor<*, V>,
    interpolate: ((start: V & Any, stop: V & Any, fraction: Float) -> V & Any)? = null,
): SwingStyleProperty<V> {
    lateinit var property: SwingStyleProperty<V>
    property =
        SwingStyleProperty { collector, value ->
            val styleValue = StyleValue(descriptor, value, interpolate)
            collector.declareLocal(styleValue, ProvidedLocal(property, styleValue.takeIf { value != null }))
        }
    return property
}

/**
 * Creates a style property whose value is applied by a custom element.
 * A declaration replaces an earlier one of the same element class.
 * An element that disallows redeclaration is refused only against another declaration in the same styleable block;
 * see [SwingModifier.NodeElement.allowsRedeclaration].
 * The element's equality, target constraints and restoration behavior apply as in a modifier.
 * Its contributions follow every descriptor-backed property of the same style, in declaration order among custom
 * elements.
 *
 * [element] must return a [SwingModifier.NodeElement] or a [ParentLayoutElement] that folds no parent data.
 * Returning any other element causes the style to fail when it runs.
 * Declare listeners in the component's modifier.
 * A layout element takes precedence over a modifier element with the same key.
 * An inheritable layout element is omitted when the parent's protocol refuses it.
 *
 * @param element builds the element that applies a value of this property.
 * @return the style property for [element].
 */
public fun <V> stylePropertyOf(element: (V) -> SwingModifier.Element): SwingStyleProperty<V> =
    SwingStyleProperty { collector, value -> collector.writeElement(element(value)) }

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
