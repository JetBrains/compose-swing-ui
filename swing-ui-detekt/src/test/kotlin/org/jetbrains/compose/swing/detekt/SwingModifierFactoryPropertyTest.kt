// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SwingModifierFactoryPropertyTest {
    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a property that is not a getter-only top-level factory`(
        label: String,
        code: String,
    ) {
        assertEquals(0, lint("package sample\n\n$code").size, label)
    }

    @Test
    fun `reports only the getter beside a stored val`() {
        val findings =
            lint(
                """
                package sample

                val stored: SwingModifier by lazy { SwingModifier }
                val computed: SwingModifier get() = SwingModifier
                """.trimIndent(),
            )

        assertEquals(1, findings.size)
        assertTrue(findings.single().message.startsWith("The `computed` factory is not an extension on"))
    }

    @Test
    fun `reports the function but not the property of a class named SwingModifier outside the library package`() {
        val findings =
            lint(
                """
                package sample

                class SwingModifier {
                    val held: org.jetbrains.compose.swing.modifier.SwingModifier = org.jetbrains.compose.swing.modifier.SwingModifier
                    fun make(): org.jetbrains.compose.swing.modifier.SwingModifier = org.jetbrains.compose.swing.modifier.SwingModifier
                }
                """.trimIndent(),
            )

        assertEquals(1, findings.size)
        assertTrue(findings.single().message.startsWith("The `make` factory is not an extension on"))
    }

    private fun lint(source: String) = lintFactoryRule("SwingModifierFactoryExtensionFunction", source)

    companion object {
        @JvmStatic
        fun passed(): List<Arguments> = passedStored() + passedOtherShapes()

        private fun passedStored(): List<Arguments> =
            listOf(
                Arguments.of("a member stored val", "class Panel { val modifier: SwingModifier = SwingModifier }"),
                Arguments.of("a top-level stored val", "private val modifier: SwingModifier = SwingModifier"),
                Arguments.of(
                    "an object and a companion property",
                    """
                    object Styles { val first: SwingModifier = SwingModifier }

                    class Panel { companion object { private val second: SwingModifier = SwingModifier } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a var with the chain initializer",
                    "class Panel { var contentModifier: SwingModifier = SwingModifier }",
                ),
                Arguments.of("a lateinit var", "class Panel { lateinit var contentModifier: SwingModifier }"),
                Arguments.of("a stored val with an inferred type", "val modifier = SwingModifier"),
                Arguments.of(
                    "a private member getter",
                    "class Panel { private val modifier: SwingModifier get() = SwingModifier }",
                ),
                Arguments.of(
                    "a var with a getter",
                    """
                    var highlighted: SwingModifier
                        get() = SwingModifier
                        set(_) = Unit
                    """.trimIndent(),
                ),
            )

        private fun passedOtherShapes(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a lambda returning the chain",
                    "class Panel { var contentModifier: () -> SwingModifier = { SwingModifier } }",
                ),
                Arguments.of(
                    "a nullable lambda returning the chain",
                    "class Panel { var contentModifier: ((Int) -> SwingModifier)? = null }",
                ),
                Arguments.of(
                    "a constructor parameter",
                    "class Panel(val modifier: SwingModifier, var other: () -> SwingModifier)",
                ),
                Arguments.of(
                    "an abstract or interface member",
                    """
                    interface Styled { val modifier: SwingModifier }

                    abstract class Base { abstract val modifier: SwingModifier }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "an override",
                    """
                    interface Styled { val modifier: SwingModifier }

                    class Panel : Styled { override val modifier: SwingModifier = SwingModifier }
                    """.trimIndent(),
                ),
                Arguments.of("a local property", "fun show() { val modifier: SwingModifier = SwingModifier }"),
                Arguments.of(
                    "an extension property on the chain",
                    "class Panel { val SwingModifier.highlighted: SwingModifier get() = this }",
                ),
                Arguments.of(
                    "a property of another type",
                    "class Panel { val highlight: String = \"\"; var consume: (SwingModifier) -> Unit = {} }",
                ),
                Arguments.of("a getter that merely mentions the chain", "val wrapped get() = listOf(SwingModifier)"),
                Arguments.of(
                    "a chain type declared outside the library package",
                    "import consumer.SwingModifier\n\nval modifier get() = SwingModifier",
                ),
            )
    }
}
