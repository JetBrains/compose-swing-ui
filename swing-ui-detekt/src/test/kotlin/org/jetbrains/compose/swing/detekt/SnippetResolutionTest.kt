// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SnippetResolutionTest {
    @Test
    fun `a rule linted with context fails on a snippet that does not resolve`() {
        val failure =
            assertFailsWith<IllegalStateException> {
                ComposeSwingRuleLint.lint(RULE, "val value = missing()")
            }

        assertTrue(failure.message.orEmpty().startsWith("Snippet does not resolve:"), failure.message)
    }

    @Test
    fun `a rule linted with context fails on a dependency that does not resolve`() {
        val failure =
            assertFailsWith<IllegalStateException> {
                ComposeSwingRuleLint.lint(
                    RULE,
                    "val value = helper()",
                    dependencyContents = arrayOf("fun helper(): Int = missing()"),
                )
            }

        assertTrue(failure.message.orEmpty().startsWith("Dependency snippet 1 does not resolve:"), failure.message)
    }
}

private const val RULE = "BlockingCallInComposition"
