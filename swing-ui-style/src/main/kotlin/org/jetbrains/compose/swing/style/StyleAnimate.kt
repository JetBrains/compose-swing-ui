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
 * Adapted from androidx.compose.foundation.style.StyleScope in AndroidX's foundation; see this module's META-INF/NOTICE
 * for the synced version.
 */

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
