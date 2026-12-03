// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

/**
 * A style local withdraws in the event that removes it: descendants read the next provider's value at once, while only
 * the provider's own property finishes its exit. The probe's properties are no Swing properties, so a descendant can
 * only get the value from the providers.
 */
class StyleAnimationLocalWithdrawalTest {
    @Test
    fun aStandingDescendantReadsTheOuterProvidersValueAsSoonAsTheInnerLocalIsWithdrawn() = runComposeSwingTest {
        var accented by mutableStateOf(true)
        setContent {
            ProbeContainer("outer", style = { InheritedFirst.provide("outer") }) {
                ProbeContainer(
                    "inner",
                    style = {
                        if (accented) {
                            animate(tween(RAMP_MILLIS, easing = LinearEasing)) { InheritedFirst.provide("inner") }
                        }
                    },
                ) {
                    ProbeLeaf("leaf", kind = PlainProbe)
                }
            }
        }
        onProbe("leaf").assertProperty("inner") { first }
        mainClock.autoAdvance = false
        accented = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        onProbe("inner").assertProperty("inner", "the provider's own property is still exiting") { first }
        onProbe("leaf").assertProperty("outer", "the descendant reads the next provider at once") { first }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        onProbe("leaf").assertProperty("outer") { first }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        onProbe("inner").assertProperty("outer", "the exit ends at the value below") { first }
        onProbe("leaf").assertProperty("outer") { first }
    }

    @Test
    fun aNewDescendantReadsTheOuterProvidersValueWhileTheInnerLocalExits() = runComposeSwingTest {
        var accented by mutableStateOf(true)
        var child by mutableStateOf(false)
        setContent {
            ProbeContainer("outer", style = { InheritedFirst.provide("outer") }) {
                ProbeContainer(
                    "inner",
                    style = {
                        if (accented) {
                            animate(tween(RAMP_MILLIS, easing = LinearEasing)) { InheritedFirst.provide("inner") }
                        }
                    },
                ) {
                    if (child) ProbeLeaf("leaf", kind = PlainProbe)
                }
            }
        }
        mainClock.autoAdvance = false
        accented = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        onProbe("inner").assertProperty("inner", "the provider's own property is still exiting") { first }
        child = true
        awaitIdle()
        mainClock.advanceTimeByFrame()
        onProbe("leaf").assertProperty("outer", "a descendant attached mid-exit reads the next provider") { first }
    }
}
