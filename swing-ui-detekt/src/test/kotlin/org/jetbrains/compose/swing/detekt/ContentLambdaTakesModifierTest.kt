// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ContentLambdaTakesModifierTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a content lambda that takes a modifier`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, lintPositions("$HEADER\n$code"), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a content lambda without a modifier`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), lintPositions("$HEADER\n$code"), label)
    }

    @Test
    fun `explains the finding without code`() {
        val finding = lint("$HEADER\nfun host(content: @Composable (SwingModifier) -> Unit) = Unit").single()

        assertEquals(
            "This content lambda is given a modifier to apply. A modifier handed to caller code can end up on " +
                "several components, and a listener in it then attaches to each. Give the lambda a scope receiver " +
                "and define custom modifier extensions in that scope so callers can apply them to the intended child.",
            finding.message,
        )
    }

    @Test
    fun `ignores a modifier type of another package`() {
        assertEquals(
            emptyList(),
            lintPositions(
                """
                package sample

                import androidx.compose.runtime.Composable
                import other.SwingModifier

                fun host(content: @Composable (SwingModifier) -> Unit) = Unit
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `ignores an annotation named Composable from another package`() {
        assertEquals(
            emptyList(),
            lintPositions(
                """
                package sample

                import other.Composable
                import org.jetbrains.compose.swing.modifier.SwingModifier

                fun host(content: @Composable (SwingModifier) -> Unit) = Unit
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `does not report a type that does not resolve`() {
        assertEquals(
            emptyList(),
            lintPositions(
                """
                package sample

                import androidx.compose.runtime.Composable

                fun host(content: @Composable (Unresolved) -> Unit) = Unit
                """.trimIndent(),
                allowCompilationErrors = true,
            ),
        )
    }

    private fun lint(
        source: String,
        allowCompilationErrors: Boolean = false,
    ) = assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("ContentLambdaTakesModifier"))
        .lintWithContext(
            environment,
            source,
            """
package other

interface SwingModifier

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE)
annotation class Composable
""",
            allowCompilationErrors = allowCompilationErrors,
        )

    /** The source each finding points at, read off the offsets because the PSI is gone once the lint returns. */
    private fun lintPositions(
        source: String,
        allowCompilationErrors: Boolean = false,
    ): List<String> =
        lint(source, allowCompilationErrors).map {
            positionOf(source, it.entity.location.text.start, it.entity.location.text.end)
        }

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.modifier.SwingModifier

class BoxScope
"""

        private const val LAMBDA = "@Composable (SwingModifier) -> Unit"

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(reportedParameters(), reportedTypes(), reportedAliases(), reportedDeclarations()).flatten()

        private fun reportedParameters(): List<Arguments> =
            listOf(
                Arguments.of("a modifier parameter", "fun host(content: $LAMBDA) = Unit", listOf(LAMBDA)),
                Arguments.of(
                    "each parameter",
                    "fun host(a: $LAMBDA, b: $LAMBDA) = Unit",
                    listOf("$LAMBDA #1", "$LAMBDA #2"),
                ),
                Arguments.of(
                    "a modifier receiver",
                    "fun host(content: @Composable SwingModifier.() -> Unit) = Unit",
                    listOf("@Composable SwingModifier.() -> Unit"),
                ),
                Arguments.of(
                    "a modifier context parameter",
                    "fun host(content: @Composable context(SwingModifier) () -> Unit) = Unit",
                    listOf("@Composable context(SwingModifier) () -> Unit"),
                ),
                Arguments.of(
                    "a modifier context parameter after another context parameter",
                    "fun host(content: @Composable context(Int, SwingModifier) () -> Unit) = Unit",
                    listOf("@Composable context(Int, SwingModifier) () -> Unit"),
                ),
                Arguments.of(
                    "a modifier among others",
                    "fun host(content: @Composable (Int, SwingModifier) -> Unit) = Unit",
                    listOf("@Composable (Int, SwingModifier) -> Unit"),
                ),
                Arguments.of(
                    "a modifier next to a scope receiver",
                    "fun host(content: @Composable BoxScope.(SwingModifier) -> Unit) = Unit",
                    listOf("@Composable BoxScope.(SwingModifier) -> Unit"),
                ),
            )

        private fun reportedTypes(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a nullable modifier",
                    "fun host(content: @Composable (SwingModifier?) -> Unit) = Unit",
                    listOf("@Composable (SwingModifier?) -> Unit"),
                ),
                Arguments.of(
                    "a written function class",
                    "fun host(content: @Composable Function2<Int, SwingModifier, Unit>) = Unit",
                    listOf("@Composable Function2<Int, SwingModifier, Unit>"),
                ),
                Arguments.of(
                    "an alias use and not its declaration",
                    """
                    typealias Slot = $LAMBDA

                    fun host(content: Slot) = Unit
                    """.trimIndent(),
                    listOf("Slot #2"),
                ),
                Arguments.of(
                    "a modifier named through an alias",
                    """
                    typealias Chain = SwingModifier

                    fun host(content: @Composable (Chain) -> Unit) = Unit
                    """.trimIndent(),
                    listOf("@Composable (Chain) -> Unit"),
                ),
                Arguments.of(
                    "a lambda nested in a function type",
                    "fun host(content: @Composable (@Composable (SwingModifier) -> Unit) -> Unit) = Unit",
                    listOf(LAMBDA),
                ),
                Arguments.of(
                    "a lambda in a type argument",
                    "fun host(slots: List<$LAMBDA>) = Unit",
                    listOf(LAMBDA),
                ),
            )

        private fun reportedAliases(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a lambda in a type argument behind an alias",
                    """
                    typealias Slots = List<$LAMBDA>

                    fun host(slots: Slots) = Unit
                    """.trimIndent(),
                    listOf("Slots #2"),
                ),
                Arguments.of(
                    "a lambda nested in a function type behind an alias",
                    """
                    typealias Wrap = (@Composable (SwingModifier) -> Unit) -> Unit

                    fun host(wrap: Wrap) = Unit
                    """.trimIndent(),
                    listOf("Wrap #2"),
                ),
                Arguments.of(
                    "a lambda written as the argument of a generic alias, reported at the argument",
                    """
                    typealias Slots<T> = List<T>

                    fun host(slots: Slots<$LAMBDA>) = Unit
                    """.trimIndent(),
                    listOf(LAMBDA),
                ),
                Arguments.of(
                    "a nested lambda alias behind an alias, reported once",
                    """
                    typealias Slot = $LAMBDA
                    typealias Slots = List<Slot>

                    fun host(slots: Slots) = Unit
                    """.trimIndent(),
                    listOf("Slots #2"),
                ),
            )

        private fun reportedDeclarations(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a constructor property",
                    "class Holder(private val pane: @Composable (Int, SwingModifier) -> Unit)",
                    listOf("@Composable (Int, SwingModifier) -> Unit"),
                ),
                Arguments.of("a private function", "private fun host(content: $LAMBDA) = Unit", listOf(LAMBDA)),
                Arguments.of("a composable function", "@Composable fun host(content: $LAMBDA) = Unit", listOf(LAMBDA)),
                Arguments.of(
                    "an interface member",
                    """
                    interface Slots {
                        fun host(content: $LAMBDA)
                    }
                    """.trimIndent(),
                    listOf(LAMBDA),
                ),
                Arguments.of(
                    "an overriding declaration only at its base",
                    """
                    interface Slots {
                        fun host(content: $LAMBDA)
                    }

                    class Impl : Slots {
                        override fun host(content: $LAMBDA) = Unit
                    }
                    """.trimIndent(),
                    listOf("$LAMBDA #1"),
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = passedTypes() + passedDeclarations()

        private fun passedTypes(): List<Arguments> =
            listOf(
                Arguments.of("a content lambda without parameters", "fun host(content: @Composable () -> Unit) = Unit"),
                Arguments.of(
                    "a non-modifier context parameter",
                    "fun host(content: @Composable context(Int) (String) -> Unit) = Unit",
                ),
                Arguments.of("a scope receiver", "fun host(content: @Composable BoxScope.() -> Unit) = Unit"),
                Arguments.of(
                    "a modifier transform that is not composable",
                    "fun host(transform: (SwingModifier) -> SwingModifier) = Unit",
                ),
                Arguments.of(
                    "a modifier receiver that is not composable",
                    "fun host(block: SwingModifier.() -> Unit) = Unit",
                ),
                Arguments.of(
                    "a composable modifier factory that returns a modifier",
                    "fun host(factory: @Composable SwingModifier.() -> SwingModifier) = Unit",
                ),
                Arguments.of("a plain modifier parameter", "fun host(modifier: SwingModifier) = Unit"),
                Arguments.of(
                    "a modifier inside a type argument",
                    "fun host(content: @Composable (List<SwingModifier>) -> Unit) = Unit",
                ),
                Arguments.of(
                    "a modifier list behind an alias",
                    """
                    typealias Mods = List<SwingModifier>

                    fun host(mods: Mods) = Unit
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a lambda without a modifier in a type argument behind an alias",
                    """
                    typealias Slots = List<@Composable () -> Unit>

                    fun host(slots: Slots) = Unit
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a lambda that is not composable in a type argument behind an alias",
                    """
                    typealias Slots = List<(SwingModifier) -> Unit>

                    fun host(slots: Slots) = Unit
                    """.trimIndent(),
                ),
            )

        private fun passedDeclarations(): List<Arguments> =
            listOf(
                Arguments.of("a local value", "fun host() { val content: $LAMBDA = { } }"),
                Arguments.of("a top-level property", "val content: $LAMBDA = { }"),
                Arguments.of("a return type", "fun host(): $LAMBDA = { }"),
                Arguments.of("an alias declaration alone", "typealias Slot = $LAMBDA"),
                Arguments.of(
                    "a lambda literal argument",
                    """
                    fun host(content: @Composable () -> Unit) = Unit

                    fun call() = host { }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a lambda literal parameter",
                    "val transform: (SwingModifier) -> Int = { modifier: SwingModifier -> 0 }",
                ),
            )
    }
}
