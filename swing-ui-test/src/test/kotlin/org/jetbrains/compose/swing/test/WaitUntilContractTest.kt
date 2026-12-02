// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.jetbrains.compose.swing.components.Label
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Pins [ComposeSwingTest.waitUntil] - the harness's escape hatch for a condition that cannot be expressed
 * as an assertion after awaitIdle - and the one-shot contract of [ComposeSwingTest.setContent].
 *
 * A wait must return as soon as its condition holds and must fail readably, with a tree dump, when it
 * does not hold by the deadline, so a downstream test never hangs until its framework's timeout.
 */
class WaitUntilContractTest {
    @Test
    fun waitUntilReturnsImmediatelyForAConditionAlreadyMet() = runComposeSwingTest {
        setContent { Label(text = "settled") }

        // The condition holds on the first evaluation, so the wait consumes no frame and no deadline.
        waitUntil(timeout = WAIT_TIMEOUT) { true }
    }

    @Test
    fun waitUntilPollsUntilDeferredWorkMakesTheConditionTrue() = runComposeSwingTest {
        var arrived by mutableStateOf(false)
        setContent {
            Label(text = "host")
            if (arrived) Label(text = "arrived")
        }
        onNodeWithText("arrived").assertDoesNotExist()

        // The flip happens on a later event-dispatch turn, so the condition is false on the first
        // evaluation and the wait must keep polling - dispatching queued work between checks -
        // rather than give up after one pass.
        SwingUtilities.invokeLater { arrived = true }

        waitUntil { arrived }
        awaitIdle()
        onNodeWithText("arrived").assertExists()
    }

    @Test
    fun waitUntilDrivesTheFramesTheConditionIsGatedOn() = runComposeSwingTest {
        var start by mutableStateOf(false)
        var frameGated by mutableStateOf(false)
        setContent {
            if (start) {
                LaunchedEffect(Unit) {
                    repeat(AWAITED_FRAMES) { withFrameNanos { } }
                    frameGated = true
                }
            }
            Label(text = "host")
        }

        // The condition becomes true only after an effect has consumed several frames. Frames are
        // produced under test control, so the wait itself must drive them; a wait that only polled
        // would never see the condition met.
        start = true
        waitUntil { frameGated }
    }

    @Test
    fun waitUntilWithAnInfiniteTimeoutDrivesTheFrameThatMeetsTheCondition() = runComposeSwingTest {
        var ready by mutableStateOf(false)
        mainClock.autoAdvance = false
        setContent {
            Label(text = if (ready) "ready" else "waiting")
            LaunchedEffect(Unit) {
                withFrameNanos { ready = true }
            }
        }
        assertFalse(ready)

        mainClock.autoAdvance = true
        waitUntil(timeout = Duration.INFINITE) { ready }

        onNodeWithText("ready").assertExists()
    }

    @Test
    fun anUnmetInfiniteWaitFailsAtTheRunnerTimeout() {
        val runnerTimeout = 1.seconds
        var polling = false
        val failure =
            assertFailsWith<AssertionError> {
                runComposeSwingTest(timeout = runnerTimeout) {
                    mainClock.autoAdvance = false
                    val fallbackDeadline = TimeSource.Monotonic.markNow() + 5.seconds
                    waitUntil(timeout = Duration.INFINITE) {
                        polling = true
                        fallbackDeadline.hasPassedNow()
                    }
                    polling = false
                }
            }

        assertTrue(failure.message.orEmpty().startsWith("After waiting for $runnerTimeout,"))
        assertTrue(polling, "The runner must time out while waitUntil is still polling")
    }

