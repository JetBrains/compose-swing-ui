// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.core.modifier.RememberedSwingModifier
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals

class RememberedSwingModifierElementTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports an element remembered outside a builder`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, lintPositions("$HEADER\n$code"), label)
    }

    @Test
    fun `does not report an element remembered by the builder that takes its value`() {
        val code =
            """
            @Composable fun SwingModifier.fade(a: Float): SwingModifier = then(remember(a) { AlphaElement(a) })
            @Composable fun SwingModifier.kept(a: Float): SwingModifier = then(retain(a) { AlphaElement(a) })
            """.trimIndent()
        assertEquals(emptyList(), lintPositions("$HEADER\n$code"))
    }

    /** The source each finding points at, read off the offsets because the PSI is gone once the lint returns. */
    private fun lintPositions(source: String): List<String> =
        AnalysisComposeSwingRuleAdapter(Config.empty, RememberedSwingModifier)
            .lintWithContext(
                environment,
                source,
                """
package org.jetbrains.compose.swing.modifier

class AlphaElement(val alpha: Float) : SwingModifier.Element
""",
            ).map { positionOf(source, it.entity.location.text.start, it.entity.location.text.end) }

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import org.jetbrains.compose.swing.modifier.AlphaElement
import org.jetbrains.compose.swing.modifier.SwingModifier

@Composable
fun Node(modifier: SwingModifier = SwingModifier, content: @Composable () -> Unit = {}) {}
"""

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a remembered element",
                    "@Composable fun Show(a: Float) { val kept = remember(a) { AlphaElement(a) }; " +
                        "Node(kept) }".trimIndent(),
                    listOf("remember(a) { AlphaElement(a) }"),
                ),
                Arguments.of(
                    "an element remembered where a node takes it",
                    "@Composable fun Show(a: Float) { Node(SwingModifier.then(remember(a) { AlphaElement(a) })) }"
                        .trimIndent(),
                    listOf("remember(a) { AlphaElement(a) }"),
                ),
                Arguments.of(
                    "an element remembered in a composable that returns no modifier",
                    "@Composable fun SwingModifier.Show(a: Float) { Node(then(remember(a) { AlphaElement(a) })) }"
                        .trimIndent(),
                    listOf("remember(a) { AlphaElement(a) }"),
                ),
                Arguments.of(
                    "an element remembered in a function that extends no modifier",
                    "@Composable fun fade(a: Float): SwingModifier = " +
                        "SwingModifier.then(remember(a) { AlphaElement(a) })".trimIndent(),
                    listOf("remember(a) { AlphaElement(a) }"),
                ),
                Arguments.of(
                    "an element remembered in a function local to a builder",
                    """
                    @Composable fun SwingModifier.fade(a: Float): SwingModifier {
                        @Composable fun element(): AlphaElement = remember(a) { AlphaElement(a) }
                        return then(element())
                    }
                    """.trimIndent(),
                    listOf("remember(a) { AlphaElement(a) }"),
                ),
                Arguments.of(
                    "an element remembered in a getter declared in a builder",
                    """
                    @Composable fun SwingModifier.fade(a: Float): SwingModifier {
                        val preview = object {
                            val SwingModifier.shown: SwingModifier
                                @Composable get() = then(remember(a) { AlphaElement(a) })
                        }
                        return then(AlphaElement(a))
                    }
                    """.trimIndent(),
                    listOf("remember(a) { AlphaElement(a) }"),
                ),
            )
    }
}
