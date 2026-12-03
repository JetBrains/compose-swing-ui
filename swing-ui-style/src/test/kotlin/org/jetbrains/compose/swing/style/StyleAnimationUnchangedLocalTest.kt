// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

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
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test

/** A local that does not change on a frame does not restyle the components that read it. */
class StyleAnimationUnchangedLocalTest {
    @Test
    fun anAnimatedLocalHoldingItsValueDoesNotRestyleADescendantOnEveryFrame() = runComposeSwingTest {
        var target: Color? by mutableStateOf(Color.RED)
        val childStyleRun = mockk<Runnable>(relaxUnitFun = true)
        setContent {
            Panel(style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(target) } }) {
                Label("inherited", style = { childStyleRun.run() })
            }
        }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        label.assertProperty(true, "the child inherits the red") { foreground === Color.RED }

        mainClock.autoAdvance = false
        target = null
        awaitIdle()
        mainClock.advanceTimeByFrame()
        clearMocks(childStyleRun, answers = false)
        repeat(5) { mainClock.advanceTimeByFrame() }

        label.assertProperty(true, "the null endpoint holds the red on the way") { foreground === Color.RED }
        verify(exactly = 0) { childStyleRun.run() }
    }
}
