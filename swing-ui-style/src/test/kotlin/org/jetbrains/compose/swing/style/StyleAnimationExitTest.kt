// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import javax.swing.UIManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** An exit animation outlives the demand that started it, and ends with the property back at its original. */
class StyleAnimationExitTest {
    @Test
    fun aStyleRemovedFromTheModifierMidExitAnimatesBackToTheOriginal() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        val style =
            SwingStyle<LabelStyleScope> {
                animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(Color.RED) }
            }
        setContent {
            Label("swatch", modifier = if (styled) SwingModifier.styleable(SwatchKind, style) else SwingModifier)
        }
        val label = onNodeOfType<JLabel>()
        val original = UIManager.getColor("Label.foreground")
        label.assertProperty(Color.RED, "the first resolve writes at once") { foreground }
        val changes = label.fetch().newValuesOf("foreground")

        mainClock.autoAdvance = false
        styled = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the exit has started and the style is still in effect") {
            foreground != Color.RED && foreground != original
        }
        val firstMiddle = changes.last()
        label.assertProperty(firstMiddle) { foreground }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the exit keeps running past the removal") {
            foreground != firstMiddle && foreground != original
        }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(true, "the exit ends on the original") { foreground === original }
        val settled = changes.size
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        assertEquals(settled, changes.size, "nothing is written after the exit ended")
    }

    @Test
    fun aProviderWithdrawnMidExitLetsABareNodeAnimateBackToTheOriginal() = runComposeSwingTest {
        var provided by mutableStateOf(true)
        setContent {
            Panel(
                style = {
                    if (provided) {
                        provideNestedStyle(AllComponents) {
                            animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(Color.RED) }
                        }
                    }
                },
            ) {
                SwingNode(factory = { JLabel("bare") })
            }
        }
        val label = onNodeOfType<JLabel>()
        val original = UIManager.getColor("Label.foreground")
        label.assertProperty(Color.RED, "the provided style writes at once") { foreground }
        val changes = label.fetch().newValuesOf("foreground")

        mainClock.autoAdvance = false
        provided = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the exit has started although nothing provides the style any more") {
            foreground != Color.RED && foreground != original
        }
        val firstMiddle = changes.last()
        label.assertProperty(firstMiddle) { foreground }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the exit keeps running") { foreground != firstMiddle && foreground != original }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(true, "the exit ends on the original") { foreground === original }
        val settled = changes.size
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        assertEquals(settled, changes.size, "nothing is written after the exit ended")
    }
}
