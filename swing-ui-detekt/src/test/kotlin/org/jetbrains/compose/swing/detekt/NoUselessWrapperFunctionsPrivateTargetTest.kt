// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import kotlin.test.Test

class NoUselessWrapperFunctionsPrivateTargetTest {
    @Test
    fun `does not report a lambda converted through a private fun interface`() {
        assertNoFindings(
            """
            private fun interface Sink {
                fun accept(value: Int)
            }

            private fun sink(block: (Int) -> Unit): Sink = Sink(block)
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a derived call that resolves to a public overload sharing the name of a private function`() {
        assertNoFindings(
            """
            class Input {
                fun asInt(): Int = 0
            }
            private fun render(flag: Boolean) = flag
            fun render(n: Int) = n

            fun display(value: Input) = render(value.asInt())
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a file-level class returned by a companion operator`() {
        assertNoFindings(
            """
            interface Api {
                companion object {
                    operator fun invoke(value: Int): Api = Impl(value)
                }
            }

            private class Impl(value: Int) : Api
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a call into a companion object hidden by private modifiers`() {
        assertNoFindings(
            """
            class Counter {
                fun next(value: Int) = increment(value)

                private companion object {
                    fun increment(value: Int): Int = value + 1
                }
            }
            """.trimIndent(),
        )
        assertNoFindings(
            """
            class Counter {
                fun next(value: Int) = increment(value)

                companion object {
                    private fun increment(value: Int): Int = value + 1
                }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report invoking a private lambda property`() {
        assertNoFindings(
            """
            class Runner(private val handler: (Int) -> Unit) {
                fun run(value: Int) = handler(value)
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report invoking a private singleton`() {
        assertNoFindings(
            """
            private object Impl {
                operator fun invoke(value: Int): Int = value + 1
            }

            fun make(value: Int): Int = Impl(value)
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a call that is ambiguous between a private and a public overload`() {
        assertNoFindings(
            """
            private fun write(value: String?) = Unit
            fun write(value: Int?) = Unit

            fun relay(value: Nothing?) = write(value)
            """.trimIndent(),
            allowCompilationErrors = true,
        )
        assertNoFindings(
            """
            fun write(value: Int?) = Unit
            private fun write(value: String?) = Unit

            fun relay(value: Nothing?) = write(value)
            """.trimIndent(),
            allowCompilationErrors = true,
        )
    }

    @Test
    fun `does not report a function whose parameter only shares the callee name`() {
        assertNoFindings(
            """
            fun close() = Unit

            fun cancel(close: java.awt.event.ActionEvent) = close()
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report an unused flag parameter named like the callee`() {
        assertNoFindings(
            """
            fun clear(queue: java.util.Queue<String>, clear: Boolean) = queue.clear()
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report text passed through a caller-supplied transform`() {
        assertNoFindings(
            """
            fun width(text: String): Int = text.length

            fun renderedWidth(text: String, render: String.() -> String) = width(text.render())
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a private helper instantiating a private type`() {
        assertNoFindings(
            """
            private class Impl(val value: Int)

            private fun make(value: Int) = Impl(value)
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a private method calling a private sibling method`() {
        assertNoFindings(
            """
            class Counter {
                private fun next(value: Int) = increment(value)

                private fun increment(value: Int): Int = value + 1
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a default-argument overload inside a class`() {
        assertNoFindings(
            """
            class Counter {
                fun add(value: Int) = add(value, 1)

                fun add(value: Int, step: Int): Int = value + step
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a wrapper over a deprecated target`() {
        assertSingleFinding(
            """
            @Deprecated("old")
            fun target(value: Int) = value

            fun wrapper(value: Int) = target(value)
            """.trimIndent(),
            "wrapper",
        )
    }
}
