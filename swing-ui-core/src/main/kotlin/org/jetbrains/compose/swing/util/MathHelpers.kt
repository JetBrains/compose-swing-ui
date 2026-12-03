/*
 * Copyright 2019 The Android Open Source Project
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
 * The functions in this file are forked from
 * compose/ui/ui-util/src/commonMain/kotlin/androidx/compose/ui/util/MathHelpers.kt in AndroidX's
 * ui-util. See this module's META-INF/NOTICE for the synced version.
 */

@file:JvmMultifileClass
@file:JvmName("UtilsKt")

package org.jetbrains.compose.swing.util

import kotlin.math.roundToInt

/**
 * Linearly interpolates from [start] to [stop]. Fractions outside 0..1 extrapolate.
 */
public fun lerp(
    start: Float,
    stop: Float,
    fraction: Float,
): Float = (1 - fraction) * start + fraction * stop

/**
 * Linearly interpolates from [start] to [stop]. Fractions outside 0..1 extrapolate.
 * Rounds to the nearest integer, with ties toward positive infinity. Integer arithmetic can overflow.
 */
public fun lerp(
    start: Int,
    stop: Int,
    fraction: Float,
): Int = start + ((stop - start) * fraction.toDouble()).roundToInt()
