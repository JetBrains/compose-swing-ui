// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class StyleAnimateSmokeTest {
    @Test
    fun aLabelForegroundTweensToItsTarget() = runComposeSwingTest {
        var target by mutableStateOf(Color.BLACK)
        setContent { Label("swatch", style = { animate(tween(RAMP_MILLIS)) { foreground(target) } }) }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.BLACK) { foreground }

        mainClock.autoAdvance = false
        target = Color.WHITE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(true, "the foreground differs from both endpoints halfway through") {
            val middle = foreground
            middle != Color.BLACK && middle != Color.WHITE
        }

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(Color.WHITE) { foreground }
    }
}
