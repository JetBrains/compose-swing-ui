// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import org.jetbrains.compose.swing.rules.runtime.ComposeFqNames
import org.jetbrains.kotlin.name.FqName
import kotlin.test.Test
import kotlin.test.assertEquals

class ValidateRootOverrideTest {
    @Test
    fun `reports an override of isValidateRoot in a class, a subclass of a validate root and an object`() {
        val code =
            source(
                """
                class Host : JPanel() {
                    override fun isValidateRoot(): Boolean = true
                }

                class Pane : JScrollPane() {
                    override fun isValidateRoot(): Boolean = false
                }

                val host: JPanel =
                    object : JPanel() {
                        override fun isValidateRoot() = super.isValidateRoot()
                    }
                """,
            )

        assertEquals(listOf("isValidateRoot", "isValidateRoot", "isValidateRoot"), lint(code).textsIn(code))
    }

    @Test
    fun `does not report a member that does not override the container's`() {
        val code =
            source(
                """
                interface Root {
                    fun isValidateRoot(): Boolean
                }

                class Model : Root {
                    override fun isValidateRoot(): Boolean = true
                }

                class Probe : JPanel() {
                    fun isValidateRoot(depth: Int): Boolean = depth > 0
                }

                fun reads(host: JPanel): Boolean = host.isValidateRoot
                """,
            )

        assertEquals(emptyList(), lint(code).textsIn(code))
    }

    @Test
    fun `does not report in a module without the Compose runtime`() {
        val previous = ComposeFqNames.runtime
        try {
            ComposeFqNames.runtime = FqName("com.example.compose.missing")

            assertEquals(emptyList(), lint(source("class Host : JPanel() { override fun isValidateRoot() = true }")))
        } finally {
            ComposeFqNames.runtime = previous
        }
    }

    @Test
    fun `says what is wrong, why, and the fix`() {
        val finding = lint(source("class Host : JPanel() { override fun isValidateRoot() = true }")).single()

        assertEquals(
            "This override changes where revalidation stops. Turned off, a change inside the container can lay " +
                "out its ancestors up to the next validate root; turned on, a size change inside no longer reaches " +
                "the parent through layout. Remove it and let layout carry the size: the parent sizes its child, and " +
                "a container that follows its content asks for it during its own validation.",
            finding.message,
        )
    }

    private fun lint(code: String) = ComposeSwingRuleLint.lint("ValidateRootOverride", code)

    private fun source(declarations: String): String =
        """
        package sample

        import javax.swing.JPanel
        import javax.swing.JScrollPane

        """.trimIndent() + "\n" + declarations.trimIndent()
}
