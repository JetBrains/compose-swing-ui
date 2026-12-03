// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.style.caretColor
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JTextField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** An imperative Swing write can leave a null caret color; an animation from or to null switches at its end. */
class TextColorNullSwitchTest {
    @Test
    fun caretColorKeepsItsNullStartBeforeHalfway() = runComposeSwingTest {
        var styled by mutableStateOf(false)
        setContent {
            TextField(
                value = "text",
                onValueChange = {},
                style = { if (styled) animate(tween(200, easing = LinearEasing)) { caretColor(Color.RED) } },
            )
        }
        val field = onNodeOfType<JTextField>()
        field.fetch().caretColor = null
        mainClock.autoAdvance = false
        val writes = field.fetch().newValuesOf("caretColor")

        styled = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(32.milliseconds)
        field.assertProperty(null) { caretColor }

        mainClock.advanceTimeBy(40.milliseconds)
        field.assertProperty(null) { caretColor }

        mainClock.advanceTimeBy(60.milliseconds)
        field.assertProperty(null) { caretColor }

        mainClock.advanceTimeBy(200.milliseconds)
        field.assertProperty(Color.RED) { caretColor }
        assertEquals(listOf<Any?>(Color.RED), writes)
    }

    @Test
    fun removingAnimatedCaretColorRestoresItsNullOriginal() = runComposeSwingTest {
        var styled by mutableStateOf(false)
        setContent {
            TextField(
                value = "text",
                onValueChange = {},
                style = { if (styled) animate(tween(200, easing = LinearEasing)) { caretColor(Color.BLUE) } },
            )
        }
        val field = onNodeOfType<JTextField>()
        field.fetch().caretColor = null
        styled = true
        awaitIdle()
        field.assertProperty(Color.BLUE) { caretColor }

        mainClock.autoAdvance = false
        val writes = field.fetch().newValuesOf("caretColor")
        styled = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(32.milliseconds)
        field.assertProperty(Color.BLUE) { caretColor }

        mainClock.advanceTimeBy(40.milliseconds)
        field.assertProperty(Color.BLUE) { caretColor }

        mainClock.advanceTimeBy(200.milliseconds)
        field.assertProperty(null) { caretColor }
        assertEquals(listOf<Any?>(null), writes)
    }
}
