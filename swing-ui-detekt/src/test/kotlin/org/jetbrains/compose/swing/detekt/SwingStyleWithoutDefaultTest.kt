// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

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
                    @Composable fun Button(style: SwingStyle<ComponentStyleScope> = SwingStyle) = Unit
                    """,
                ),
            "unrelated types" to
                source(
                    """
                    object other {
                        interface SwingStyle<T>
                    }
                    interface SwingStyle<T>
                    @Composable fun Button(style: other.SwingStyle<Any>) = Unit
                    @Composable fun Label(style: SwingStyle<Any>) = Unit
                    """,
                    imports = "",
                ),
            "private and internal helpers" to
                source(
                    """
                    @Composable private fun ButtonNode(style: SwingStyle<ComponentStyleScope>) = Unit
                    @Composable internal fun LabelNode(style: SwingStyle<ComponentStyleScope>) = Unit
                    """,
                ),
            "override" to
                source(
                    """
                    interface Buttons {
                        @Composable fun Button(style: SwingStyle<ComponentStyleScope> = SwingStyle) = Unit
                    }
                    class Impl : Buttons {
                        @Composable override fun Button(style: SwingStyle<ComponentStyleScope>) = Unit
                    }
                    """,
                ),
            "noncomposable" to source("fun Button(style: SwingStyle<ComponentStyleScope>) = Unit"),
            "nested class beside an outer property of the same name" to
                source(
                    """
                    class Outer {
                        val SwingStyle: Any = Any()

                        class Nested {
                            @Composable fun Button(style: SwingStyle<ComponentStyleScope> = SwingStyle) = Unit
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
                    import org.jetbrains.compose.swing.style.SwingStyle.Companion
                    @Composable fun Button(style: SwingStyle<ComponentStyleScope> = Companion) = Unit
                    """,
                ),
            "imported companion alias" to
                source(
                    """
                    import org.jetbrains.compose.swing.style.SwingStyle.Companion as EmptyStyle
                    @Composable fun Button(style: SwingStyle<ComponentStyleScope> = EmptyStyle) = Unit
                    """,
                ),
            "nullable style" to
                source("@Composable fun Button(style: SwingStyle<ComponentStyleScope>? = SwingStyle) = Unit"),
            "companion style" to
                source(
                    "@Composable fun Button(style: SwingStyle<ComponentStyleScope> = SwingStyle.Companion) = Unit",
                ),
            "qualified style" to
                source(
                    """
                    @Composable fun Button(
                        style: org.jetbrains.compose.swing.style.SwingStyle<ComponentStyleScope> =
                            org.jetbrains.compose.swing.style.SwingStyle,
                    ) = Unit
                    """,
                    imports = "import org.jetbrains.compose.swing.style.ComponentStyleScope",
                ),
            "import alias" to
                source(
                    "@Composable fun Button(style: Style<ComponentStyleScope> = Style) = Unit",
                    imports =
                        "import org.jetbrains.compose.swing.style.SwingStyle as Style\n" +
                            "import org.jetbrains.compose.swing.style.ComponentStyleScope",
                ),
        )

    @TestFactory
    fun invalidStyles(): List<DynamicTest> =
        listOf(
            Triple(
                "multiple parameters",
                2,
                """
                @Composable fun Pane(
                    style: SwingStyle<ComponentStyleScope>,
                    headerStyle: SwingStyle<ComponentStyleScope>,
                ) = Unit
                """,
            ),
            Triple(
                "unrelated default",
                1,
                """
                object Other {
                    val SwingStyle: SwingStyle<ComponentStyleScope> = org.jetbrains.compose.swing.style.SwingStyle
                }
                @Composable fun Button(style: SwingStyle<ComponentStyleScope> = Other.SwingStyle) = Unit
                """,
            ),
            Triple(
                "shadowed companion",
                1,
                """
                interface Styled : SwingStyle<ComponentStyleScope>
                @Composable fun Button(SwingStyle: Styled, style: SwingStyle<ComponentStyleScope> = SwingStyle) = Unit
                """,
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

                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.style.ComponentStyleScope
                import org.jetbrains.compose.swing.style.SwingStyle

                @Composable
                fun Button(style: SwingStyle<ComponentStyleScope>) = Unit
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

                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.style.ComponentStyleScope
                import org.jetbrains.compose.swing.style.SwingStyle

                @Composable
                fun Button(style: SwingStyle<ComponentStyleScope> = SwingStyle { }) = Unit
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
        imports: String =
            "import org.jetbrains.compose.swing.style.SwingStyle\n" +
                "import org.jetbrains.compose.swing.style.ComponentStyleScope",
    ): String =
        """
        package sample
        import androidx.compose.runtime.Composable
        $imports
        $declaration
        """.trimIndent()
}
