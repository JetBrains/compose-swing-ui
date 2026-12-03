// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.util

import kotlin.test.Test
import kotlin.test.assertEquals

class MathHelpersTest {
    @Test
    fun floatLerpReturnsEndpointsAtZeroAndOne() {
        assertEquals(2f, lerp(2f, 4f, 0f))
        assertEquals(4f, lerp(2f, 4f, 1f))
    }

    @Test
    fun floatLerpInterpolatesBetweenEndpoints() {
        assertEquals(3f, lerp(2f, 4f, 0.5f))
        assertEquals(2.5f, lerp(0f, 10f, 0.25f))
    }

    @Test
    fun floatLerpInterpolatesNegativeValues() {
        assertEquals(-5f, lerp(-10f, 0f, 0.5f))
        assertEquals(-10f, lerp(-10f, 0f, 0f))
    }

    @Test
    fun floatLerpExtrapolatesBeyondTheEndpoints() {
        assertEquals(15f, lerp(0f, 10f, 1.5f))
        assertEquals(-5f, lerp(0f, 10f, -0.5f))
    }

    @Test
    fun intLerpReturnsEndpointsAtZeroAndOne() {
        assertEquals(3, lerp(3, 9, 0f))
        assertEquals(9, lerp(3, 9, 1f))
    }

    @Test
    fun intLerpRoundsToTheNearestInteger() {
        assertEquals(2, lerp(0, 10, 0.24f))
        assertEquals(3, lerp(0, 10, 0.26f))
    }

    @Test
    fun intLerpRoundsHalfwayValuesTowardPositiveInfinity() {
        assertEquals(3, lerp(0, 10, 0.25f))
        assertEquals(-2, lerp(0, -10, 0.25f))
    }

    @Test
    fun intLerpInterpolatesNegativeValues() {
        assertEquals(-7, lerp(-10, -4, 0.5f))
        assertEquals(-4, lerp(-10, 2, 0.5f))
    }

    @Test
    fun intLerpExtrapolatesBeyondTheEndpoints() {
        assertEquals(15, lerp(0, 10, 1.5f))
        assertEquals(-5, lerp(0, 10, -0.5f))
    }

    @Test
    fun intLerpStaysExactAtTheUpperLimit() {
        assertEquals(Int.MAX_VALUE - 5, lerp(Int.MAX_VALUE - 10, Int.MAX_VALUE, 0.5f))
        assertEquals(Int.MAX_VALUE, lerp(Int.MAX_VALUE - 10, Int.MAX_VALUE, 1f))
    }

    @Test
    fun intLerpStaysExactAtTheLowerLimit() {
        assertEquals(Int.MIN_VALUE + 5, lerp(Int.MIN_VALUE, Int.MIN_VALUE + 10, 0.5f))
        assertEquals(Int.MIN_VALUE + 10, lerp(Int.MIN_VALUE, Int.MIN_VALUE + 10, 1f))
    }
}
