// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.Spring
import org.jetbrains.compose.swing.animation.core.spring
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.style.iconTextGap
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** A retarget restarts the progress from the shown value with the velocity the previous progress had. */
class StyleAnimationVelocityTest {
    @Test
    fun aRetargetMidFlightKeepsMovingFurtherThanARestFromTheShownValue() {
        val middle = 1000
        val end = 2000
        val shown = IntArray(1)
        val carried = retargetedMovement(0, middle, end, shown)
        val rest = retargetedMovement(shown[0], shown[0], end, IntArray(1))
        assertTrue(shown[0] in 1 until middle, "the first animation is mid-flight at ${shown[0]}")
        assertTrue(rest > 0, "the rest start moves toward the new target: $rest")
        assertTrue(carried > rest, "the carried velocity moves further than a rest start: $carried vs $rest")
    }

    /**
     * Starts at [from] with a target of [first], retargets to [last] after the animation has run for
     * 200 milliseconds (when it has already started), stores the value shown just before the retarget in
     * [shownBeforeRetarget] and returns how far the value moved in the frames after the retarget.
     */
    private fun retargetedMovement(
        from: Int,
        first: Int,
        last: Int,
        shownBeforeRetarget: IntArray,
    ): Int {
        var movement = 0
        runComposeSwingTest {
            val spec = spring<Float>(dampingRatio = 1f, stiffness = Spring.StiffnessLow)
            var gap by mutableStateOf(from)
            setContent {
                Label(
                    "label",
                    style = { animate(spec) { iconTextGap(gap) } },
                )
            }
            awaitIdle()
            mainClock.autoAdvance = false
            gap = first
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(200.milliseconds)
            val label = onNodeOfType<JLabel>().fetch()
            shownBeforeRetarget[0] = label.iconTextGap
            gap = last
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(32.milliseconds)
            movement = label.iconTextGap - shownBeforeRetarget[0]
        }
        return movement
    }
}
