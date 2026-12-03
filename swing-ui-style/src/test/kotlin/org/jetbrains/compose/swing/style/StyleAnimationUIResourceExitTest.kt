// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import javax.swing.plaf.ColorUIResource
import javax.swing.plaf.UIResource
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/** An exit toward a color equal to the shown one still hands look-and-feel ownership back only when it ends. */
class StyleAnimationUIResourceExitTest {
    @Test
    fun anExitToAnEqualColorOfTheOtherOwnershipHandsOwnershipBackAtCompletion() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JLabel("swatch").apply { foreground = ColorUIResource(Color.RED) } },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        if (declared) animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(Color.RED) }
                    },
            )
        }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        label.assertProperty(false, "the declared color is the application's own") { foreground is UIResource }

        mainClock.autoAdvance = false
        declared = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(false, "a third into the exit the color is still the application's own") {
            foreground is UIResource
        }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(false, "past halfway the color is still the application's own") {
            foreground is UIResource
        }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(true, "the exit ends with the look and feel owning the color again") {
            foreground is UIResource
        }
    }
}
