// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.ImplicitElementKey
import org.jetbrains.compose.swing.node.NodeDemandScope
import java.awt.Component
import javax.swing.JComponent

/**
 * Declares [style] as the component's style. The style can set every java.awt.Component and JComponent property
 * and provide nested styles to the components below. Put it last in the modifier.
 *
 * Applying a modifier with this declaration to a component outside the JComponent hierarchy throws
 * [IllegalArgumentException] before any modifier node is created or attached. Use the overload taking a
 * [SwingStyleKind] for those components.
 *
 * Multiple styles apply in modifier order.
 * Changing a style that only supplies styles to descendants can make later modifiers on the same component
 * write their properties again.
 *
 * The styleable API is subject to change while the AndroidX Styles API it follows
 * is experimental.
 *
 * @param style the caller's style.
 * @return this modifier followed by the style declaration.
 */
public fun SwingModifier.styleable(style: SwingStyle<ContainerStyleScope>): SwingModifier =
    styleable(ContainerKind, style)

/** The declaration through which [AllComponents] reaches components without an explicit style. */
internal val UnstyledKey: ImplicitElementKey get() = UnstyledStyleElement.implicitKey

internal object UnstyledStyleElement :
    StyleElement<ComponentStyleScope, Unit>(
        nestingStyleKind<ComponentStyleScope, Unit>({ base, _ -> object : ComponentStyleScope by base {} }, SwingStyle),
        SwingStyle,
        Unit,
    ) {
    val implicitKey = ImplicitElementKey(this)

    override val inheritsStyleLocals: Boolean get() = false

    override val repeats: Boolean get() = false

    override fun needsNode(scope: NodeDemandScope): Boolean = scope.hasStylePublisher(AllComponents)
}

internal val ContainerKind =
    SwingStyleKind<ContainerStyleScope, Unit>(
        scope = { base, _ -> object : ContainerStyleScope, NestedStyleProviderScope by base {} },
        default = SwingStyle,
        requiredType = JComponent::class.java,
    )

/** Fails when [kind] requires a component type that [component] is not. */
internal fun requireKindTarget(
    kind: SwingStyleKind<*, *>,
    component: Component,
) {
    val required = kind.requiredType
    require(required.isInstance(component)) {
        "styleable(style) needs a ${required.name}, but the component is a ${component.javaClass.name}; " +
            "use the styleable overload taking a SwingStyleKind."
    }
}

/**
 * Applies [kind]'s default style followed by [style] to this component.
 *
 * The style runs during component application and when an observed input changes.
 * Put this declaration after modifiers whose properties the style should override.
 * Multiple styles apply in modifier order.
 * Changing a style that only supplies styles to descendants can make later modifiers on the same component
 * write their properties again.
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
 * Changing a style that only supplies styles to descendants can make later modifiers on the same component
 * write their properties again.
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
