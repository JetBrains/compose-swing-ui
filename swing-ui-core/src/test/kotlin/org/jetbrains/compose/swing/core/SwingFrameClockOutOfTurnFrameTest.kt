// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.core

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.layout.layoutConstraint
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.ObserverModifierNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.VirtualSwingNode
import org.jetbrains.compose.swing.node.declare
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.node.rememberMirrorState
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.style.ContainerStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.TestLabelKind
import org.jetbrains.compose.swing.style.foreground
import org.jetbrains.compose.swing.style.styleable
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Behavioral tests for the frame [SwingFrameClock.settleInPlace] runs out of turn.
 *
 * A frame taken out of turn is what puts a declaration back onto a widget inside the event that moved it,
 * which is why it runs whatever else is queued rather than standing down for it. Frame-driven work does
 * not hold it back: the frame withholds the recomposer's broadcast instead, so it recomposes and applies
 * without carrying an animation forward by a step it has not earned. What does refuse it is a frame
 * already running, because a frame started inside one is the re-entrant apply this runtime cannot
 * survive.
 *
 * These drive the clock directly, on a recomposer that is never started: what they pin is which awaiter is
 * served in which event, and that needs each step of the interleaving placed by hand. The other direction
 * - a frame really does run out of turn when nothing holds it back - is asserted through the components
 * that ask for one, by `assertUnadoptedChangeIsNeverPainted`.
 */
class SwingFrameClockOutOfTurnFrameTest {
    @Test
    fun aFrameTakenOutOfTurnRunsWhileFrameDrivenWorkAwaitsOne() = runSwingTest {
        val recomposer = Recomposer(Dispatchers.Swing)
        val clock = SwingUiDispatcher().frameClock.apply { pace(recomposer) }
        val compositionClock = checkNotNull(recomposer.effectCoroutineContext[MonotonicFrameClock])
        // Frame-driven work parked for the whole test: what the frame withholds its broadcast from,
        // rather than standing down for.
        val frameDrivenWork = launch(start = CoroutineStart.UNDISPATCHED) { compositionClock.withFrameNanos { } }
        var served = false
        var frame: Job? = null
        try {
            frame = launch(start = CoroutineStart.UNDISPATCHED) { clock.withFrameNanos { served = true } }

            clock.settleInPlace()

            assertTrue(
                served,
                "a settlement must reach the recomposer inside the event that asked for it, whether or " +
                    "not frame-driven work is parked",
            )
        } finally {
            frame?.cancel()
            frameDrivenWork.cancel()
            clock.dispose()
            recomposer.cancel()
        }
    }

    @Test
    fun aFrameTakenOutOfTurnRecomposesWithoutAdvancingFrameDrivenWork() = runSwingTest {
        // A running recomposer, because withholding the broadcast is something only a recomposer serving
        // its own clock can be seen to do: on a recomposer that never runs, nothing is served either way.
        val composition = JPanel()
        val recomposer = SwingRecomposer.create(composition)
        var mounted: DisposableHandle? = null
        try {
            var ticks = 0
            var declared by mutableStateOf("first")
            var composedWith = ""
            mounted =
                composition.setContent(parent = recomposer.compositionContext) {
                    composedWith = declared
                    LaunchedEffect(Unit) {
                        while (true) {
                            withFrameNanos { ticks++ }
                        }
                    }
                }
            awaitUntil("the frame-driven work has taken a frame and parked for the next") { ticks >= 1 }
            val advancedBefore = ticks

            declared = "second"
            recomposer.clock.settleInPlace()

            assertEquals(
                "second",
                composedWith,
                "a settlement must recompose against the declaration standing when it runs",
            )
            // In this steady state the cadence is already holding the recomposer's clock paused - a
            // queued frame that carried frame-driven work pauses it behind itself - so this holds with or
            // without the settlement pausing on its own account. What the settlement's own pause covers is
            // the window just after a timer tick resumes the clock and before the frame it asks for runs;
            // that window is not reached here.
            assertEquals(
                advancedBefore,
                ticks,
                "a settlement must not carry frame-driven work forward by a step it has not earned",
            )
        } finally {
            mounted?.dispose()
            recomposer.dispose()
        }
    }

