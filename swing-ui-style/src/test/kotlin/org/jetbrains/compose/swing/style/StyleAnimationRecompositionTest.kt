// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.clearMocks
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.withRecordedRepaints
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test

class StyleAnimationRecompositionTest {
    @Test
    fun animationFramesChangeColorsWithoutRecomposingOrLayingOut() = runComposeSwingTest {
        val probe = setUpTintedPanel()
        val tinted = onNodeWithText("tinted").assertIsOfType<JLabel>()
        val inheriting = onNodeWithText("inheriting").assertIsOfType<JLabel>()
        mainClock.autoAdvance = false
        probe.dark = true
        mainClock.advanceTimeByFrame()
        clearMocks(
            probe.panelCompositions,
            probe.tintedCompositions,
            probe.inheritingCompositions,
            probe.panelStyleRuns,
            answers = false,
        )
        var backgroundBefore: Color? = null
        var foregroundBefore: Color? = null
        tinted.assertProperty(true) {
            backgroundBefore = background
            true
        }
        inheriting.assertProperty(true) {
            foregroundBefore = foreground
            true
        }

        val frames =
            withRecordedRepaints {
                repeat(5) { mainClock.advanceTimeByFrame() }
                it
            }

        tinted.assertProperty(true, "the frames change the background") { background != backgroundBefore }
        inheriting.assertProperty(true, "the frames change the inherited foreground") {
            foreground != foregroundBefore
        }
        verify(exactly = 0) { probe.panelCompositions.run() }
        verify(exactly = 0) { probe.tintedCompositions.run() }
        verify(exactly = 0) { probe.inheritingCompositions.run() }
        verify(exactly = 0) { probe.panelStyleRuns.run() }
        tinted.assertProperty(0, "the background frames leave the label laid out") { frames.relayoutsOver(this) }
    }

    private fun ComposeSwingTest.setUpTintedPanel(): TintedPanelProbe {
        val probe = TintedPanelProbe()
        val frameCountMillis = 400
        setContent {
            SideEffect { probe.panelCompositions.run() }
            Panel(
                style = {
                    probe.panelStyleRuns.run()
                    animate(tween(frameCountMillis, easing = LinearEasing)) {
                        foreground(if (probe.dark) Color.WHITE else Color.BLACK)
                    }
                },
            ) {
                SideEffect { probe.tintedCompositions.run() }
                Label(
                    "tinted",
                    style = {
                        animate(tween(frameCountMillis, easing = LinearEasing)) {
                            background(if (probe.dark) Color.BLACK else Color.WHITE)
                        }
                    },
                )
                SideEffect { probe.inheritingCompositions.run() }
                Label("inheriting")
            }
        }
        return probe
    }
}

private class TintedPanelProbe {
    var dark by mutableStateOf(false)
    val panelCompositions = mockk<Runnable>(relaxUnitFun = true)
    val tintedCompositions = mockk<Runnable>(relaxUnitFun = true)
    val inheritingCompositions = mockk<Runnable>(relaxUnitFun = true)
    val panelStyleRuns = mockk<Runnable>(relaxUnitFun = true)
}
