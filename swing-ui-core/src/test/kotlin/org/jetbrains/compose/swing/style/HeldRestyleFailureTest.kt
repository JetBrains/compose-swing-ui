// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class HeldRestyleFailureTest {
    @Test
    fun aFailingRestyleIsReportedAndTheNextLabelStillRestyles() = runComposeSwingTest {
        var publishing by mutableStateOf(false)
        val failure = IllegalStateException("The first label's style failed")
        val firstStyle = NestedStyleKey<LabelStyleScope>("First label")
        val secondStyle = NestedStyleKey<LabelStyleScope>("Second label")
        setContent {
            Panel(
                style = {
                    if (publishing) {
                        provideNestedStyle(firstStyle) { throw failure }
                        provideNestedStyle(secondStyle) { background(Color.GREEN) }
                    }
                },
            ) {
                Label("first", style = { applyNestedStyle(firstStyle) })
                Label(
                    "second",
                    style = {
                        background(Color.BLUE)
                        applyNestedStyle(secondStyle)
                    },
                )
            }
        }
        val second = onNodeWithText("second")
        second.assertProperty(Color.BLUE) { background }

        val reported =
            assertFailsWith<IllegalStateException> {
                Snapshot.withMutableSnapshot { publishing = true }
            }

        assertSame(failure, reported)
        second.assertProperty(Color.GREEN) { background }
    }
}
