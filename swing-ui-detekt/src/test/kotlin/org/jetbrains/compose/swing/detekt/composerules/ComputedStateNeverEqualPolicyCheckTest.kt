// Copyright 2026 Nacho Lopez
// SPDX-License-Identifier: Apache-2.0
// Assertions use kotlin.test in place of AssertJ.

package org.jetbrains.compose.swing.detekt.composerules

import dev.detekt.api.Config
import dev.detekt.api.SourceLocation
import org.intellij.lang.annotations.Language
import org.jetbrains.compose.swing.detekt.detektRuleFactory
import org.jetbrains.compose.swing.detekt.lint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ComputedStateNeverEqualPolicyCheckTest {
    private val rule = detektRuleFactory("ComputedStateNeverEqualPolicy")(Config.empty)

    @Test
    fun `errors when neverEqualPolicy is used with computedStateOf`() {
        @Language("kotlin")
        val code =
            """
            @Composable
            fun MyComposable() {
                val a = remember { computedStateOf(neverEqualPolicy()) { "X" } }
                val b = remember { computedStateOf(policy = neverEqualPolicy()) { "X" } }
                val c = remember { computedStateOf(calculation = { "X" }, policy = (neverEqualPolicy())) }
            }
            class StateHolder {
                val d by computedStateOf(androidx.compose.runtime.neverEqualPolicy()) { "X" }
            }
            """.trimIndent()
        val errors = rule.lint(code, allowCompilationErrors = true)
        assertStartSourceLocations(
            errors,
            SourceLocation(3, 40),
            SourceLocation(4, 49),
            SourceLocation(5, 72),
            SourceLocation(8, 30),
        )
        for (error in errors) {
            assertTrue("neverEqualPolicy()" in error.message, error.message)
        }
    }

    @Test
    fun `passes when computedStateOf uses other policies, or neverEqualPolicy is used elsewhere`() {
        @Language("kotlin")
        val code =
            """
            @Composable
            fun MyComposable() {
                val a = remember { computedStateOf { "X" } }
                val b = remember { computedStateOf(referentialEqualityPolicy()) { "X" } }
                val c = remember { computedStateOf(structuralEqualityPolicy()) { "X" } }
                val d = remember { mutableStateOf("X", neverEqualPolicy()) }
                val e = remember { derivedStateOf(neverEqualPolicy()) { "X" } }
            }
            """.trimIndent()
        val errors = rule.lint(code, allowCompilationErrors = true)
        assertEquals(emptyList(), errors)
    }
}
