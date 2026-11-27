// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.animation.core

import androidx.compose.runtime.BroadcastFrameClock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.jetbrains.compose.swing.core.InfiniteAnimationPolicy

/**
 * What [withInfiniteAnimationFrameNanos] does with the [InfiniteAnimationPolicy] its context
 * carries.
 */
class InfiniteAnimationPolicyTest {
    private class RecordingPolicy(private val cancel: Boolean = false) : InfiniteAnimationPolicy {
        var operations = 0
            private set

        override suspend fun <R> onInfiniteOperation(block: suspend () -> R): R {
            operations++
            if (cancel) throw CancellationException("no infinite animations here")
            return block()
        }
    }

    @Test
    fun frameWaitPassesThroughThePolicy() = runTest {
        val clock = BroadcastFrameClock()
        val policy = RecordingPolicy()

        val frame = async(clock + policy) { withInfiniteAnimationFrameNanos { it } }
        yield()
        clock.sendFrame(1_000L)

        assertEquals(1_000L, frame.await())
        assertEquals(1, policy.operations)
    }

    @Test
    fun aCancellingPolicyEndsTheWait() = runTest {
        val clock = BroadcastFrameClock()
        val policy = RecordingPolicy(cancel = true)

        val frame = async(clock + policy) { withInfiniteAnimationFrameNanos { it } }
        yield()

        assertFailsWith<CancellationException> { frame.await() }
        assertEquals(1, policy.operations)
        assertTrue(!clock.hasAwaiters, "the cancelled wait must leave no awaiter on the clock")
    }

    @Test
    fun withoutAPolicyTheWaitGoesStraightToTheClock() = runTest {
        val clock = BroadcastFrameClock()

        val frame = async(clock) { withInfiniteAnimationFrameMillis { it } }
        yield()
        clock.sendFrame(5_000_000L)

        assertEquals(5L, frame.await())
    }
}
