// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.core.SwingRecomposer
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.declare
import org.jetbrains.compose.swing.node.rememberMirrorState
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import java.awt.Color
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/** The settlement a frame taken out of turn runs while styled components are being restyled. */
class SwingFrameClockStyleSettlementTest {
    @Test
    fun aSettlementAskedWhileRestylesAreResolvedLeavesTheRestQueued() = runSwingTest {
        var color by mutableStateOf(Color.GREEN)
        val composition = JPanel()
        val recomposer = SwingRecomposer.create(composition)
        var mounted: DisposableHandle? = null
        try {
            mounted =
                composition.setContent(parent = recomposer.compositionContext) {
                    Panel(style = SwingStyle<ContainerStyleScope> { foreground(color) }) {
                        // Each label reports its restyle, which asks for a settlement while the others still wait.
                        repeat(2) {
                            val mirror = rememberMirrorState("declared")
                            SwingNode(
                                factory = { JLabel() },
                                modifier =
                                    SwingModifier
                                        .propertyChangeListener<JLabel>("foreground") {
                                            toolTipText = "$foreground"
                                            mirror.report(toolTipText) {}
                                        }.styleable(SwingStyle),
                                update = {
                                    declare(
                                        "declared",
                                        mirror,
                                        JLabel::getToolTipText,
                                        JLabel::setToolTipText,
                                    )
                                },
                            )
                        }
                    }
                }

            val panel = composition.components.single() as JPanel
            val labels = listOf(panel.getComponent(0) as JLabel, panel.getComponent(1) as JLabel)
            color = Color.RED

            awaitUntil("every label is restyled") { labels.all { it.foreground == Color.RED } }
        } finally {
            mounted?.dispose()
            recomposer.dispose()
        }
    }

    /**
     * Suspends on the EDT until [condition] holds, yielding the EDT back between checks. A condition
     * that never becomes true fails the test at the deadline, naming [description], instead of hanging.
     */
    private suspend fun awaitUntil(
        description: String,
        condition: () -> Boolean,
    ) {
        try {
            withTimeout(SETTLE_TIMEOUT) {
                while (!condition()) yield()
            }
        } catch (timedOut: TimeoutCancellationException) {
            throw AssertionError("Timed out after $SETTLE_TIMEOUT waiting until $description", timedOut)
        }
    }

    private companion object {
        val SETTLE_TIMEOUT = 10.seconds
    }
}
