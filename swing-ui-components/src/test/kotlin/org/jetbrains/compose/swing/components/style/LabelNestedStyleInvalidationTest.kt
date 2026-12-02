// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.clearMocks
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.SwingConstants
import kotlin.test.Test

class LabelNestedStyleInvalidationTest {
    @Test
    fun addingALabelStyleBesideAnExistingButtonStyleUpdatesTheLabel() = runComposeSwingTest {
        var providesLabels by mutableStateOf(false)
        setContent {
            Panel(style = {
                provideNestedStyle(Buttons) { horizontalAlignment(SwingConstants.LEFT) }
                if (providesLabels) {
                    provideNestedStyle(Labels) { horizontalAlignment(SwingConstants.RIGHT) }
                }
            }) {
                Label("label")
                Button("button", onClick = {})
            }
        }
        val label = onNodeOfType<JLabel>()
        val button = onNodeOfType<JButton>()
        label.assertProperty(SwingConstants.LEADING) { horizontalAlignment }
        button.assertProperty(SwingConstants.LEFT) { horizontalAlignment }

        providesLabels = true
        awaitIdle()

        label.assertProperty(SwingConstants.RIGHT) { horizontalAlignment }
        button.assertProperty(SwingConstants.LEFT) { horizontalAlignment }
    }

    @Test
    fun changingTheNestedButtonStyleDoesNotRunTheLabelsOwnStyleAgain() = runComposeSwingTest {
        var alignRight by mutableStateOf(false)
        val labelStyleRun = mockk<Runnable>(relaxUnitFun = true)
        setContent {
            Panel(style = {
                val alignment = if (alignRight) SwingConstants.RIGHT else SwingConstants.LEFT
                provideNestedStyle(Buttons) { horizontalAlignment(alignment) }
            }) {
                Label("label", style = { labelStyleRun.run() })
                Button("button", onClick = {})
            }
        }
        val button = onNodeOfType<JButton>()
        button.assertProperty(SwingConstants.LEFT) { horizontalAlignment }
        verify(atLeast = 1) { labelStyleRun.run() }
        clearMocks(labelStyleRun, answers = false)

        alignRight = true
        awaitIdle()

        button.assertProperty(SwingConstants.RIGHT) { horizontalAlignment }
        verify(exactly = 0) { labelStyleRun.run() }
    }
}
