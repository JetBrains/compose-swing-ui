// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.FakeLanguageVersionSettings
import dev.detekt.test.utils.KotlinAnalysisApiEngine
import dev.detekt.test.utils.createEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The library's `column` takes a `Comparator<Any?>`, which no bounded ordering factory such as `naturalOrder` can be;
// a `column` of another package takes any comparator so those factory calls resolve as written.
private val ANY_COMPARATOR_COLUMN =
    """
    package decoy
    import org.jetbrains.compose.swing.components.selection.TableScope
    fun <R> TableScope<R>.column(header: String, comparator: Comparator<*>? = null, value: (R) -> Any?) {}
    """.trimIndent()

private const val OTHER_RUN = "package other\nfun <T> run(block: () -> T): T = block()"

private const val OTHER_REMEMBER = "package other\nfun <T> remember(block: () -> T): T = block()"

private const val OTHER_UNRELATED = "package other\nfun unrelated() {}"

private const val SAME_PACKAGE_REMEMBER = "package sample\nfun <T> remember(block: () -> T): T = block()"

class UnheldColumnComparatorTest {
    private fun lint(
        source: String,
        vararg dependencyCodes: String,
    ) = composeSwingRule("UnheldColumnComparator").lint(source, FakeLanguageVersionSettings(), false, *dependencyCodes)

    private fun lintTable(
        body: String,
        vararg dependencyCodes: String,
    ) = lint(
        """
        package sample

        import androidx.compose.runtime.Composable
        import org.jetbrains.compose.swing.components.selection.Table
        import org.jetbrains.compose.swing.components.selection.column

        @Composable fun table() {
            Table(rows = emptyList<String>(), columns = {
                $body
            })
        }
        """.trimIndent(),
        *dependencyCodes,
    )

    @Test
    fun `reports a comparator built with a call where the column is declared`() {
        val findings =
            lintTable("column(\"Name\", comparator = compareBy<Any?> { it.toString() }) { it }")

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
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.selection.Table
            import decoy.column

            @Composable fun table() {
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
            lint(source, ANY_COMPARATOR_COLUMN).textsIn(source),
        )
    }

