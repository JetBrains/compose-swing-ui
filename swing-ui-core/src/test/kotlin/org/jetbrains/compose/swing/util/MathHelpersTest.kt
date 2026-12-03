/*
 * Copyright 2020 The Android Open Source Project
 * Copyright 2026 JetBrains s.r.o. and contributors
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

package org.jetbrains.compose.swing.util

import kotlin.test.Test
import kotlin.test.assertEquals

class MathHelpersTest {
    @Test
    fun floatLerpReturnsEndpointsNearTheFloatPrecisionLimit() {
        for (value in 16_777_216 until 16_778_216) {
            val stop = value.toFloat()
            assertEquals(1f, lerp(1f, stop, 0f))
            assertEquals(stop, lerp(1f, stop, 1f))
        }
    }

    @Test
    fun intLerpReturnsEndpointsNearTheFloatPrecisionLimit() {
        for (stop in 16_777_216 until 16_778_216) {
            assertEquals(1, lerp(1, stop, 0f))
            assertEquals(stop, lerp(1, stop, 1f))
        }
    }

    @Test
    fun floatLerpInterpolatesSignedValues() {
        for (multiplier in 1..1000) {
            val stop = (4 * multiplier).toFloat()
            assertEquals(0f, lerp(0f, stop, 0f))
            assertEquals(multiplier.toFloat(), lerp(0f, stop, 0.25f))
            assertEquals((2 * multiplier).toFloat(), lerp(0f, stop, 0.5f))
            assertEquals((3 * multiplier).toFloat(), lerp(0f, stop, 0.75f))
            assertEquals(stop, lerp(0f, stop, 1f))
        }

        assertEquals(2f, lerp(2f, 4f, 0f))
        assertEquals(3f, lerp(2f, 4f, 0.5f))
        assertEquals(4f, lerp(2f, 4f, 1f))
        assertEquals(2.5f, lerp(0f, 10f, 0.25f))
        assertEquals(-10f, lerp(-10f, 0f, 0f))
        assertEquals(-5f, lerp(-10f, 0f, 0.5f))
    }

    @Test
    fun intLerpInterpolatesSignedValues() {
        for (multiplier in 1..1000) {
            val stop = 4 * multiplier
            assertEquals(0, lerp(0, stop, 0f))
            assertEquals(multiplier, lerp(0, stop, 0.25f))
            assertEquals(2 * multiplier, lerp(0, stop, 0.5f))
            assertEquals(3 * multiplier, lerp(0, stop, 0.75f))
            assertEquals(stop, lerp(0, stop, 1f))
        }

        assertEquals(3, lerp(3, 9, 0f))
        assertEquals(9, lerp(3, 9, 1f))
        assertEquals(-7, lerp(-10, -4, 0.5f))
        assertEquals(-4, lerp(-10, 2, 0.5f))
    }

    @Test
    fun numericLerpExtrapolatesBeyondTheEndpoints() {
        assertEquals(15f, lerp(0f, 10f, 1.5f))
        assertEquals(-5f, lerp(0f, 10f, -0.5f))
        assertEquals(15, lerp(0, 10, 1.5f))
        assertEquals(-5, lerp(0, 10, -0.5f))
        assertEquals(Int.MAX_VALUE, lerp(0, 1, Float.MAX_VALUE))
        assertEquals(Int.MAX_VALUE, lerp(0, Int.MAX_VALUE, 2f))
    }

    @Test
    fun intLerpRoundsToTheNearestIntegerWithTiesTowardPositiveInfinity() {
        assertEquals(2, lerp(0, 10, 0.24f))
        assertEquals(3, lerp(0, 10, 0.26f))
        assertEquals(3, lerp(0, 10, 0.25f))
        assertEquals(-2, lerp(0, -10, 0.25f))
    }

    @Test
    fun intLerpStaysExactNearIntegerLimits() {
        assertEquals(2_147_483_642, lerp(Int.MAX_VALUE - 10, Int.MAX_VALUE, 0.5f))
        assertEquals(Int.MAX_VALUE, lerp(Int.MAX_VALUE - 10, Int.MAX_VALUE, 1f))
        assertEquals(-2_147_483_643, lerp(Int.MIN_VALUE, Int.MIN_VALUE + 10, 0.5f))
        assertEquals(-2_147_483_638, lerp(Int.MIN_VALUE, Int.MIN_VALUE + 10, 1f))
    }

    @Test
    fun intLerpKeepsEqualEndpointsAboveTheFloatPrecisionLimit() {
        assertEquals(16_777_217, lerp(16_777_217, 16_777_217, 0.5f))
    }

    @Test
    fun intLerpKeepsUpstreamOverflow() {
        assertEquals(Int.MAX_VALUE, lerp(Int.MIN_VALUE, Int.MAX_VALUE, 0.75f))
    }
}
