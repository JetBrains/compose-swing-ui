// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.FakeLanguageVersionSettings
import dev.detekt.test.utils.KotlinAnalysisApiEngine
import dev.detekt.test.utils.createEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals

class SwingModifierThenTest {
    private fun lint(
        source: String,
        allowCompilationErrors: Boolean = false,
    ) = composeSwingRule("SwingModifierThen")
        .lint(sourceWithLibrarySwingModifierImport(source), allowCompilationErrors = allowCompilationErrors)

    @Test
    fun `resolved factories report only calls that reuse the receiver of then`() {
        val chain =
            """
            package org.jetbrains.compose.swing.modifier

            fun SwingModifier.padded(size: Int): SwingModifier = this
            fun padded(): SwingModifier = SwingModifier
            """.trimIndent()
        val source =
            """
            import org.jetbrains.compose.swing.modifier.SwingModifier
            import org.jetbrains.compose.swing.modifier.padded as pad

            fun SwingModifier.example(selected: Boolean) {
                this then pad(1)
                then(pad(2))
                this.then(if (selected) pad(3) else SwingModifier)
                this.then(with(1) { pad(4) })

                pad(5)
                this then SwingModifier.pad(6)
                this.then(with(SwingModifier) { pad(7) })
                this then pad()
                SwingModifier then pad(8)
            }
            """.trimIndent()

        KotlinAnalysisApiEngine().use { engine ->
            val file =
                engine.compileResolved(
                    source,
                    dependencyCodes = listOf(chain),
                    jvmClasspathRoots = createEnvironment().jvmClasspathRoots,
                )
            val findings = composeSwingRule("SwingModifierThen").visitFile(file, FakeLanguageVersionSettings())
            assertEquals(listOf("pad(1)", "pad(2)", "pad(3)", "pad(4)"), findings.map { it.entity.ktElement.text })
        }
    }

    @Test
    fun `resolved factories inside a stored lambda argument of then are not reported`() {
        val chain =
            """
            package org.jetbrains.compose.swing.modifier

            fun SwingModifier.padded(size: Int): SwingModifier = this
            fun SwingModifier.listener(onClick: () -> Unit): SwingModifier = this
            fun log(value: SwingModifier) = Unit
            """.trimIndent()
        val source =
            """
            import org.jetbrains.compose.swing.modifier.SwingModifier
            import org.jetbrains.compose.swing.modifier.listener
            import org.jetbrains.compose.swing.modifier.log
            import org.jetbrains.compose.swing.modifier.padded

            fun SwingModifier.example() {
                this.then(SwingModifier.listener(onClick = { log(padded(8)) }))
            }
            """.trimIndent()

        KotlinAnalysisApiEngine().use { engine ->
            val file =
                engine.compileResolved(
                    source,
                    dependencyCodes = listOf(chain),
                    jvmClasspathRoots = createEnvironment().jvmClasspathRoots,
                )
            val findings = composeSwingRule("SwingModifierThen").visitFile(file, FakeLanguageVersionSettings())
            assertEquals(emptyList(), findings.map { it.entity.ktElement.text })
        }
    }

    @Test
    fun `reports a factory taking its receiver implicitly inside then`() {
        val findings =
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.doubled(): SwingModifier = this.then(padded())
                """.trimIndent(),
            )

        assertEquals(1, findings.size)
        assertEquals(
            "The `padded()` call inside `then` runs on the receiver implicitly. A factory returns its " +
                "receiver's modifiers along with its own, so `then` adds the receiver's modifiers a second " +
                "time. Call the factory on the receiver itself, or on `SwingModifier` inside `then`.",
            findings.single().message,
        )
    }

    @Test
    fun `reports a factory taking its receiver implicitly inside a bare then call`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.doubled(): SwingModifier = then(padded())
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a bare then call shadowed by a local function`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.preserved(): SwingModifier {
                    fun then(chain: SwingModifier): SwingModifier = chain
                    return then(padded())
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a bare then call shadowed by a local property`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.preserved(): SwingModifier {
                    val then: (SwingModifier) -> SwingModifier = { it }
                    return then(padded())
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports a factory taking its receiver implicitly inside infix then`() {
        val findings =
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.doubled(): SwingModifier = this then padded()
                """.trimIndent(),
            )

        assertEquals(1, findings.size)
        assertEquals(
            "The `padded()` call inside `then` runs on the receiver implicitly. A factory returns its " +
                "receiver's modifiers along with its own, so `then` adds the receiver's modifiers a second " +
                "time. Call the factory on the receiver itself, or on `SwingModifier` inside `then`.",
            findings.single().message,
        )
    }

    @Test
    fun `reports a property getter taking its receiver implicitly inside then`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                val SwingModifier.doubled: SwingModifier
                    get() = this.then(padded())
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `reports an explicitly labeled chain receiver inside then`() {
        assertEquals(
            1,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.doubled(): SwingModifier = run {
                    this@doubled.then(padded())
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report infix then given a chain that starts from the empty one`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.explicit(): SwingModifier = this then SwingModifier.padded()
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report chaining directly onto the receiver`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.chained(): SwingModifier = this.padded()
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a factory given the empty chain explicitly`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.explicit(): SwingModifier = this.then(SwingModifier.padded())
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report then called on the empty chain`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.explicit(): SwingModifier = SwingModifier.then(padded())
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report another receiver's then call`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                class Other {
                    fun then(chain: SwingModifier): SwingModifier = chain
                }

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.preserved(other: Other): SwingModifier = other.then(padded())
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report another receiver's infix then call`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                class Other {
                    infix fun then(chain: SwingModifier): SwingModifier = chain
                }

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.preserved(other: Other): SwingModifier = other then padded()
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report then given a plain value`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                fun SwingModifier.other(that: SwingModifier): SwingModifier = this.then(that)
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not report a bare call to a function that is not declared on the chain`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                private fun layerDepth(layer: Int): SwingModifier = SwingModifier

                fun SwingModifier.layer(layer: Int): SwingModifier = this.then(layerDepth(1))
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not guess between same named top level overloads`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this
                fun padded(): SwingModifier = SwingModifier

                fun SwingModifier.doubled(): SwingModifier = this.then(padded())
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `does not use a nested factory that the call cannot see`() {
        // Deliberately unresolved: the call's `padded` is out of scope, which is the case under test.
        assertEquals(
            0,
            lint(
                """
                package sample

                fun holder() {
                    fun SwingModifier.padded(): SwingModifier = this
                }

                fun SwingModifier.doubled(): SwingModifier = this.then(padded())
                """.trimIndent(),
                allowCompilationErrors = true,
            ).size,
        )
    }

    @Test
    fun `ignores a nested padded function that hides the extension of the same name`() {
        assertEquals(
            0,
            lint(
                """
                package sample

                fun SwingModifier.padded(): SwingModifier = this

                fun SwingModifier.doubled(): SwingModifier {
                    fun padded(): SwingModifier = SwingModifier
                    return this.then(padded())
                }
                """.trimIndent(),
            ).size,
        )
    }
}