    @Test
    fun `reports user factories shadowing an ordering function or its imported owner`() {
        val source =
            """
            package sample

            import java.util.Comparator as JavaOrder
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.selection.Table
            import org.jetbrains.compose.swing.components.selection.column

            object Orders { fun reverseOrder() = compareBy<Any?> { it.toString() } }
            @Composable fun table(JavaOrder: Orders) {
                fun naturalOrder() = compareBy<Any?> { it.toString() }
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
        val helper = "package sample\nfun naturalOrder(): Comparator<Any?> = compareBy { it.toString() }"
        val source =
            """
            package sample
            import java.util.Comparator.reverseOrder as descending
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.selection.Table
            import decoy.column

            @Composable fun screen() = Table(rows = emptyList<String>(), columns = {
                column("A", comparator = naturalOrder()) { it }
                column("B", comparator = kotlin.comparisons.naturalOrder<String>()) { it }
                column("C", comparator = descending<String>()) { it }
                column("D", comparator = java.util.Collections.reverseOrder<Any?>()) { it }
            })
            """.trimIndent()

        KotlinAnalysisApiEngine().use { engine ->
            val file =
                engine.compileResolved(
                    source,
                    dependencyCodes = listOf(helper, ANY_COMPARATOR_COLUMN),
                    jvmClasspathRoots = createEnvironment().jvmClasspathRoots,
                )
            val findings = composeSwingRule("UnheldColumnComparator").visitFile(file, FakeLanguageVersionSettings())
            assertEquals(listOf("naturalOrder()"), findings.textsIn(source))
        }
    }

    @Test
    fun `reports a comparator built with a lambda where the column is declared`() {
        assertEquals(
            1,
            lintTable(
                "column(\"Name\", comparator = { a: Any?, b: Any? -> a.toString().compareTo(b.toString()) }) { it }",
            ).size,
        )
    }

    @Test
    fun `reports a comparator built through an explicit table receiver`() {
        assertEquals(
            1,
            lintTable("this.column(\"Name\", comparator = compareBy<Any?> { it.toString() }) { it }").size,
        )
    }

    @Test
    fun `reports a comparator built inside a transparent run block`() {
        assertEquals(
            1,
            lintTable(
                """
                run {
                    column("Name", comparator = compareBy<Any?> { it.toString() }) { it }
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
                    column("Name", comparator = compareBy<Any?> { it.toString() }) { it }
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        run {
                            column("Name", comparator = compareBy<Any?> { it.toString() }) { it }
                        }
                    })
                }
                """.trimIndent(),
                OTHER_RUN,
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        run {
                            column("Name", comparator = compareBy<Any?> { it.toString() }) { it }
                        }
                    })
                }
                """.trimIndent(),
                OTHER_UNRELATED,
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        run {
                            column("Name", comparator = compareBy<Any?> { it.toString() }) { it }
                        }
                    })
                }
                """.trimIndent(),
                OTHER_UNRELATED,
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        withScope {
                            column("Name", comparator = compareBy<Any?> { it.toString() }) { it }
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
                        object : Comparator<Any?> {
                            override fun compare(first: Any?, second: Any?): Int = 0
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
                val byName = compareBy<Any?> { it.toString() }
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

                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun people(names: List<String>) {
                    val byName = compareBy<Any?> { it.toString() }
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
            lintTable(
                "column(\"Name\", comparator = Comparators.byName()) { it }",
                "package sample\nobject Comparators { fun byName() = compareBy<Any?> { it.toString() } }",
            ).size,
        )
    }

    @Test
    fun `does not report a comparator produced by a type cast, which this rule does not follow`() {
        assertEquals(
            0,
            lintTable(
                "column(\"Name\", comparator = String.CASE_INSENSITIVE_ORDER as Comparator<Any?>) { it }",
            ).size,
        )
    }

    @Test
    fun `follows a local variable through another local variable to what built the comparator`() {
        assertEquals(
            1,
            lintTable(
                """
                val base = compareBy<Any?> { it.toString() }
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        val byName = remember { compareBy<Any?> { it.toString() } }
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = retain { compareBy<Any?> { it.toString() } }) { it }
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
                    comparator = androidx.compose.runtime.remember { compareBy<Any?> { it.toString() } },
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = remember { compareBy<Any?> { it.toString() } }) { it }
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import decoy.column

                @Composable fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = naturalOrder<String>()) { it }
                    })
                }
                """.trimIndent(),
                ANY_COMPARATOR_COLUMN,
            ).size,
        )
    }

    @Test
    fun `reports an unrelated call named remember`() {
        assertEquals(
            1,
            lintTable(
                "column(\"Name\", comparator = remember { compareBy<Any?> { it.toString() } }) { it }",
                SAME_PACKAGE_REMEMBER,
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = remember { compareBy<Any?> { it.toString() } }) { it }
                    })
                }
                """.trimIndent(),
                OTHER_REMEMBER,
            ).size,
        )
    }

    @Test
    fun `reports a qualified unrelated remember`() {
        assertEquals(
            1,
            lintTable(
                "column(\"Name\", comparator = other.remember { compareBy<Any?> { it.toString() } }) { it }",
                OTHER_REMEMBER,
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    fun <T> remember(block: () -> T): T = block()
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = remember { compareBy<Any?> { it.toString() } }) { it }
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                @Composable fun table() {
                    val remember: (() -> Comparator<Any?>) -> Comparator<Any?> = { it() }
                    Table(rows = emptyList<String>(), columns = {
                        column("Name", comparator = remember { compareBy<Any?> { it.toString() } }) { it }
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
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.selection.Table
                import org.jetbrains.compose.swing.components.selection.column

                class Screen {
                    fun <T> remember(block: () -> T): T = block()

                    @Composable fun table() {
                        Table(rows = emptyList<String>(), columns = {
                            column("Name", comparator = remember { compareBy<Any?> { it.toString() } }) { it }
                        })
                    }
                }
                """.trimIndent(),
            ).size,
        )
    }
}
