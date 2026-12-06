// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import javax.swing.UIManager
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/** A property declared again while its exit runs follows the new declaration, not the exit's old target. */
class StyleAnimationExitRedeclareTest {
    @Test
    fun aPropertyDeclaredAgainMidExitLeavesTheOldTargetAndHeadsForTheNewValue() = runComposeSwingTest {
        // 0: red animated in, 1: withdrawn (the exit fades toward the original), 2: plain blue.
        var mode by mutableIntStateOf(0)
        setContent {
            Label(
                "swatch",
                style = {
                    when (mode) {
                        0 -> animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(Color.RED) }
                        1 -> Unit
                        else -> foreground(Color.BLUE)
                    }
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        val original = UIManager.getColor("Label.foreground")
        label.assertProperty(Color.RED, "the first resolve writes at once") { foreground }

        mainClock.autoAdvance = false
        mode = 1
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 6).milliseconds)
        label.assertProperty(true, "the exit is under way") { foreground != Color.RED && foreground != original }

        mode = 2
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(
            true,
            "before the old exit would have ended the color has left the fade toward the original",
        ) {
            foreground.blue > original.blue
        }

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(Color.BLUE, "the new declaration is where it ends") { foreground }
    }
}
