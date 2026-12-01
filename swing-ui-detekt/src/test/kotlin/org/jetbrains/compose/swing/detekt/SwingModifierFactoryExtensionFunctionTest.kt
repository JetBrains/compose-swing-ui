// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Finding
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals

class SwingModifierFactoryExtensionFunctionTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a factory that is not an extension on the chain`(
        label: String,
        code: String,
        name: String,
    ) {
        val findings = lint("package sample\n\n$code")

        assertEquals(1, findings.size, label)
        assertEquals(factoryNotExtensionMessage(name), findings.single().message, label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a declaration that is not a chain factory or is one`(
        label: String,
        code: String,
        allowCompilationErrors: Boolean,
    ) {
        assertEquals(0, lint("package sample\n\n$code", allowCompilationErrors).size, label)
    }

    @Test
    fun `reports a factory declared in the package of the library chain`() {
        val findings =
            lint(
                """
                package org.jetbrains.compose.swing.modifier

                fun highlighted(): SwingModifier = SwingModifier
                """.trimIndent(),
            )

        assertEquals(listOf(factoryNotExtensionMessage("highlighted")), findings.map { it.message })
        assertEquals(listOf(3), findings.map { it.line() })
    }

    @Test
    fun `reports a factory through a wildcard import and through an alias of the library chain`() {
        val wildcard =
            """
            package sample

            import org.jetbrains.compose.swing.modifier.*

            fun highlighted(): SwingModifier = SwingModifier
            """.trimIndent()
        val alias =
            """
            package sample

            import org.jetbrains.compose.swing.modifier.SwingModifier as Chain

            fun padded(): Chain = Chain
            """.trimIndent()

        val findings = listOf(wildcard, alias).map(::lint)

        assertEquals(
            listOf(
                listOf(factoryNotExtensionMessage("highlighted")),
                listOf(factoryNotExtensionMessage("padded")),
            ),
            findings.map { found -> found.map { it.message } },
        )
        assertEquals(listOf(5, 5), findings.map { it.single().line() })
    }

    @Test
    fun `does not report a chain of the consumer or one a nested declaration shadows`() {
        val consumer =
            """
            package sample

            import consumer.SwingModifier

            fun highlighted(): SwingModifier = SwingModifier
            """.trimIndent()
        val nested =
            """
            package sample

            import org.jetbrains.compose.swing.modifier.SwingModifier

            class Container {
                class SwingModifier

                fun factory(): SwingModifier = SwingModifier()
            }
            """.trimIndent()
        val typeParameter =
            """
            package sample

            import org.jetbrains.compose.swing.modifier.SwingModifier

            fun <SwingModifier> factory(): SwingModifier = error("unused")
            """.trimIndent()

        assertEquals(listOf(0, 0, 0), listOf(consumer, nested, typeParameter).map { lint(it).size })
    }

    private fun factoryNotExtensionMessage(name: String) =
        "The `$name` factory is not an extension on `SwingModifier`. " +
            "Callers build a chain by calling one factory after another, " +
            "and only an extension joins that chain. " +
            "Declare it as an extension on `SwingModifier` and build the result on `this`. " +
            "If the factory has another receiver now, take that value as a parameter."

    private fun Finding.line(): Int = entity.location.source.line

    private fun lint(
        source: String,
        allowCompilationErrors: Boolean = false,
    ) = lintFactoryRule("SwingModifierFactoryExtensionFunction", source, allowCompilationErrors)

    companion object {
        private fun case(
            label: String,
            code: String,
            name: String,
        ): Arguments = Arguments.of(label, code, name)

        private fun clean(
            label: String,
            code: String,
            allowCompilationErrors: Boolean = false,
        ): Arguments = Arguments.of(label, code, allowCompilationErrors)

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(
                case(
                    "a chain factory with no receiver",
                    "fun highlighted(): SwingModifier = SwingModifier",
                    "highlighted",
                ),
                case(
                    "a chain factory whose receiver is not the chain",
                    "fun String.highlighted(): SwingModifier = SwingModifier",
                    "highlighted",
                ),
                case(
                    "a private function off the chain",
                    "private fun highlighted(): SwingModifier = SwingModifier",
                    "highlighted",
                ),
                case(
                    "an internal function off the chain",
                    "internal fun highlighted(): SwingModifier = SwingModifier",
                    "highlighted",
                ),
                case(
                    "a function returning a concrete element",
                    "fun standalone(): PadElement = PadElement()",
                    "standalone",
                ),
                case(
                    "a function whose element return type is inferred",
                    "fun standalone() = PadElement()",
                    "standalone",
                ),
                case(
                    "an extension on another type returning an element",
                    "fun String.padded() = PadElement()",
                    "padded",
                ),
                case(
                    "the library chain by its qualified name",
                    "fun highlighted(): org.jetbrains.compose.swing.modifier.SwingModifier = SwingModifier",
                    "highlighted",
                ),
                case(
                    "a chain property with no receiver",
                    "val highlighted: SwingModifier get() = SwingModifier",
                    "highlighted",
                ),
                case(
                    "a property whose receiver is not the chain",
                    "val String.highlighted: SwingModifier get() = SwingModifier",
                    "highlighted",
                ),
                case(
                    "a property whose element type is inferred from its getter",
                    "val padded get() = PadElement()",
                    "padded",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            listOf(
                clean("a plain extension on the chain", "fun SwingModifier.highlighted(): SwingModifier = this"),
                clean(
                    "a nullable extension on the chain",
                    "fun SwingModifier?.dimmed(): SwingModifier = this ?: SwingModifier",
                ),
                clean(
                    "an extension on the chain that returns an element",
                    "fun SwingModifier.padded(): PadElement = PadElement()",
                ),
                clean(
                    "an extension on the chain that returns a Boolean",
                    "fun SwingModifier.predicate(): Boolean = this === SwingModifier",
                ),
                clean("a function that returns another type", "fun highlighted(): String = \"\""),
                clean("a function that returns a Boolean", "fun enabled(): Boolean = true"),
                clean(
                    "a function whose return type does not resolve",
                    // Missing is intentionally undeclared, so the return type does not resolve.
                    "fun highlighted(): Missing = error(\"unused\")",
                    allowCompilationErrors = true,
                ),
                clean("a function that returns a parent data modifier", "fun placement(): Placement = Placement()"),
                clean("a local function", "fun show() { fun highlighted(): SwingModifier = SwingModifier }"),
                clean(
                    "a chain type of an unrelated qualified name",
                    "fun highlighted(): sample.modifier.SwingModifier = error(\"unused\")",
                ),
                clean(
                    "the consumer chain by its qualified name",
                    "fun highlighted(): consumer.SwingModifier = consumer.SwingModifier",
                ),
                clean(
                    "an override of a member",
                    """
                    interface Styled { fun modifier(): Any }

                    class Panel : Styled { override fun modifier(): SwingModifier = SwingModifier }
                    """.trimIndent(),
                ),
                clean("a property extension on the chain", "val SwingModifier.highlighted: SwingModifier get() = this"),
                clean("a getter that returns a String", "val label get() = SwingModifier.toString().trim()"),
                clean("a getter that returns an Int", "val hash get() = SwingModifier.hashCode()"),
                clean(
                    "a companion function value",
                    """
                    class Panel {
                        companion object {
                            val Chained: (SwingModifier, SwingModifier) -> SwingModifier = { chain, _ -> chain }
                        }
                    }
                    """.trimIndent(),
                ),
            )
    }
}
