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
 */

package org.jetbrains.compose.swing.animation

import org.jetbrains.compose.swing.animation.core.AnimationVector4D
import org.jetbrains.compose.swing.animation.core.TwoWayConverter
import org.jetbrains.compose.swing.util.Oklab
import java.awt.Color

// Derived from androidx.compose.animation.ColorVectorConverter: the vector's layout of alpha and Oklab
// coordinates and the clamps on the way back are upstream's, with java.awt.Color standing in for Color.

/**
 * Converts a [Color] to a vector of alpha, Oklab lightness and the two Oklab chroma coordinates.
 *
 * Reads eight-bit sRGB channels and returns an eight-bit sRGB color. Clamps the vector coordinates
 * and resulting color channels when converting back, so overshooting animations stay in gamut.
 */
public val ColorToVector: TwoWayConverter<Color, AnimationVector4D> =
    TwoWayConverter(
        convertToVector = { color -> Oklab.fromColor(color, ColorVectorFactory) },
        convertFromVector = { vector -> Oklab.toColor(vector.v1, vector.v2, vector.v3, vector.v4) },
    )

private val ColorVectorFactory = Oklab.ColorFactory(::AnimationVector4D)
