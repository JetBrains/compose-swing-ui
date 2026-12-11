// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onChild
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.util.lerp
import java.awt.Color
import java.awt.Font
import javax.swing.JLabel
import javax.swing.UIManager
import javax.swing.plaf.UIResource
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class StyleAnimationInheritanceTest {
    @Test
    fun descendantsInheritTheAnimatedForegroundAndFont() = runComposeSwingTest {
        val smallFont = Font(Font.DIALOG, Font.PLAIN, 12)
        val largeFont = Font(Font.DIALOG, Font.PLAIN, 24)
        var changed by mutableStateOf(false)
        setContent {
            Panel(style = {
                enabled(!changed)
                animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                    foreground(if (changed) Color.WHITE else Color.BLACK)
                    font(if (changed) largeFont else smallFont)
                }
            }) {
                Label("inherited")
            }
        }
        val label = onNodeOfType<JLabel>()
        mainClock.autoAdvance = false
        changed = true
        awaitIdle()
        label.assertProperty(false) { parent.isEnabled }
        label.assertProperty(Color.BLACK) { foreground }
        label.assertProperty(smallFont) { font }
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(false) { foreground == Color.BLACK }
        label.assertProperty(false) { foreground == Color.WHITE }
        label.assertProperty(true) { foreground == parent.foreground }
        label.assertProperty(true) { font.size in (smallFont.size + 1) until largeFont.size }
        label.assertProperty(true) { font == parent.font }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(true) { foreground === Color.WHITE }
        label.assertProperty(true) { font === largeFont }
    }

    @Test
    fun aFirstAnimatedRestyleStartsFromTheValueTheUnanimatedStyleApplied() = runComposeSwingTest {
        var animated by mutableStateOf(false)
        setContent {
            Panel(style = {
                if (animated) {
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(Color.RED) }
                } else {
                    foreground(Color.BLUE)
                }
            }) {
                Label("inherited")
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.BLUE) { foreground }
        mainClock.autoAdvance = false
        animated = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        val betweenBlueAndRed: Color.() -> Boolean = { red in 64..191 && blue in 64..191 }
        label.assertProperty(true, "the panel animates from its blue, not from its default") {
            parent.foreground.betweenBlueAndRed()
        }
        label.assertProperty(true, "the label inherits the panel's shown color") { foreground.betweenBlueAndRed() }
    }

    @Test
    fun aNonLocalAnimationKeepsTheExplicitLocalValuePublished() = runComposeSwingTest {
        var target by mutableStateOf(Color.GREEN)
        setContent {
            Panel(style = {
                foreground(Color.RED)
                animate(tween(RAMP_MILLIS, easing = LinearEasing)) { PanelForeground.provide(target) }
            }) {
                Label("inherited")
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.GREEN) { parent.foreground }
        label.assertProperty(Color.RED) { foreground }

        mainClock.autoAdvance = false
        target = Color.BLUE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)

        label.assertProperty(true, "the panel displays an intermediate color") {
            parent.foreground != Color.GREEN && parent.foreground != Color.BLUE
        }
        label.assertProperty(Color.RED, "the label still inherits the explicitly published color") { foreground }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(Color.BLUE) { parent.foreground }
        label.assertProperty(Color.RED) { foreground }
    }

    @Test
    fun descendantsStopReadingALocalAnimatingOutOfTheStyleAtOnce() = runComposeSwingTest {
        var accented by mutableStateOf(false)
        setContent {
            Panel(style = { if (accented) animate(tween(RAMP_MILLIS)) { foreground(Color.RED) } }) {
                Label("inherited")
            }
        }
        val label = onNodeOfType<JLabel>()
        val original = UIManager.getColor("Label.foreground")
        accented = true
        awaitIdle()
        label.assertProperty(true) { foreground === Color.RED }
        mainClock.autoAdvance = false
        accented = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(true, "the descendant stops seeing the local at once") { foreground === original }
        label.assertProperty(false, "only the panel's own property finishes the exit") {
            parent.foreground == Color.RED || parent.foreground == original
        }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(true) { foreground === original }
    }

    @Test
    fun detachingAnInheritingDescendantKeepsTheAncestorsAnimationRunning() = runComposeSwingTest {
        var target by mutableStateOf(Color.BLACK)
        var child by mutableStateOf(true)
        setContent {
            Panel(style = { animate(tween(RAMP_MILLIS)) { foreground(target) } }) {
                if (child) Label("inherited")
            }
        }
        val panel = onRoot().onChild()
        mainClock.autoAdvance = false
        target = Color.WHITE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        child = false
        mainClock.advanceTimeByFrame()
        onNodeOfType<JLabel>().assertDoesNotExist()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        panel.assertProperty(false) { foreground == Color.BLACK }
        panel.assertProperty(false) { foreground == Color.WHITE }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        panel.assertProperty(true) { foreground === Color.WHITE }
    }

    @Test
    fun anInheritedNullEndpointSwitchesAtHalfwayAndRestoresTheDescendantsOwnValue() = runComposeSwingTest {
        var target: Color? by mutableStateOf(null)
        setContent {
            Panel(style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(target) } }) {
                Label("inherited")
            }
        }
        val label = onNodeOfType<JLabel>()
        val original = UIManager.getColor("Label.foreground")
        target = Color.RED
        awaitIdle()
        label.assertProperty(true) { foreground === Color.RED }
        mainClock.autoAdvance = false
        target = null
        awaitIdle()
        label.assertProperty(true, "inheritance keeps the displayed value before a frame") {
            foreground === Color.RED
        }
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the null endpoint holds before halfway") { foreground === Color.RED }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the null endpoint switches past halfway") { foreground === original }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(true, "the null endpoint stays after the end") { foreground === original }
    }

    @Test
    fun aNewDescendantDoesNotReadALocalStillAnimatingOutOfTheStyle() = runComposeSwingTest {
        var accented by mutableStateOf(false)
        var child by mutableStateOf(false)
        setContent {
            Panel(style = { if (accented) animate(tween(RAMP_MILLIS)) { foreground(Color.RED) } }) {
                if (child) Label("inherited")
            }
        }
        val original = UIManager.getColor("Panel.foreground")
        accented = true
        awaitIdle()
        mainClock.autoAdvance = false
        accented = false
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        child = true
        mainClock.advanceTimeByFrame()
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true, "a newly attached child does not read the withdrawn local") {
            parent.foreground != Color.RED && parent.foreground != original && foreground is UIResource
        }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(true) { foreground is UIResource }
    }
}

private val PanelForeground = stylePropertyOf(ComponentProperties.foreground, interpolate = ::lerp)