    @Test
    fun aFrameTakenOutOfTurnFromInsideAFrameIsDeclined() = runSwingTest {
        val recomposer = Recomposer(Dispatchers.Swing)
        val clock = SwingUiDispatcher().frameClock.apply { pace(recomposer) }
        var outerFrameRan = false
        var nested = false
        var nestedFrame: Job? = null
        // Nothing is parked on the recomposer's clock, so what holds the re-entrant call back is the
        // frame that is running and nothing else.
        val outerFrame =
            launch(start = CoroutineStart.UNDISPATCHED) {
                clock.withFrameNanos {
                    nestedFrame =
                        launch(start = CoroutineStart.UNDISPATCHED) { clock.withFrameNanos { nested = true } }
                    clock.settleInPlace()
                    outerFrameRan = true
                }
            }
        try {
            awaitUntil("the frame the clock scheduled for itself has run") { outerFrameRan }

            assertFalse(nested, "a frame running must not start a frame inside itself")
        } finally {
            nestedFrame?.cancel()
            outerFrame.cancel()
            clock.dispose()
            recomposer.cancel()
        }
    }

    @Test
    fun aSetterThatRequestsSettlementStillUpdatesBothLabels() = runSwingTest {
        var color by mutableStateOf(Color.GREEN)
        val composition = JPanel()
        val recomposer = SwingRecomposer.create(composition)
        var mounted: DisposableHandle? = null
        try {
            mounted =
                composition.setContent(parent = recomposer.compositionContext) {
                    Panel(style = SwingStyle<ContainerStyleScope> { foreground(color) }) {
                        repeat(2) {
                            val mirror = rememberMirrorState("declared")
                            SwingNode(
                                factory = { JLabel() },
                                modifier =
                                    SwingModifier
                                        .propertyChangeListener<JLabel>("foreground") {
                                            toolTipText = "$foreground"
                                            mirror.report(toolTipText) {}
                                        }.styleable(TestLabelKind, SwingStyle),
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

            Snapshot.sendApplyNotifications()
            assertEquals(listOf(Color.RED, Color.RED), labels.map { it.foreground })
        } finally {
            mounted?.dispose()
            recomposer.dispose()
        }
    }

    @Test
    fun aReportDuringSnapshotDeliverySettlesAfterTheOtherCallback() = runSwingTest {
        val host = JPanel()
        val recomposer = SwingRecomposer.create(host)
        val fire = mutableStateOf(false)
        var caption by mutableStateOf("before")
        var captionDuringDelivery: String? = null
        var regionDuringDelivery: String? = null
        var mounted: DisposableHandle? = null
        try {
            mounted =
                host.setContent(parent = recomposer.compositionContext) {
                    SwingNode(factory = { JPanel(BorderLayout()) }) {
                        val mirror = rememberMirrorState("declared")
                        val report: Component.() -> Unit =
                            remember(mirror) {
                                {
                                    if (fire.value) mirror.report("reported") { caption = "after" }
                                }
                            }
                        val readCaption: Component.() -> Unit =
                            remember {
                                {
                                    if (fire.value) {
                                        captionDuringDelivery = (this as JLabel).text
                                        regionDuringDelivery =
                                            (parent.layout as BorderLayout).getConstraints(this) as? String
                                    }
                                }
                            }
                        SwingNode(
                            factory = { JLabel() },
                            modifier = SwingModifier then SettlementObserver(report),
                            update = { declare("declared", mirror, JLabel::getToolTipText, JLabel::setToolTipText) },
                        )
                        val region = if (caption == "before") BorderLayout.WEST else BorderLayout.SOUTH
                        VirtualSwingNode(SwingModifier.layoutConstraint(region)) {
                            Label(caption, modifier = SwingModifier then SettlementObserver(readCaption))
                        }
                    }
                }

            Snapshot.withMutableSnapshot { fire.value = true }

            assertEquals("before", captionDuringDelivery)
            assertEquals(BorderLayout.WEST, regionDuringDelivery)
            val panel = host.components.filterIsInstance<JPanel>().single()
            val label = (panel.layout as BorderLayout).getLayoutComponent(BorderLayout.SOUTH) as JLabel
            assertEquals("after", label.text)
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

private data class SettlementObserver(
    private val callback: Component.() -> Unit,
) : SwingModifier.NodeElement<Component, SettlementObserver.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): Node = Node(callback)

    override fun update(node: Node) {
        node.callback = callback
    }

    class Node(
        var callback: Component.() -> Unit,
    ) : SwingModifier.ComponentNode<Component>(),
        ObserverModifierNode {
        override fun onAttach() = onObservedReadsChanged()

        override fun onObservedReadsChanged() = observeReads { component.callback() }
    }
}
