// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.clearMocks
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.animation.core.spring
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.style.Labels
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class StyleAnimationTest {
    @Test
    fun theFirstResolveShowsTheTarget() = runComposeSwingTest {
        mainClock.autoAdvance = false
        setContent { Label("swatch", style = { animate(tween(RAMP_MILLIS)) { background(Color.RED) } }) }
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }
    }

    @Test
    fun aChangeAnimatesOverFrames() = runComposeSwingTest {
        var target by mutableStateOf(Color.BLACK)
        setContent {
            Label("swatch", style = { animate(tween(RAMP_MILLIS)) { foreground(target) } })
        }
        val label = onNodeOfType<JLabel>()
        val shown = label.fetch().newValuesOf("foreground")

        mainClock.autoAdvance = false
        target = Color.WHITE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)

        assertTrue(
            shown.any { it != Color.BLACK && it != Color.WHITE },
            "the foreground passes through colors between the endpoints: $shown",
        )
        label.assertProperty(Color.WHITE) { foreground }
    }

    @Test
    fun theDefaultSpringAnimatesLikeAnExplicitSpring() = runComposeSwingTest {
        var target by mutableStateOf(Color.BLACK)
        setContent {
            Label("default", style = { animate { foreground(target) } })
            Label("explicit", style = { animate(spring()) { foreground(target) } })
        }
        val byDefault = (onNodeWithText("default").fetch() as JLabel).newValuesOf("foreground")
        val bySpring = (onNodeWithText("explicit").fetch() as JLabel).newValuesOf("foreground")

        mainClock.autoAdvance = false
        target = Color.WHITE
        repeat(10) { mainClock.advanceTimeByFrame() }

        assertTrue(
            byDefault.any { it != Color.BLACK && it != Color.WHITE },
            "the default animation passes through colors between the endpoints: $byDefault",
        )
        assertEquals(bySpring, byDefault, "the default animation travels the frames a spring gives it")
    }

    @Test
    fun aNestedAnimateAnimatesEachConsumerOnItsOwn() = runComposeSwingTest {
        var target by mutableStateOf(Color.BLACK)
        var second by mutableStateOf(false)
        setContent {
            Panel(style = { provideNestedStyle(Labels) { animate(tween(RAMP_MILLIS)) { foreground(target) } } }) {
                Label("first")
                if (second) Label("second")
            }
        }
        onNodeWithText("first").assertProperty(Color.BLACK) { foreground }

        mainClock.autoAdvance = false
        target = Color.WHITE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        second = true
        mainClock.advanceTimeByFrame()
        onNodeWithText("second").assertProperty(
            Color.WHITE,
            "a consumer attached later shows the target on its first resolve",
        ) { foreground }
        onNodeWithText("first").assertProperty(false, "the first consumer still animates") {
            foreground == Color.WHITE
        }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        onNodeWithText("first").assertProperty(Color.WHITE) { foreground }
    }

    @Test
    fun anUnchangedAnimateBlockDoesNotResolveItsNestedStyleConsumersAgain() = runComposeSwingTest {
        var tick by mutableStateOf(0)
        val consumerResolves = mockk<Runnable>(relaxUnitFun = true)
        val nestedStyle =
            SwingStyle<ComponentStyleScope> {
                consumerResolves.run()
                foreground(Color.RED)
            }
        setContent {
            Panel(style = {
                tick
                animate(tween(RAMP_MILLIS)) { provideNestedStyle(Labels, nestedStyle) }
            }) {
                Label("consumer")
            }
        }
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED, "the consumer shows the nested style") { foreground }
        clearMocks(consumerResolves, answers = false)

        tick++
        awaitIdle()

        verify(exactly = 0) { consumerResolves.run() }
    }
}
