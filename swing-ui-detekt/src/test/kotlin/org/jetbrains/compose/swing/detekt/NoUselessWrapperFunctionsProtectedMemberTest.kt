// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import kotlin.test.Test
import kotlin.test.assertEquals

class NoUselessWrapperFunctionsProtectedMemberTest {
    @Test
    fun `does not report fireInternalFrameEvent forwarded from a JInternalFrame subclass`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                import javax.swing.JInternalFrame

                class FiringFrame : JInternalFrame() {
                    fun fire(id: Int) = fireInternalFrameEvent(id)
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports setTitle forwarded from a JInternalFrame subclass`() {
        assertEquals(
            1,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                import javax.swing.JInternalFrame

                class Frame : JInternalFrame() {
                    fun change(value: String) = setTitle(value)
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a member forwarding to a protected member declared in the same sources`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                open class Base {
                    protected fun obtain(id: Int): Int = id
                }

                class Derived : Base() {
                    fun obtainLate(id: Int) = obtain(id)
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a member forwarding to a protected method of a Kotlin library superclass`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Trimmed : kotlin.collections.AbstractMutableList<Int>() {
                    override val size: Int get() = 0
                    override fun get(index: Int): Int = index
                    override fun set(index: Int, element: Int): Int = element
                    override fun add(index: Int, element: Int) = Unit
                    override fun removeAt(index: Int): Int = index
                    fun trim(from: Int, to: Int) = removeRange(from, to)
                }
                """.trimIndent(),
            ).size,
        )
    }
}