    @Test
    fun waitUntilDeliversEveryFrameWhileTheEffectYieldsBetweenFrames() = runComposeSwingTest {
        var consumed = 0
        mainClock.autoAdvance = false
        setContent {
            Label(text = "host")
            LaunchedEffect(Unit) {
                repeat(AWAITED_FRAMES) {
                    withFrameNanos { consumed++ }
                    yield()
                    yield()
                }
            }
        }

        val start = mainClock.currentTime
        mainClock.autoAdvance = true
        waitUntil { consumed == AWAITED_FRAMES }

        assertEquals(mainClock.frameDuration * AWAITED_FRAMES, mainClock.currentTime - start)
    }

    @Test
    fun waitUntilObservesASatisfiedConditionWhileEventsKeepArriving() = runComposeSwingTest {
        withBusyEventQueue { deliveries ->
            waitUntil { deliveries() > 1 }
        }
    }

    @Test
    fun waitUntilTimesOutWhileEventsKeepArriving() = runComposeSwingTest {
        withBusyEventQueue { deliveries ->
            assertFailsWith<ComposeTimeoutException> {
                waitUntil(timeout = WAIT_TIMEOUT) { false }
            }
            assertTrue(deliveries() > 0)
        }
    }

    @Test
    fun anUnmetWaitFailsAtItsDeadlineWithATreeDump() = runComposeSwingTest {
        setContent { Label(text = "never-changes") }

        val failure =
            assertFailsWith<ComposeTimeoutException> {
                waitUntil(timeout = WAIT_TIMEOUT) { false }
            }
        val message = failure.message.orEmpty()
        assertTrue(
            message.contains("Condition still not met"),
            "the failure should say the condition was never met: $message",
        )
        assertTrue(
            message.contains(WAIT_TIMEOUT.toString()),
            "the failure should report the deadline it ran to: $message",
        )
        assertTrue(
            message.contains("never-changes"),
            "the failure should carry a dump of the tree it waited on: $message",
        )
    }

    @Test
    fun waitUntilSendsNoFrameOfItsOwnWhileAutoAdvanceIsOff() = runComposeSwingTest {
        var framesConsumed = 0
        var arrived = false
        mainClock.autoAdvance = false
        setContent {
            LaunchedEffect(Unit) {
                while (true) {
                    withFrameNanos { }
                    framesConsumed++
                }
            }
            Label(text = "host")
        }
        val timeAfterSetContent = mainClock.currentTime

        // The condition is met by dispatched event-dispatch-thread work alone, which the wait must
        // still drive while the test owns the frames.
        SwingUtilities.invokeLater { arrived = true }
        waitUntil(timeout = WAIT_TIMEOUT) { arrived }

        assertEquals(
            timeAfterSetContent,
            mainClock.currentTime,
            "waitUntil must not send a frame of its own while autoAdvance is off, so currentTime must " +
                "stay exactly where the initial wait left it",
        )
        assertEquals(
            0,
            framesConsumed,
            "waitUntil must leave an effect parked on a frame where it is while autoAdvance is off",
        )
    }

    @Test
    fun setContentMayOnlyBeCalledOnce() = runComposeSwingTest {
        setContent { Label(text = "first") }

        // A second setContent call would leave two compositions writing the same root, so it is rejected.
        assertFailsWith<IllegalStateException> { setContent { Label(text = "second") } }
        onNodeWithText("first").assertExists()
        onNodeWithText("second").assertDoesNotExist()
    }

    private suspend fun ComposeSwingTest.withBusyEventQueue(test: suspend (() -> Int) -> Unit): Unit = coroutineScope {
        setContent { Label(text = "host") }
        mainClock.autoAdvance = false
        var deliveries = 0
        val work =
            launch {
                while (isActive) {
                    deliveries++
                    yield()
                }
            }

        try {
            test { deliveries }
        } finally {
            work.cancel()
        }
    }

    private companion object {
        // Short enough to keep the suite quick while still exercising the wall-clock deadline.
        val WAIT_TIMEOUT = 100.milliseconds

        // More frames than a single wait pass produces, so the wait must keep driving them.
        const val AWAITED_FRAMES: Int = 3
    }
}
