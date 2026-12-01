// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import kotlin.test.Test
import kotlin.test.assertEquals

class NoUselessWrapperFunctionsResolutionTest {
    @Test
    fun `reports a factory over a public constructor when only another constructor is internal`() {
        assertEquals(
            1,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Row(val name: String) {
                    internal constructor(index: Int) : this(index.toString())
                }

                fun row(name: String) = Row(name)
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a call that may select a private constructor between same-arity candidates`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Row(val index: Int) {
                    private constructor(name: String, flag: Boolean = false) : this(name.length)

                    companion object {
                        fun row(name: String) = Row(name)
                    }
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a public wrapper over an internal target`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                internal fun render(value: Int) = value

                fun display(value: Int) = render(value)
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a member that forwards to a public method sharing the name of a private member`() {
        assertEquals(
            1,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Logger {
                    private fun write(value: Int) = value

                    fun relay(sink: java.io.Writer, text: String) = sink.write(text)
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a function reading a private property of a nested class`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Session {
                    class Credential(private val token: String) {
                        fun digest(other: Credential) = hashToken(other.token)
                    }
                }

                fun hashToken(t: String) = t.length
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a function reading a public property of a nested class`() {
        assertEquals(
            1,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Session {
                    class Credential(val token: String) {
                        fun digest(other: Credential) = hashToken(other.token)
                    }
                }

                fun hashToken(t: String) = t.length
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a function that drops a value parameter`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                fun close() = Unit

                fun cancel(event: java.awt.event.ActionEvent) = close()
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a function that calls a function-typed parameter`() {
        assertEquals(
            1,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                fun run(action: () -> Unit) = action()
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a wrapper that omits an opt-in marker its target carries`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                @file:OptIn(Experimental::class)

                @RequiresOptIn
                annotation class Experimental

                @Experimental
                fun render(value: Int) = value

                fun display(value: Int) = render(value)
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a wrapper that carries the opt-in marker its target carries`() {
        assertEquals(
            1,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                @RequiresOptIn
                annotation class Experimental

                @Experimental
                fun render(value: Int) = value

                @Experimental
                fun display(value: Int) = render(value)
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a public wrapper reading an internal property of its parameter`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Credential(internal val token: String)

                fun hashToken(t: String) = t.length

                fun digest(other: Credential) = hashToken(other.token)
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a wrapper that omits an opt-in marker on a property it reads`() {
        assertNoFindings(
            """
            @file:OptIn(Experimental::class)

            @RequiresOptIn
            annotation class Experimental

            class Credential(@property:Experimental val token: String)

            fun hashToken(t: String) = t.length

            fun digest(other: Credential) = hashToken(other.token)
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a wrapper that carries the opt-in marker on a property it reads`() {
        assertSingleFinding(
            """
            @RequiresOptIn
            annotation class Experimental

            class Credential(@property:Experimental val token: String)

            fun hashToken(t: String) = t.length

            @Experimental
            fun digest(other: Credential) = hashToken(other.token)
            """.trimIndent(),
            "digest",
        )
    }

    @Test
    fun `reports an internal wrapper reading an internal property of its parameter`() {
        assertEquals(
            1,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Credential(internal val token: String)

                fun hashToken(t: String) = t.length

                internal fun digest(other: Credential) = hashToken(other.token)
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a public wrapper invoking an internal function-typed property`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Runner(internal val handler: (Int) -> Unit) {
                    fun run(value: Int) = handler(value)
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a public wrapper invoking a public function-typed property`() {
        assertEquals(
            1,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                class Runner(val handler: (Int) -> Unit) {
                    fun run(value: Int) = handler(value)
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report an overload forwarder to an overload declared in another file of the package`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                "package sample\n\nfun describe(b: String, a: Int) = describe(a, b)",
                "package sample\n\nfun describe(a: Int, b: String) = Unit",
            ).size,
        )
    }

    @Test
    fun `reports a wrapper over an overload of another package`() {
        assertEquals(
            1,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                package sample

                import other.describe

                fun describe(b: String, a: Int) = describe(a, b)
                """.trimIndent(),
                "package other\n\nfun describe(a: Int, b: String) = Unit",
            ).size,
        )
    }

    @Test
    fun `does not report an extension wrapper recursing over a sibling with another receiver`() {
        assertEquals(
            0,
            lintInternalRule(
                "NoUselessWrapperFunctions",
                """
                fun String.shout(times: Int): Unit = (this as CharSequence).shout(times)

                fun CharSequence.shout(times: Int) = Unit
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a wrapper whose declared type differs from the constructed type`() {
        assertNoFindings(
            """
            fun asText(s: String): CharSequence = StringBuilder(s)
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a wrapper passing a protected library field into a public function`() {
        assertNoFindings(
            """
            import java.io.FilterInputStream
            import java.io.InputStream

            fun render(source: InputStream, size: Int): Int = size

            class Filtered(source: InputStream) : FilterInputStream(source) {
                fun show(size: Int) = render(`in`, size)
            }
            """.trimIndent(),
        )
    }
}
