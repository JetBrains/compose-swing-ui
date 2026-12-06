// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.samples.widgets.animation

import org.jetbrains.compose.swing.samples.widgets.openSection
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.performClick
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import javax.swing.JProgressBar
import javax.swing.JViewport
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class AnimationSectionTest {
    @Test
    fun switchingToTheAnimationSectionMountsItsProgressBar() =
        runComposeSwingTest {
            openSection("Animation")

            val bar = onNodeOfType<JProgressBar>().fetch<JProgressBar>()
            assertEquals(0, bar.value)
            onNodeWithText("100%").performClick()
            waitUntil { bar.value > 0 }
            assertTrue(bar.value > 0, "the animated progress bar should advance toward the target")
        }

    @Test
    fun theAnimatedProgressBarStaysWithinItsScrollViewport() =
        runComposeSwingTest {
            openSection("Animation")

            val bar = onNodeOfType<JProgressBar>().fetch<JProgressBar>()
            val viewport = generateSequence(bar.parent) { it.parent }.filterIsInstance<JViewport>().first()
            val rightEdge = SwingUtilities.convertPoint(bar.parent, bar.x, bar.y, viewport).x + bar.width
            assertTrue(
                rightEdge <= viewport.width,
                "the progress bar (right edge $rightEdge) must fit within the viewport (${viewport.width})",
            )
        }

    @Test
    fun theAlertEasesTheHighlightInAndBackToItsOriginalBackground() =
        runComposeSwingTest {
            openSection("Animation")

            val status = onNodeWithText("Build status").assertIsOfType<JLabel>()
            val highlight = onNodeWithText("Highlight").assertIsOfType<JLabel>()
            var original: Color? = null
            highlight.assertProperty(true) {
                original = background
                true
            }

            mainClock.autoAdvance = false
            onNodeWithText("Alert").performClick()
            mainClock.advanceTimeBy(250.milliseconds)
            status.assertProperty(true, "the status foreground should pass through an intermediate color") {
                foreground != rampEnd && foreground != rampStart
            }
            highlight.assertProperty(true, "the highlight should ease in through an intermediate color") {
                background != original && background != rampEnd
            }
            mainClock.autoAdvance = true
            awaitIdle()
            highlight.assertProperty(rampEnd, "the highlight did not reach the alert color") { background }
            status.assertProperty(rampStart, "the status did not reach the alert color") { foreground }

            mainClock.autoAdvance = false
            onNodeWithText("Alert").performClick()
            mainClock.advanceTimeBy(250.milliseconds)
            highlight.assertProperty(true, "the highlight should ease out through an intermediate color") {
                background != rampEnd && background != original
            }
            mainClock.autoAdvance = true
            awaitIdle()
            highlight.assertProperty(false, "the highlight kept the alert color") { background == rampEnd }
            highlight.assertProperty(original, "the highlight did not return to its own background") { background }
        }
}
