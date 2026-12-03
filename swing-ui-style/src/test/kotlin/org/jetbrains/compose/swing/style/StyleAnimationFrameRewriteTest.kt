// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test

/** An animated frame rewrites the later entries of its style like an ordinary change of the declared value. */
class StyleAnimationFrameRewriteTest {
    @Test
    fun aSizeFrameRewritesEveryLaterEntryOfTheStyleIncludingAnUnrelatedBackground() = runComposeSwingTest {
        val plainWidth = 33
        var big by mutableStateOf(false)
        // A layered pane has no layout manager, so only the style sizes the label.
        setContent {
            LayeredPane {
                Label(
                    "swatch",
                    style = {
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                            size(if (big) 90 else 10, if (big) 90 else 10)
                        }
                        width(plainWidth)
                        background(Color.WHITE)
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        mainClock.autoAdvance = false
        big = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        label.fetch().background = Color.RED
        label.fetch().setSize(plainWidth, 1)

        mainClock.advanceTimeByFrame()

        label.assertProperty(Color.WHITE, "a changed descriptor entry rewrites every later entry of its style") {
            background
        }
        label.assertProperty(plainWidth, "the later width declaration is written over the size frame") { width }
        label.assertProperty(true, "the size frame moves the height on the frame that keeps the width") {
            height > 10 && height < 90
        }
    }
}
