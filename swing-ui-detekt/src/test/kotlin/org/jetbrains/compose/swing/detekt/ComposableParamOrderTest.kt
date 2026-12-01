// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.TestConfig
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ComposableParamOrderTest {
    @Test
    fun `an element keeps its modifier first among optional parameters even when the other option is an event`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.Label
            import org.jetbrains.compose.swing.modifier.SwingModifier

            @Composable fun Status(onClick: () -> Unit = {}, modifier: SwingModifier = SwingModifier) = Label("Status")
            @Composable fun Named(onClick: () -> Unit = {}, modifier: SwingModifier = SwingModifier, value: String) {
                Status()
            }
            """.trimIndent()

        val findings = composeSwingRule("ComposableParamOrder").lint(source)

        assertEquals(2, findings.size)
        for (finding in findings) {
            assertContains(finding.message, "first optional parameter")
            assertContains(finding.message, "content")
            assertFalse(finding.message.endsWith("modifier, onClick."))
        }
    }

    @Test
    fun `a value composable that ends with an optional callback still reports a misplaced modifier`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.modifier.SwingModifier

            @Composable fun first(onDone: () -> Unit = {}, modifier: SwingModifier = SwingModifier): Int = 0
            @Composable fun second(onDone: () -> Unit = {}, modifier: SwingModifier = SwingModifier, value: Int) = value
            """.trimIndent()

        val findings = composeSwingRule("ComposableParamOrder").lint(source)

        assertEquals(2, findings.size)
        assertContains(findings[0].message, "Use this order: modifier, onDone.")
        assertContains(findings[1].message, "Use this order: value, modifier, onDone.")
    }

    @Test
    fun `a composable that emits nothing reports a modifier placed after defaulted callbacks`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.modifier.SwingModifier

            @Composable
            fun Foo(
                state: String,
                onConfirmClose: () -> Unit = {},
                onDismissConfirmation: () -> Unit = {},
                modifier: SwingModifier = SwingModifier,
            ) { }

            @Composable
            fun Bar(
                onConfirm: () -> Unit = {},
                modifier: SwingModifier = SwingModifier,
            ) { }

            @Composable
            fun Baz(
                onValueChange: (Int) -> Unit = {},
                modifier: SwingModifier = SwingModifier,
                value: Int,
            ) { }
            """.trimIndent()

        val findings = composeSwingRule("ComposableParamOrder").lint(source)

        assertEquals(3, findings.size)
        assertContains(findings[0].message, "Use this order: state, modifier, onConfirmClose, onDismissConfirmation.")
        assertContains(findings[1].message, "Use this order: modifier, onConfirm.")
        assertContains(findings[2].message, "Use this order: value, modifier, onValueChange.")
    }

    @Test
    fun `a required last parameter keeps an optional callback nontrailing`() {
        val source =
            """
            import androidx.compose.runtime.Composable

            @Composable fun Pick(count: Int = 1, onDone: () -> Unit = {}, value: Int) { }
            """.trimIndent()

        val finding = composeSwingRule("ComposableParamOrder").lint(source).single()

        assertContains(finding.message, "Start with `value`")
        assertFalse("onDone" in finding.message)
    }

    @Test
    fun `an independent required parameter violation does not diagnose a misplaced modifier or event`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.Label
            import org.jetbrains.compose.swing.modifier.SwingModifier

            @Composable fun Status(onClick: () -> Unit = {}, value: String) = Label(value)
            @Composable fun Named(modifier: SwingModifier = SwingModifier, onClick: () -> Unit = {}, value: String) {
                Label(value, modifier = modifier)
            }
            """.trimIndent()

        val findings = composeSwingRule("ComposableParamOrder").lint(source)

        assertEquals(2, findings.size)
        for (finding in findings) {
            assertContains(finding.message, "Start with `value`")
            assertFalse("modifier" in finding.message)
            assertFalse("onClick" in finding.message)
        }
    }

    @Test
    fun `reordering the other parameters leaves an already trailing function alone`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.Label
            import org.jetbrains.compose.swing.modifier.SwingModifier

            @Composable fun Status(enabled: Boolean = true, modifier: SwingModifier = SwingModifier, draw: () -> Unit) {
                Label("Status", modifier = modifier)
            }
            """.trimIndent()

        val finding = composeSwingRule("ComposableParamOrder").lint(source).single()

        assertContains(finding.message, "modifier, enabled, draw")
    }

    @Test
    fun `a trailing content slot keeps its position when optional parameters move`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.modifier.SwingModifier

            @Composable
            fun Row(
                onClick: () -> Unit = {},
                modifier: SwingModifier = SwingModifier,
                content: @Composable () -> Unit,
            ) {
                content()
            }
            """.trimIndent()

        val finding = composeSwingRule("ComposableParamOrder").lint(source).single()

        assertContains(finding.message, "modifier, onClick, content")
    }

    @Test
    fun `configured emitters use the same modifier order as built in elements`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.modifier.SwingModifier

            @Composable fun Other() = Unit
            @Composable fun Status(onClick: () -> Unit = {}, modifier: SwingModifier = SwingModifier) = Other()
            """.trimIndent()
        val factory = detektRuleFactory("ComposableParamOrder")
        val emitters = TestConfig("contentEmitters" to listOf("Other"))
        val denied = TestConfig("contentEmitters" to listOf("Other"), "contentEmittersDenylist" to listOf("Other"))

        assertContains(factory(emitters).lint(source).single().message, "first optional parameter")
        assertFalse("first optional parameter" in factory(denied).lint(source).single().message)
    }
}
