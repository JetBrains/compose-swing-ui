// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals

class SwingModifierFactoryReturnTypeTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a chain factory that returns something other than the chain`(
        label: String,
        code: String,
        returned: String,
    ) {
        val findings = lint("package sample\n\n$code")

        assertEquals(1, findings.size, label)
        val finding = findings.single()
        assertEquals(
            "The `highlighted` factory returns `$returned` instead of `SwingModifier`. " +
                "Callers then depend on that concrete type, so the factory cannot change what it builds " +
                "without breaking them. Declare `SwingModifier` as the return type.",
            finding.message,
            label,
        )
        assertEquals(5, finding.entity.location.source.line, label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a declaration that returns the chain or is not a factory`(
        label: String,
        code: String,
        allowCompilationErrors: Boolean,
    ) {
        assertEquals(0, lint("package sample\n\n$code", allowCompilationErrors).size, label)
    }

    @Test
    fun `does not report a private lookup that returns a nullable element of the chain`() {
        assertEquals(
            0,
            lint("package sample\n\nprivate fun SwingModifier.findHighlight(): Highlight? = this as? Highlight").size,
        )
        assertEquals(
            1,
            lint("package sample\n\nprivate fun SwingModifier.highlighted(): Highlight = Highlight()").size,
        )
    }

    @Test
    fun `accepts a valid chain declaration across the return type and then rules`() {
        val sources =
            listOf(
                """
                package sample

                fun SwingModifier.highlighted(): SwingModifier = this
                private fun SwingModifier.padded(): SwingModifier = this
                """.trimIndent(),
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this
                fun then(chain: SwingModifier): SwingModifier = chain

                fun preserved(): SwingModifier = then(SwingModifier.padded())
                """.trimIndent(),
            )

        sources.forEach { source ->
            assertEquals(0, lint(source).size, source)
            val thenFindings = composeSwingRule("SwingModifierThen").lint(sourceWithLibrarySwingModifierImport(source))
            assertEquals(0, thenFindings.size, source)
        }
    }

    private fun lint(
        source: String,
        allowCompilationErrors: Boolean = false,
    ) = lintFactoryRule("SwingModifierFactoryReturnType", source, allowCompilationErrors)

    companion object {
        private fun case(
            label: String,
            code: String,
            returned: String,
        ): Arguments = Arguments.of(label, code, returned)

        private fun clean(
            label: String,
            code: String,
            allowCompilationErrors: Boolean = false,
        ): Arguments = Arguments.of(label, code, allowCompilationErrors)

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(
                case(
                    "a chain extension that returns the element it builds",
                    "fun SwingModifier.highlighted(): Highlight = Highlight()",
                    "Highlight",
                ),
                case(
                    "a chain extension with an inferred element",
                    "fun SwingModifier.highlighted() = Highlight()",
                    "Highlight",
                ),
                case(
                    "a fully qualified element return type",
                    "fun SwingModifier.highlighted(): sample.elements.Highlight = sample.elements.Highlight()",
                    "sample.elements.Highlight",
                ),
                case(
                    "a private chain extension that returns an element",
                    "private fun SwingModifier.highlighted(): Highlight = Highlight()",
                    "Highlight",
                ),
                case(
                    "an internal member chain extension that returns an element",
                    "class Panel { internal fun SwingModifier.highlighted(): Highlight = Highlight() }",
                    "Highlight",
                ),
                case(
                    "a chain extension property that returns an element",
                    "val SwingModifier.highlighted: Highlight get() = Highlight()",
                    "Highlight",
                ),
                case(
                    "a chain extension property with an inferred element",
                    "val SwingModifier.highlighted get() = Highlight()",
                    "Highlight",
                ),
                case(
                    "a nullable receiver returning an element",
                    "fun SwingModifier?.highlighted(): Highlight = Highlight()",
                    "Highlight",
                ),
                case(
                    "an extension returning the companion",
                    "fun SwingModifier.highlighted() = SwingModifier",
                    "Companion",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            listOf(
                clean(
                    "a chain extension that returns the chain",
                    "fun SwingModifier.highlighted(): SwingModifier = this",
                ),
                clean("a chain extension with an inferred chain", "fun SwingModifier.highlighted() = this"),
                clean(
                    "a nullable chain extension that returns the chain",
                    "fun SwingModifier?.dimmed(fallback: SwingModifier): SwingModifier = this ?: fallback",
                ),
                clean(
                    "a chain extension that returns a nullable chain",
                    "fun SwingModifier.dimmed(): SwingModifier? = null",
                ),
                clean(
                    "a chain extension property that returns the chain",
                    "val SwingModifier.highlighted: SwingModifier get() = this",
                ),
                clean(
                    "a chain extension that returns a Boolean",
                    "fun SwingModifier.predicate(): Boolean = this === SwingModifier",
                ),
                clean(
                    "a chain extension that returns a String",
                    "fun SwingModifier.describe(): String = toString()",
                ),
                clean(
                    "a chain extension whose return type does not resolve",
                    "fun SwingModifier.highlighted(): Missing = error(\"unused\")",
                    allowCompilationErrors = true,
                ),
                clean(
                    "a chain extension that returns a parent data modifier",
                    "fun SwingModifier.placed(): Placement = Placement()",
                ),
                clean("a function without a chain receiver", "fun highlighted(): Highlight = Highlight()"),
                clean(
                    "a var property",
                    """
                    var SwingModifier.highlighted: Highlight
                        get() = Highlight()
                        set(_) = Unit
                    """.trimIndent(),
                ),
                clean("a stored property with no getter", "val highlighted: Highlight = Highlight()"),
                clean(
                    "a member property",
                    "class Widget { val SwingModifier.highlighted: Highlight get() = Highlight() }",
                ),
            )
    }
}
