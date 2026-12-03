// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

@file:JvmName("StyleKt")
@file:JvmMultifileClass

package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.animation.core.AnimationSpec

/**
 * Animates the properties [block] writes under [spec], both to a changed value and back out when [block] stops writing
 * them. The contract of [SwingStyleScope.animate] applies.
 *
 * @param spec the spec of the animation to and from the values [block] writes.
 * @param block writes the properties to animate.
 */
public fun SwingStyleScope.animate(
    spec: AnimationSpec<Float>,
    block: () -> Unit,
) {
    animate(spec, spec, block)
}

/**
 * Animates the properties [block] writes under a default [spring][org.jetbrains.compose.swing.animation.core.spring],
 * both to a changed value and back out when [block] stops writing them. The contract of [SwingStyleScope.animate]
 * applies.
 *
 * @param block writes the properties to animate.
 */
public fun SwingStyleScope.animate(block: () -> Unit) {
    animate(DefaultSpringSpec, block)
}
