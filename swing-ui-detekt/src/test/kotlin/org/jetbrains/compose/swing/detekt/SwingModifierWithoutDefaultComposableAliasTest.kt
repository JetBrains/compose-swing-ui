// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Rule
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.test.Test
import kotlin.test.assertEquals

class SwingModifierWithoutDefaultComposableAliasTest {
    private val rule = composeSwingRule("SwingModifierWithoutDefault")

    @Test
    fun `does not report a function annotated with a qualified annotation named like the Composable alias`() {
        assertEquals(
            0,
            rule
                .lint(
                    sourceWithLibrarySwingModifierImport(
                        """
                        package sample

                        import androidx.compose.runtime.Composable as Compose

                        @other.Compose
                        fun Widget(modifier: SwingModifier) = Unit
                        """.trimIndent(),
                    ),
                    dependencyContents = arrayOf("package other\n\nannotation class Compose"),
                ).size,
        )
    }

    @Test
    fun `does not report a function annotated with an unrelated annotation imported under an alias`() {
        assertEquals(
            0,
            rule
                .lint(
                    sourceWithLibrarySwingModifierImport(
                        """
                        package sample

                        import other.Annotation as Compose

                        @Compose
                        fun Widget(modifier: SwingModifier) = Unit
                        """.trimIndent(),
                    ),
                    dependencyContents = arrayOf("package other\n\nannotation class Annotation"),
                ).size,
        )
    }

    /** `isComposable` is shared by the three rules, and the alias it resolves is the same for each. */
    @TestFactory
    fun `reports a composable declared through an imported alias of Composable`(): List<DynamicTest> =
        listOf(
            Triple(
                composeSwingRule("SwingModifierWithoutDefault"),
                "",
                "fun Widget(modifier: SwingModifier) = Unit",
            ),
            Triple(
                composeSwingRule("SwingStyleWithoutDefault"),
                "import org.jetbrains.compose.swing.style.SwingStyle",
                "fun Button(style: SwingStyle<org.jetbrains.compose.swing.style.SwingStyleScope>) = Unit",
            ),
            Triple(
                composeSwingRule("ComposableSwingModifierFactory"),
                "",
                "fun SwingModifier.highlighted(): SwingModifier = this",
            ),
        ).map { (checked: Rule, import, declaration) ->
            dynamicTest(checked.ruleName.value) {
                val source =
                    """
                    package sample

                    import androidx.compose.runtime.Composable as Compose
                    $import

                    @Compose
                    $declaration
                    """.trimIndent()
                assertEquals(1, checked.lint(sourceWithLibrarySwingModifierImport(source)).size)
            }
        }

    @Test
    fun `does not report a function annotated with a class declared in the file that shadows the Composable alias`() {
        assertEquals(
            0,
            rule
                .lint(
                    sourceWithLibrarySwingModifierImport(
                        """
                        package sample

                        import androidx.compose.runtime.Composable as Compose

                        class Host {
                            annotation class Compose

                            @Compose
                            fun Widget(modifier: SwingModifier) = Unit
                        }
                        """.trimIndent(),
                    ),
                ).size,
        )
    }

    @Test
    fun `reports a composable when a top-level class named like the Composable alias sits in the file`() {
        assertEquals(
            1,
            rule
                .lint(
                    sourceWithLibrarySwingModifierImport(
                        """
                        package sample

                        import androidx.compose.runtime.Composable as Compose

                        annotation class Compose

                        @Compose
                        fun Widget(modifier: SwingModifier) = Unit
                        """.trimIndent(),
                    ),
                ).size,
        )
    }

    @Test
    fun `does not report a function annotated with a class in the companion that shadows the Composable alias`() {
        assertEquals(
            0,
            rule
                .lint(
                    sourceWithLibrarySwingModifierImport(
                        """
                        package sample

                        import androidx.compose.runtime.Composable as Compose

                        class Host {
                            @Compose
                            fun Widget(modifier: SwingModifier) = Unit

                            companion object {
                                annotation class Compose
                            }
                        }
                        """.trimIndent(),
                    ),
                ).size,
        )
    }

    @Test
    fun `does not report a function in a class nested in the one that declares the shadowing class`() {
        assertEquals(
            0,
            rule
                .lint(
                    sourceWithLibrarySwingModifierImport(
                        """
                        package sample

                        import androidx.compose.runtime.Composable as Compose

                        class Host {
                            annotation class Compose

                            class Inner {
                                @Compose
                                fun Widget(modifier: SwingModifier) = Unit
                            }
                        }
                        """.trimIndent(),
                    ),
                ).size,
        )
    }

    @Test
    fun `reports a composable when the class named like the Composable alias is nested in an unrelated class`() {
        assertEquals(
            1,
            rule
                .lint(
                    sourceWithLibrarySwingModifierImport(
                        """
                        package sample

                        import androidx.compose.runtime.Composable as Compose

                        class Unrelated {
                            annotation class Compose
                        }

                        @Compose
                        fun Widget(modifier: SwingModifier) = Unit
                        """.trimIndent(),
                    ),
                ).size,
        )
    }
}
