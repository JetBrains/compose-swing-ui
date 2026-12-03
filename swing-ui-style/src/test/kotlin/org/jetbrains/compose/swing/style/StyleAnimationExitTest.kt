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

/** A style that leaves its component takes its running animation with it, and the component keeps its own value. */
class StyleAnimationExitTest {
    @Test
    fun aStyleRemovedFromTheModifierStopsItsAnimationAndRestoresTheComponentValue() = runComposeSwingTest {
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
        awaitIdle()
        label.assertProperty(original) { foreground }
        assertEquals(listOf<Any?>(original), changes)

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(original) { foreground }
        assertEquals(listOf<Any?>(original), changes)
    }

    @Test
    fun aProviderWithdrawnStopsTheAnimationOfABareNodeAndRestoresTheComponentValue() = runComposeSwingTest {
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
                SwingNode(factory = { JLabel("bare").apply { foreground = Color.BLUE } })
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.RED, "the provided style writes at once") { foreground }
        val changes = label.fetch().newValuesOf("foreground")

        mainClock.autoAdvance = false
        provided = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        awaitIdle()
        label.assertProperty(Color.BLUE) { foreground }
        assertEquals(listOf<Any?>(Color.BLUE), changes)

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(Color.BLUE) { foreground }
        assertEquals(listOf<Any?>(Color.BLUE), changes)
    }
}
