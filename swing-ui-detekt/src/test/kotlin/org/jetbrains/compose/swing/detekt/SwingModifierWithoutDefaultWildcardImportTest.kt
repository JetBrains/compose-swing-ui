// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.FakeLanguageVersionSettings
import dev.detekt.test.lint
import dev.detekt.test.utils.KotlinAnalysisApiEngine
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class SwingModifierWithoutDefaultWildcardImportTest {
    @Test
    fun `accepts a wildcard imported empty chain unless a value shadows it`() {
        val findings =
            composeSwingRule("SwingModifierWithoutDefault").lint(
                """
                package sample

                import androidx.compose.runtime.*
                import org.jetbrains.compose.swing.modifier.*

                @Composable
                fun Label(modifier: SwingModifier = SwingModifier) = Unit

                class Host(val SwingModifier: SwingModifier) {
                    @Composable
                    fun OtherLabel(other: SwingModifier = SwingModifier) = Unit
                }
                """.trimIndent(),
            )

        assertEquals(
            "The `other` parameter defaults to `SwingModifier` instead of the empty modifier. " +
                "A caller that passes its own modifier drops these defaults, so the component loses that behavior. " +
                "Default it to the `SwingModifier` companion.",
            findings.single().message,
        )
    }

    @Test
    fun `distinguishes wildcard imported defaults from properties visible through a receiver`() {
        val messages =
            lintWildcardDefaults(
                """
                open class Parent(val SwingModifier: SwingModifier)
                class Child(injected: SwingModifier) : Parent(injected) {
                    @Composable fun Label(inherited: SwingModifier = SwingModifier) = Unit
                }

                open class PlainParent
                class PlainChild : PlainParent() {
                    @Composable fun Label(modifier: SwingModifier = SwingModifier) = Unit
                }

                @Composable fun Parent.Label(extension: SwingModifier = SwingModifier) = Unit
                """.trimIndent(),
            )
        assertEquals(2, messages.size)
        assertContains(messages.first(), "The `inherited` parameter defaults")
        assertContains(messages.last(), "The `extension` parameter defaults")
    }

    @Test
    fun `reports a property in another file that shadows a wildcard imported companion`() {
        val messages =
            lintWildcardDefaults(
                "@Composable fun Label(modifier: SwingModifier = SwingModifier) = Unit",
                """
                import org.jetbrains.compose.swing.modifier.SwingModifier as Chain
                val SwingModifier: Chain = Chain
                """.trimIndent(),
            )
        assertContains(messages.single(), "The `modifier` parameter defaults")
    }

    private fun lintWildcardDefaults(
        declarations: String,
        vararg dependencies: String,
    ): List<String> {
        val source =
            """
            import org.jetbrains.compose.swing.modifier.*
            import kotlin.collections.*

            annotation class Composable
            """.trimIndent() + "\n" + declarations
        val chain =
            """
            package org.jetbrains.compose.swing.modifier
            interface SwingModifier { companion object : SwingModifier }
            """.trimIndent()
        return KotlinAnalysisApiEngine().use { engine ->
            val file = engine.compile(source, dependencyCodes = listOf(chain, *dependencies))
            composeSwingRule("SwingModifierWithoutDefault")
                .visitFile(file, FakeLanguageVersionSettings())
                .map { it.message }
        }
    }
}
