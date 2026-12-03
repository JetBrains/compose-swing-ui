// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import java.awt.Insets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class StyleInterpolationTest {
    @Test
    fun `insets are interpolated per side and rounded`() {
        val start = Insets(0, 10, 20, 31)
        val stop = Insets(10, 20, 40, 40)

        assertEquals(Insets(5, 15, 30, 36), lerp(start, stop, 0.5f))
        assertEquals(Insets(3, 13, 27, 34), lerp(start, stop, 0.34f))
    }

    @Test
    fun `insets keep negative sides`() {
        assertEquals(Insets(-5, 15, -30, 0), lerp(Insets(0, 10, -20, 30), Insets(-10, 20, -40, -30), 0.5f))
    }

    @Test
    fun `insets are their start at 0 and their stop at 1`() {
        val start = Insets(1, 2, 3, 4)
        val stop = Insets(5, 6, 7, 8)

        assertSame(start, lerp(start, stop, 0f))
        assertSame(stop, lerp(start, stop, 1f))
    }

    @Test
    fun `insets extrapolate beyond a fraction of 0 to 1`() {
        val start = Insets(0, 10, -10, 20)
        val stop = Insets(10, 20, 10, 40)

        assertEquals(Insets(20, 30, 30, 60), lerp(start, stop, 2f))
        assertEquals(Insets(-5, 5, -20, 10), lerp(start, stop, -0.5f))
    }

    @Test
    fun `insets in between are new and leave the arguments unchanged`() {
        val start = Insets(0, 0, 0, 0)
        val stop = Insets(10, 10, 10, 10)

        val first = lerp(start, stop, 0.5f)
        val second = lerp(start, stop, 0.5f)

        assertEquals(first, second)
        assertNotSame(first, second)
        assertEquals(Insets(0, 0, 0, 0), start)
        assertEquals(Insets(10, 10, 10, 10), stop)
    }

    @Test
    fun `insets whose result equals the stop are the stop itself`() {
        val stop = Insets(10, 20, 30, 40)

        assertSame(stop, lerp(Insets(0, 0, 0, 0), stop, 1.0000001f))
    }
}
