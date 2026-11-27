// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.lint
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.test.Test
import kotlin.test.assertEquals

class SwingStyleWithoutDefaultTest {
    private fun lint(source: String) = composeSwingRule("SwingStyleWithoutDefault").lint(source.trimIndent())

    @TestFactory
    fun validStyles(): List<DynamicTest> =
        listOf(
            "empty style" to
                source(
                    """
                    import org.jetbrains.compose.swing.style.ButtonScope
                    @Composable fun Button(style: SwingStyle<ButtonScope> = SwingStyle) = Unit
                    """,
                ),
            "unrelated types" to
                source(
                    """
                    @Composable fun Button(style: other.SwingStyle<Any>) = Unit
                    @Composable fun Label(style: SwingStyle<Any>) = Unit
                    """,
                    imports = "",
                ),
            "private and internal helpers" to
                source(
                    """
                    @Composable private fun ButtonNode(style: SwingStyle<Any>) = Unit
                    @Composable internal fun LabelNode(style: SwingStyle<Any>) = Unit
                    """,
                ),
            "override" to source("@Composable override fun Button(style: SwingStyle<Any>) = Unit"),
            "noncomposable" to source("fun Button(style: SwingStyle<Any>) = Unit"),
            "nested class beside an outer property of the same name" to
                source(
                    """
                    class Outer {
                        val SwingStyle: Any = Any()

                        class Nested {
                            @Composable fun Button(style: SwingStyle<Any> = SwingStyle) = Unit
                        }
                    }
                    """,
                ),
        ).plus(companionStyles()).map { (name, source) ->
            dynamicTest(name) {
                assertEquals(0, lint(source).size)
            }
        }

    private fun companionStyles(): List<Pair<String, String>> =
        listOf(
            "imported companion" to
                source(
                    """
                    import org.jetbrains.compose.swing.style.ComponentStyleScope
                    import org.jetbrains.compose.swing.style.SwingStyle.Companion
                    @Composable fun Button(style: SwingStyle<ComponentStyleScope> = Companion) = Unit
                    """,
                ),
            "imported companion alias" to
                source(
                    """
                    import org.jetbrains.compose.swing.style.ComponentStyleScope
                    import org.jetbrains.compose.swing.style.SwingStyle.Companion as EmptyStyle
                    @Composable fun Button(style: SwingStyle<ComponentStyleScope> = EmptyStyle) = Unit
                    """,
                ),
            "nullable style" to source("@Composable fun Button(style: SwingStyle<Any>? = SwingStyle) = Unit"),
            "companion style" to source("@Composable fun Button(style: SwingStyle<Any> = SwingStyle.Companion) = Unit"),
            "qualified style" to
                source(
                    """
                    @Composable fun Button(
                        style: org.jetbrains.compose.swing.style.SwingStyle<Any> =
                            org.jetbrains.compose.swing.style.SwingStyle,
                    ) = Unit
                    """,
                    imports = "",
                ),
            "import alias" to
                source(
                    "@Composable fun Button(style: Style<Any> = Style) = Unit",
                    imports = "import org.jetbrains.compose.swing.style.SwingStyle as Style",
                ),
        )

    @TestFactory
    fun invalidStyles(): List<DynamicTest> =
        listOf(
            Triple(
                "multiple parameters",
                2,
                "@Composable fun Pane(style: SwingStyle<Any>, headerStyle: SwingStyle<Any>) = Unit",
            ),
            Triple(
                "unrelated default",
                1,
                """
                import consumer.Other
                @Composable fun Button(style: SwingStyle<Any> = Other.SwingStyle) = Unit
                """,
            ),
            Triple(
                "shadowed companion",
                1,
                "@Composable fun Button(SwingStyle: Any, style: SwingStyle<Any> = SwingStyle) = Unit",
            ),
        ).map { (name, count, declaration) ->
            dynamicTest(name) {
                assertEquals(count, lint(source(declaration)).size)
            }
        }

    @Test
    fun `reports a public composable whose style parameter has no default`() {
        val findings =
            lint(
                """
                package sample

                import org.jetbrains.compose.swing.style.SwingStyle

                @Composable
                fun Button(style: SwingStyle<Any>) = Unit
                """,
            )

        assertEquals(1, findings.size)
        assertEquals(
            "The `style` parameter has no default. A caller that sets no style must still pass one. " +
                "Add `= SwingStyle` as the default.",
            findings.single().message,
        )
    }

    @Test
    fun `reports a style parameter with a wrong default`() {
        val findings =
            lint(
                """
                package sample

                import org.jetbrains.compose.swing.style.SwingStyle

                @Composable
                fun Button(style: SwingStyle<Any> = SwingStyle { }) = Unit
                """,
            )

        assertEquals(1, findings.size)
        assertEquals(
            "The `style` parameter defaults to `SwingStyle { }` instead of the empty style. " +
                "A caller that passes its own style drops this default, so the component loses that appearance. " +
                "Default it to the `SwingStyle` companion.",
            findings.single().message,
        )
    }

    private fun source(
        declaration: String,
        imports: String = "import org.jetbrains.compose.swing.style.SwingStyle",
    ): String =
        """
        package sample
        $imports
        $declaration
        """.trimIndent()
}
