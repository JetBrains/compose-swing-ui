// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/** An animated exit under an outer provider withdraws the inner local at once: the descendant reads the outer one. */
class StyleAnimationInheritedExitTest {
    @Test
    fun aDescendantReadsTheOuterProvidersValueWhileTheInnerPanelExits() = runComposeSwingTest {
        var accented by mutableStateOf(true)
        setContent {
            Panel(style = { foreground(Color.BLUE) }) {
                Panel(style = {
                    if (accented) animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(Color.RED) }
                }) {
                    Label("inherited")
                }
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true) { foreground === Color.RED }
        label.assertProperty(true) { parent.foreground === Color.RED }
        mainClock.autoAdvance = false
        accented = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(false) { parent.foreground == Color.RED }
        label.assertProperty(false) { parent.foreground == Color.BLUE }
        label.assertProperty(Color.BLUE, "the descendant reads the outer value at once") { foreground }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(true) { parent.foreground === Color.BLUE }
        label.assertProperty(true) { foreground === Color.BLUE }
    }
}
