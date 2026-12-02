// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.ImplicitElementKey
import javax.swing.JComponent

/**
 * Declares [style] as the component's style. The style can set every java.awt.Component and JComponent property
 * and provide nested styles to the components below. Put it last in the modifier.
 *
 * Throws IllegalStateException, naming the required type, when applied to a component that is not a JComponent; use
 * the overload taking a SwingStyleKind there.
 *
 * Multiple styles apply in modifier order.
 *
 * The styleable API is subject to change while the AndroidX Styles API it follows
 * is experimental.
 *
 * @param style the caller's style.
 * @return this modifier followed by the style declaration.
 */
public fun SwingModifier.styleable(style: SwingStyle<ContainerStyleScope>): SwingModifier =
    styleable(ContainerKind, style)

/** Supplies an implicit style element so components without a declared style can receive AllComponents styles. */
internal object UnstyledComponent {
    val element =
        StyleElement(
            nestingStyleKind<ComponentStyleScope, Unit>(
                { base, _ -> object : ComponentStyleScope by base {} },
                SwingStyle,
            ),
            SwingStyle,
            Unit,
        )
    val key = ImplicitElementKey(element)
}

internal val ContainerKind =
    SwingStyleKind<ContainerStyleScope, Unit>(
        scope = { base, _ -> object : ContainerStyleScope, NestedStyleProviderScope by base {} },
        default = SwingStyle,
        requiredType = JComponent::class.java,
    )

/**
 * Applies [kind]'s default style followed by [style] to this component.
 *
 * The style runs during component application and when an observed input changes.
 * Put this declaration after modifiers whose properties the style should override.
 * Multiple styles apply in modifier order.
 *
 * The styleable API is subject to change while the AndroidX Styles API it follows
 * is experimental.
 *
 * @param kind builds the style scope and supplies the default style.
 * @param style the caller's style, applied after the kind's default.
 * @return this modifier followed by the style declaration.
 */
public fun <S : ComponentStyleScope> SwingModifier.styleable(
    kind: SwingStyleKind<S, Unit>,
    style: SwingStyle<S>,
): SwingModifier = with(kind) { thenStyle(style, Unit) }

/**
 * Applies [kind]'s default style followed by [style] to this component.
 *
 * The style runs during component application and when an observed input changes.
 * Put this declaration after modifiers whose properties the style should override.
 * Multiple styles apply in modifier order.
 *
 * The styleable API is subject to change while the AndroidX Styles API it follows
 * is experimental.
 *
 * @param kind builds the style scope and supplies the default style.
 * @param state the current input used to build the scope; a different instance rebuilds it.
 * @param style the caller's style, applied after the kind's default.
 * @return this modifier followed by the style declaration.
 */
public fun <S : ComponentStyleScope, T> SwingModifier.styleable(
    kind: SwingStyleKind<S, T>,
    state: T,
    style: SwingStyle<S>,
): SwingModifier = with(kind) { thenStyle(style, state) }
