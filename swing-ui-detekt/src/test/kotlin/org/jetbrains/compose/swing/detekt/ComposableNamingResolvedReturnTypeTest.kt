// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream
import kotlin.test.assertEquals

class ComposableNamingResolvedReturnTypeTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `reports each composable whose name contradicts its resolved return type once`(
        label: String,
        declarations: String,
        reportedNames: List<String>,
        allowCompilationErrors: Boolean,
    ) {
        val source = sourceOf(declarations)

        val findings = RuntimeRuleLint.lint("ComposableNaming", source, allowCompilationErrors = allowCompilationErrors)

        assertEquals(
            reportedNames,
            findings.map { source.substring(it.entity.location.text.start, it.entity.location.text.end) },
            label,
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("messageCases")
    fun `states which way the name should change`(
        label: String,
        declarations: String,
        message: String,
    ) {
        val findings = RuntimeRuleLint.lint("ComposableNaming", sourceOf(declarations))

        assertEquals(listOf(message), findings.map { it.message }, label)
    }

    companion object {
        private fun sourceOf(declarations: String): String =
            listOf(
                "package androidx.compose.runtime.foo",
                "import androidx.compose.runtime.Composable",
                "class Scope",
                declarations,
            ).joinToString("\n\n")

        private fun case(
            label: String,
            declarations: String,
            vararg reportedNames: String,
        ): Arguments = Arguments.of(label, declarations, reportedNames.toList(), false)

        private fun unresolvedCase(
            label: String,
            declarations: String,
        ): Arguments = Arguments.of(label, declarations, emptyList<String>(), true)

        @JvmStatic
        fun cases(): Stream<Arguments> =
            Stream.concat(
                Stream.concat(unitDeclaredTypeCases(), valueDeclaredTypeCases()),
                inferredTypeCases(),
            )

        private fun unitDeclaredTypeCases(): Stream<Arguments> =
            Stream.of(
                case("a lowercase Unit function", "@Composable\nfun button() {}", "button"),
                case("an uppercase Unit function", "@Composable\nfun Button() {}"),
                case(
                    "functions that are not composable",
                    """
                    fun button() {}
                    fun Button() {}
                    fun GetInt(): Int { return 5 }
                    fun getInt(): Int { return 5 }
                    """.trimIndent(),
                ),
                case(
                    "operator functions",
                    """
                    object Test {
                        @Composable
                        operator fun invoke() {}

                        @Composable
                        operator fun unaryPlus() {}
                    }
                    """.trimIndent(),
                ),
                case(
                    "overrides of a generic return type",
                    """
                    interface Test<T> {
                        @Composable
                        operator fun invoke()

                        @Composable
                        fun generic(): T
                    }

                    object TestImpl : Test<Unit> {
                        @Composable
                        override fun invoke() {}

                        @Composable
                        override fun generic() {}
                    }
                    """.trimIndent(),
                ),
                unresolvedCase(
                    "an override of an unresolved supertype",
                    """
                    class MyImpl : MyComposer {
                        @Composable
                        override fun button() {}
                    }
                    """.trimIndent(),
                ),
                case("a lowercase Unit extension", "@Composable\nfun Scope.render() {}", "render"),
                case("an uppercase Unit extension", "@Composable\nfun Scope.Render() {}"),
            )

        private fun valueDeclaredTypeCases(): Stream<Arguments> =
            Stream.of(
                case("a lowercase value function", "@Composable\nfun getInt(): Int { return 5 }"),
                case("an uppercase value function", "@Composable\nfun GetInt(): Int { return 5 }", "GetInt"),
                case(
                    "nested and internal functions",
                    """
                    object Holder {
                        @Composable
                        internal fun button() {}

                        @Composable
                        internal fun GetInt(): Int { return 5 }
                    }
                    """.trimIndent(),
                    "button",
                    "GetInt",
                ),
                case(
                    "an uppercase expression body that returns a value",
                    """
                    @Composable
                    fun Theme() = "dark"
                    """.trimIndent(),
                    "Theme",
                ),
                case(
                    "a lowercase expression body that returns a value",
                    """
                    @Composable
                    fun theme() = "dark"
                    """.trimIndent(),
                ),
            )

        private fun inferredTypeCases(): Stream<Arguments> =
            Stream.of(
                case(
                    "a lowercase expression body that returns Unit",
                    """
                    @Composable
                    fun Button() {}

                    @Composable
                    fun wrapper() = Button()
                    """.trimIndent(),
                    "wrapper",
                ),
                case(
                    "an escaped uppercase expression body that returns a value",
                    """
                    @Composable
                    fun `Theme Factory`() = "dark"
                    """.trimIndent(),
                    "`Theme Factory`",
                ),
                case(
                    "an escaped lowercase expression body that returns Unit",
                    """
                    @Composable
                    fun Button() {}

                    @Composable
                    fun `paint button`() = Button()
                    """.trimIndent(),
                    "`paint button`",
                ),
                case(
                    "an escaped uppercase expression body that returns Unit",
                    """
                    @Composable
                    fun Button() {}

                    @Composable
                    fun `Paint button`() = Button()
                    """.trimIndent(),
                ),
                unresolvedCase("an expression body that does not resolve", "@Composable\nfun Widget() = missing()"),
                case(
                    "a Unit alias as the return type",
                    """
                    typealias Done = Unit

                    @Composable
                    fun Widget(): Done {}
                    """.trimIndent(),
                ),
                case("a qualified Unit as the return type", "@Composable\nfun Widget(): kotlin.Unit {}"),
            )

        @JvmStatic
        fun messageCases(): Stream<Arguments> =
            Stream.of(
                Arguments.of(
                    "a value in an expression body",
                    """
                    @Composable
                    fun Theme() = "dark"
                    """.trimIndent(),
                    VALUE_MESSAGE,
                ),
                Arguments.of(
                    "Unit in an extension",
                    "@Composable\nfun Scope.render() {}",
                    UNIT_MESSAGE,
                ),
                Arguments.of(
                    "a value in a declared type",
                    "@Composable\nfun GetInt(): Int { return 5 }",
                    VALUE_MESSAGE,
                ),
            )
    }
}

private const val UNIT_MESSAGE =
    "This composable returns `Unit` and starts with a lowercase letter. Capitalized names identify composable " +
        "content at the call site. Rename the function to start with an uppercase letter."

private const val VALUE_MESSAGE =
    "This composable returns a value and starts with an uppercase letter. Lowercase names distinguish " +
        "value-producing functions from composable content. Rename the function to start with a lowercase letter."
