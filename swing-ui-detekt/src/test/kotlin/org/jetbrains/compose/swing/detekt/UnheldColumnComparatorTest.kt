// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.FakeLanguageVersionSettings
import dev.detekt.test.lint
import dev.detekt.test.utils.KotlinAnalysisApiEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UnheldColumnComparatorTest {
    private fun lint(source: String) = composeSwingRule("UnheldColumnComparator").lint(source)

    private fun lintTable(body: String) =
        lint(
            """
            package sample

            import org.jetbrains.compose.swing.components.selection.Table

            fun table() {
                Table(rows = emptyList<String>(), columns = {
                    $body
                })
            }
            """.trimIndent(),
        )

    @Test
    fun `reports a comparator built with a call where the column is declared`() {
        val findings =
            lintTable("column(\"Name\", comparator = compareBy<String> { it }) { it }")

        assertEquals(1, findings.size)
        assertTrue(
            findings.single().message.contains(
                "This `comparator` can make the table sort its rows again on every recomposition",
            ),
        )
    }

    @Test
    fun `passes singleton factory calls and reports factories that can return a fresh comparator`() {
        val source =
            """
            package sample

            import java.util.Comparator as JavaOrder
            import java.util.Comparator.reverseOrder as descending
            import kotlin.comparisons.naturalOrder as ascending
            import org.jetbrains.compose.swing.components.selection.Table

            fun table() {
                Table(rows = emptyList<String>(), columns = {
                    column("A", comparator = java.util.Comparator.naturalOrder<String>()) { it }
                    column("B", comparator = JavaOrder.reverseOrder<String>()) { it }
                    column("C", comparator = descending<String>()) { it }
                    column("D", comparator = ascending<String>()) { it }
                    column("E", comparator = reverseOrder<String>()) { it }
                    column("F", comparator = java.util.Collections.reverseOrder<String>()) { it }
                    column("G", comparator = compareBy<String> { it.length }) { it }
                    column("H", comparator = java.util.Collections.reverseOrder(compareBy<String> { it })) { it }
                })
            }
            """.trimIndent()

        assertEquals(
            listOf("compareBy<String> { it.length }", "java.util.Collections.reverseOrder(compareBy<String> { it })"),
            lint(source).textsIn(source),
        )
    }

    @Test
    fun `reports user factories shadowing an ordering function or its imported owner`() {
        val source =
            """
            package sample

            import java.util.Comparator as JavaOrder
            import org.jetbrains.compose.swing.components.selection.Table

            object Orders { fun reverseOrder() = compareBy<String> { it.length } }
            fun table(JavaOrder: Orders) {
                fun naturalOrder() = compareBy<String> { it }
                Table(rows = emptyList<String>(), columns = {
                    column("A", comparator = naturalOrder()) { it }
                    column("B", comparator = JavaOrder.reverseOrder()) { it }
                })
            }
            """.trimIndent()

        assertEquals(listOf("naturalOrder()", "JavaOrder.reverseOrder()"), lint(source).textsIn(source))
    }

    @Test
    fun `resolves ordering factories when a same-package helper comes from another file`() {
        val table =
            """
            package org.jetbrains.compose.swing.components.selection
            fun Table(columns: Columns.() -> Unit) {}
            class Columns { fun column(comparator: Comparator<String>) {} }
            """.trimIndent()
        val helper = "package sample\nfun naturalOrder(): Comparator<String> = compareBy { it.length }"
        val source =
            """
            package sample
            import java.util.Comparator.reverseOrder as descending
            import org.jetbrains.compose.swing.components.selection.Table

            fun screen() = Table {
                column(comparator = naturalOrder())
                column(comparator = kotlin.comparisons.naturalOrder<String>())
                column(comparator = descending<String>())
            }
            """.trimIndent()

        KotlinAnalysisApiEngine().use { engine ->
            val file = engine.compile(source, dependencyCodes = listOf(table, helper))
            val findings = composeSwingRule("UnheldColumnComparator").visitFile(file, FakeLanguageVersionSettings())
            assertEquals(listOf("naturalOrder()"), findings.textsIn(source))
        }
    }

    @Test
    fun `reports a comparator built with a lambda where the column is declared`() {
        assertEquals(
            1,
            lintTable("column(\"Name\", comparator = { a: String, b: String -> a.compareTo(b) }) { it }").size,
        )
    }

    @Test
    fun `reports a comparator built through an explicit table receiver`() {
        assertEquals(
            1,
            lintTable("this.column(\"Name\", comparator = compareBy<String> { it }) { it }").size,
        )
    }

    @Test
    fun `reports a comparator built inside a transparent run block`() {
        assertEquals(
            1,
            lintTable(
                """
                run {
                    column("Name", comparator = compareBy<String> { it }) { it }
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a comparator built inside a qualified Kotlin run block`() {
        assertEquals(
            1,
            lintTable(
                """
                kotlin.run {
                    column("Name", comparator = compareBy<String> { it }) { it }
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not follow a run imported from another package`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                import other.run
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        run {
                            column("Name", comparator = compareBy<String> { it }) { it }
                        }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not follow a run from an unrelated wildcard import`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                import other.*
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        run {
                            column("Name", comparator = compareBy<String> { it }) { it }
                        }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `explicit Kotlin run wins over an unrelated wildcard import`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                import kotlin.run
                import other.*
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        run {
                            column("Name", comparator = compareBy<String> { it }) { it }
                        }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a comparator built inside an aliased Kotlin run block`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                import kotlin.run as withScope
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        withScope {
                            column("Name", comparator = compareBy<String> { it }) { it }
                        }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a comparator built with an object expression`() {
        assertEquals(
            1,
            lintTable(
                """
                column(
                    "Name",
                    comparator =
                        object : Comparator<String> {
                            override fun compare(first: String, second: String): Int = 0
                        },
                ) { it }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a comparator held by a local variable built where the column is declared`() {
        assertEquals(
            1,
            lintTable(
                """
                val byName = compareBy<String> { it }
                column("Name", comparator = byName) { it }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `follows a local variable declared in the composable across the block that declares the columns`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                import org.jetbrains.compose.swing.components.selection.Table

                fun people(names: List<String>) {
                    val byName = compareBy<String> { it }
                    Table(names, columns = {
                        column("Name", comparator = byName) { it }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a comparator built by a qualified call where the column is declared`() {
        assertEquals(
            1,
            lintTable("column(\"Name\", comparator = Comparators.byName()) { it }").size,
        )
    }

    @Test
    fun `does not report a comparator produced by a type cast, which this rule does not follow`() {
        assertEquals(
            0,
            lintTable(
                "column(\"Name\", comparator = String.CASE_INSENSITIVE_ORDER as Comparator<String>) { it }",
            ).size,
        )
    }

    @Test
    fun `follows a local variable through another local variable to what built the comparator`() {
        assertEquals(
            1,
            lintTable(
                """
                val base = compareBy<String> { it }
                val byName = base
                column("Name", comparator = byName) { it }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a comparator held across passes by remember`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                import androidx.compose.runtime.remember
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        val byName = remember { compareBy<String> { it } }
                        column("Name", comparator = byName) { it }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a comparator held by an aliased Compose remember`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                import androidx.compose.runtime.remember as retain
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = retain { compareBy<String> { it } }) { it }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a comparator held by fully qualified Compose remember`() {
        assertEquals(
            0,
            lintTable(
                """
                column(
                    "Name",
                    comparator = androidx.compose.runtime.remember { compareBy<String> { it } },
                ) { it }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a comparator held by wildcard imported Compose remember`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                import androidx.compose.runtime.*
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = remember { compareBy<String> { it } }) { it }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a default-imported ordering singleton beside an unrelated wildcard import`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                import androidx.compose.runtime.*
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = naturalOrder<String>()) { it }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports an unrelated call named remember`() {
        assertEquals(
            1,
            lintTable(
                "column(\"Name\", comparator = remember { compareBy<String> { it } }) { it }",
            ).size,
        )
    }

    @Test
    fun `reports an explicitly imported unrelated remember`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                import other.remember
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = remember { compareBy<String> { it } }) { it }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a qualified unrelated remember`() {
        assertEquals(
            1,
            lintTable(
                "column(\"Name\", comparator = other.remember { compareBy<String> { it } }) { it }",
            ).size,
        )
    }

    @Test
    fun `reports a local remember function shadowing the Compose import`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                import androidx.compose.runtime.remember
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    fun <T> remember(block: () -> T): T = block()
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = remember { compareBy<String> { it } }) { it }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a local remember property shadowing the Compose import`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                import androidx.compose.runtime.remember
                import org.jetbrains.compose.swing.components.selection.Table

                fun table() {
                    val remember: (() -> Comparator<String>) -> Comparator<String> = { it() }
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = remember { compareBy<String> { it } }) { it }
                    })
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a member remember function shadowing the Compose import`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                import androidx.compose.runtime.remember
                import org.jetbrains.compose.swing.components.selection.Table

                class Screen {
                    fun <T> remember(block: () -> T): T = block()

                    fun table() {
                        Table(rows = emptyList<String>(), columns = {
                            column("Name", comparator = remember { compareBy<String> { it } }) { it }
                        })
                    }
                }
                """.trimIndent(),
            ).size,
        )
    }
}
