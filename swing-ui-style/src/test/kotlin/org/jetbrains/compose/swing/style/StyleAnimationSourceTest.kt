// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.style.ButtonStyleScope
import org.jetbrains.compose.swing.components.style.iconTextGap
import org.jetbrains.compose.swing.components.style.margin
import org.jetbrains.compose.swing.node.movableComponentOf
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.awt.Color
import java.awt.Insets
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/**
 * What a style animation's source writes to the component after it starts: it follows a component that moves across
 * compositions, and it keeps the signed values a property takes.
 */
class StyleAnimationSourceTest {
    @Test
    fun aComponentMovedToAnotherCompositionMidAnimationReachesTheTarget() = runComposeSwingTest {
        var target by mutableStateOf(Color.BLACK)
        var inSecond by mutableStateOf(false)
        val firstHost = JPanel()
        val secondHost = JPanel()
        val firstPlacement = movableComponentOf(firstHost)
        val secondPlacement = movableComponentOf(secondHost)
        lateinit var context: CompositionContext
        lateinit var content: @Composable () -> Unit
        setContent {
            context = rememberCompositionContext()
            content =
                remember {
                    movableContentOf {
                        Label(
                            "body",
                            style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(target) } },
                        )
                    }
                }
            Panel {
                firstPlacement()
                secondPlacement()
            }
        }
        awaitIdle()
        firstHost.setContent(context) { if (!inSecond) content() }
        secondHost.setContent(context) { if (inSecond) content() }
        awaitIdle()
        val label = onNodeOfType<JLabel>()
        val original = label.fetch()
        mainClock.autoAdvance = false
        target = Color.WHITE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(true, "the animation is between its endpoints before the move") {
            foreground != Color.BLACK && foreground != Color.WHITE
        }
        label.assertProperty(true, "the label starts in the first host") { parent === firstHost }

        inSecond = true
        mainClock.advanceTimeByFrame()
        label.assertProperty(true, "the same label moves between hosts") { this === original }
        label.assertProperty(true, "the label moves to the second host") { parent === secondHost }
        label.assertProperty(Color.WHITE) { foreground }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)

        label.assertProperty(Color.WHITE) { foreground }
    }

    @TestFactory
    fun aSignedPropertyAnimatesThroughNegativeValues(): List<DynamicTest> = listOf<NegativeCase<*>>(
        NegativeCase("iconTextGap", -4, -8, -6, { iconTextGap(it) }) { iconTextGap },
        NegativeCase(
            "margin",
            Insets(-4, -2, -8, -6),
            Insets(-8, -6, -4, -10),
            Insets(-6, -4, -6, -8),
            { margin(it) },
        ) { margin },
    ).map { case ->
        dynamicTest(case.name) { runComposeSwingTest { assertAnimatesThroughNegativeValues(case) } }
    }
}

/** A property of a button that takes negative values, animated from [from] to [to]; [halfway] is half way there. */
private class NegativeCase<V>(
    val name: String,
    val from: V,
    val to: V,
    val halfway: V,
    val animated: ButtonStyleScope.(V) -> Unit,
    val read: JButton.() -> V,
)

private fun <V> ComposeSwingTest.assertAnimatesThroughNegativeValues(case: NegativeCase<V>) {
    var target by mutableStateOf(case.from)
    setContent {
        Button(
            "go",
            onClick = {},
            style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { case.animated(this, target) } },
        )
    }
    val button = onNodeOfType<JButton>()
    mainClock.autoAdvance = false
    target = case.to
    mainClock.advanceTimeByFrame()
    mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
    button.assertProperty(case.halfway) { case.read(this) }
    mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
    button.assertProperty(case.to) { case.read(this) }
}
