// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import kotlin.test.Test

class NoUselessWrapperFunctionsCopyTest {
    @Test
    fun `does not report same-type copy whose parameters default to the receiver properties`() {
        assertNoFindings(
            """
            class Origin(val x: Float, val y: Float) {
                fun copy(x: Float = this.x, y: Float = this.y): Origin = Origin(x, y)
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports copy whose parameter defaults to a fixed value`() {
        assertSingleFinding(
            """
            class Origin(val x: Float, val y: Float) {
                fun copy(x: Float = this.x, y: Float = 0f): Origin = Origin(x, y)
            }
            """.trimIndent(),
            "copy",
        )
    }

    @Test
    fun `reports copy whose parameter defaults to another property`() {
        assertSingleFinding(
            """
            class Origin(val x: Float, val y: Float) {
                fun copy(x: Float = this.y, y: Float = this.y): Origin = Origin(x, y)
            }
            """.trimIndent(),
            "copy",
        )
    }

    @Test
    fun `reports member building another type from the receiver properties`() {
        assertSingleFinding(
            """
            class Other(val x: Float)
            class Origin(val x: Float) {
                fun toOther(x: Float = this.x): Other = Other(x)
            }
            """.trimIndent(),
            "toOther",
        )
    }

    @Test
    fun `reports top-level wrapper whose parameters default to fixed values`() {
        assertSingleFinding(
            """
            class Origin(val x: Float)
            fun origin(x: Float = 0f): Origin = Origin(x)
            """.trimIndent(),
            "origin",
        )
    }
}
