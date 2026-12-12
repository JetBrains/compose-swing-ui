// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Point
import javax.swing.JLabel
import javax.swing.JTextField
import kotlin.time.Duration.Companion.milliseconds

/** Layout and text color styles interpolate between two declared values. */
class StylePropertyInterpolationTest {
    class InterpolationCase<C : Component, V>(
        val from: V,
        val to: V,
        val content: @Composable (V) -> Unit,
        val findNode: ComposeSwingTest.() -> SwingNodeInteraction<C>,
        val read: (C) -> V?,
        val isIntermediate: (V) -> Boolean,
    )

    @ParameterizedTest
    @MethodSource("cases")
    fun <C : Component, V> aPropertyPassesThroughAnIntermediateValue(case: InterpolationCase<C, V>) =
        runComposeSwingTest {
            var target by mutableStateOf(case.from)
            setContent { case.content(target) }
            val node = case.findNode(this)
            node.assertProperty(case.from, "the first style writes at once") { case.read(this) }
            mainClock.autoAdvance = false

            target = case.to
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
            node.assertProperty(true, "a halfway value lies strictly between the endpoints") {
                case.read(this)?.let(case.isIntermediate) == true
            }

            mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
            node.assertProperty(case.to) { case.read(this) }
        }

    companion object {
        @JvmStatic
        fun cases(): List<Arguments> {
            val layoutCases =
                listOf(
                    Named.of(
                        "minimumSize",
                        layoutCase({ minimumSize(it.first, it.second) }, { it.minimumSize.pair() }),
                    ),
                    Named.of(
                        "preferredSize",
                        layoutCase({ preferredSize(it.first, it.second) }, { it.preferredSize.pair() }),
                    ),
                    Named.of(
                        "maximumSize",
                        layoutCase({ maximumSize(it.first, it.second) }, { it.maximumSize.pair() }),
                    ),
                    Named.of(
                        "location",
                        layoutCase(
                            { location(Point(it.first, it.second)) },
                            { it.location.let { point -> point.x to point.y } },
                        ),
                    ),
                )
            return layoutCases.map { Arguments.of(it) } +
                TextColorAnimationTest.textColorCases().map {
                    Arguments.of(Named.of(it.name, textColorCase(it.payload)))
                }
        }

        private fun Dimension.pair() = width to height

        private fun layoutCase(
            declare: ComponentStyleScope.(Pair<Int, Int>) -> Unit,
            read: (JLabel) -> Pair<Int, Int>,
        ): InterpolationCase<JLabel, Pair<Int, Int>> {
            val from = 10 to 20
            val to = 110 to 220
            return InterpolationCase(
                from,
                to,
                content = { target ->
                    // A parent without a layout manager, so only the style positions and sizes the label.
                    LayeredPane {
                        Label(
                            "swatch",
                            style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { declare(target) } },
                        )
                    }
                },
                findNode = { onNodeOfType<JLabel>() },
                read = read,
                isIntermediate = { (first, second) ->
                    first in (from.first + 1) until to.first && second in (from.second + 1) until to.second
                },
            )
        }

        private fun textColorCase(case: TextColorAnimationTest.TextColorCase): InterpolationCase<JTextField, Color> =
            InterpolationCase(
                Color.RED,
                Color.BLUE,
                content = { target ->
                    TextField(
                        state = rememberDocumentState("text"),
                        style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { case.declare(this, target) } },
                    )
                },
                findNode = { onNodeOfType<JTextField>() },
                read = case.read,
                isIntermediate = { it != Color.RED && it != Color.BLUE },
            )
    }
}
