// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.style.TextStyleScope
import org.jetbrains.compose.swing.components.style.caretColor
import org.jetbrains.compose.swing.components.style.disabledTextColor
import org.jetbrains.compose.swing.components.style.selectedTextColor
import org.jetbrains.compose.swing.components.style.selectionColor
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Color
import javax.swing.JTextField
import kotlin.time.Duration.Companion.milliseconds

/** The text color setters switch at half the progress of an animation when a capture is `null`. */
class TextColorAnimationTest {
    class TextColorCase(
        val declare: TextStyleScope.(Color) -> Unit,
        val read: (JTextField) -> Color?,
        val write: (JTextField, Color?) -> Unit,
    )

    @ParameterizedTest
    @MethodSource("cases")
    fun aTextColorCapturedAsNullKeepsItUntilHalfwayAndRestoresIt(case: TextColorCase) = runComposeSwingTest {
        var styled by mutableStateOf(false)
        setContent {
            TextField(
                state = rememberDocumentState("text"),
                style = {
                    if (styled) animate(tween(RAMP_MILLIS, easing = LinearEasing)) { case.declare(this, Color.RED) }
                },
            )
        }
        val field = onNodeOfType<JTextField>()
        case.write(field.fetch(), null)
        mainClock.autoAdvance = false

        styled = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        field.assertProperty(null, "a null start holds before halfway") { case.read(this) }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        field.assertProperty(Color.RED, "the color shows past halfway") { case.read(this) }

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        field.assertProperty(Color.RED) { case.read(this) }

        styled = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        field.assertProperty(Color.RED, "a null exit holds the color before halfway") { case.read(this) }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        field.assertProperty(null, "the captured null comes back past halfway") { case.read(this) }

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        field.assertProperty(null, "the captured null stays") { case.read(this) }
    }

    companion object {
        @JvmStatic
        fun cases(): List<Arguments> = textColorCases().map { Arguments.of(it) }

        internal fun textColorCases(): List<Named<TextColorCase>> = listOf(
            Named.of(
                "caretColor",
                TextColorCase({ caretColor(it) }, { it.caretColor }, { field, color -> field.caretColor = color }),
            ),
            Named.of(
                "selectionColor",
                TextColorCase(
                    { selectionColor(it) },
                    { it.selectionColor },
                    { field, color -> field.selectionColor = color },
                ),
            ),
            Named.of(
                "selectedTextColor",
                TextColorCase(
                    { selectedTextColor(it) },
                    { it.selectedTextColor },
                    { field, color -> field.selectedTextColor = color },
                ),
            ),
            Named.of(
                "disabledTextColor",
                TextColorCase(
                    { disabledTextColor(it) },
                    { it.disabledTextColor },
                    { field, color -> field.disabledTextColor = color },
                ),
            ),
        )
    }
}
