// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class FailedNestedStylePublicationTest {
    @Test
    fun theNextSuccessfulRefreshDoesNotPublishAnAbandonedNestedStyle() = runComposeSwingTest {
        var phase by mutableIntStateOf(0)
        var resolvedPhase = 0
        val providedPhase = LocalPhase providesComputed { phase }
        val failure = IllegalStateException("The style block failed after providing its nested style")
        setContent {
            CompositionLocalProvider(providedPhase) {
                Panel(
                    style = {
                        resolvedPhase = LocalPhase.currentValue
                        if (resolvedPhase == 1) {
                            provideNestedStyle(AllComponents) { enabled(false) }
                            throw failure
                        }
                    },
                ) {
                    Label("child")
                }
            }
        }
        onNodeWithText("child").assertProperty(true) { isEnabled }

        assertSame(
            failure,
            assertFailsWith<IllegalStateException> {
                Snapshot.withMutableSnapshot { phase = 1 }
                awaitIdle()
            },
        )
        assertEquals(1, resolvedPhase)
        onNodeWithText("child").assertProperty(true, "the failed refresh publishes nothing") { isEnabled }

        Snapshot.withMutableSnapshot { phase = 2 }
        awaitIdle()

        assertEquals(2, resolvedPhase)
        onNodeWithText("child").assertProperty(true) {
            isEnabled
        }
    }

    private companion object {
        val LocalPhase = compositionLocalOf { 0 }
    }
}
