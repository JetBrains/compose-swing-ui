// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.ExistingSwingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import javax.swing.JScrollPane

class ExistingSwingNodeStyleTest {
    @ParameterizedTest(name = "park the claim: {0}")
    @ValueSource(booleans = [false, true])
    fun aClaimRestoresItsPartsBackgroundWhenItLeavesAndStylesItWhenItReturns(park: Boolean) = runComposeSwingTest {
        var active by mutableStateOf(true)
        setContent {
            SwingNode(factory = { JScrollPane().apply { viewport.background = Color.WHITE } }) {
                if (park || active) {
                    ReusableContentHost(active = active) {
                        ExistingSwingNode(
                            claim = JScrollPane::getViewport,
                            modifier = SwingModifier.styleable { background(Color.RED) },
                        )
                    }
                }
            }
        }

        val pane = onNodeOfType<JScrollPane>()
        pane.assertProperty(Color.RED) { viewport.background }

        active = false
        awaitIdle()
        pane.assertProperty(Color.WHITE) { viewport.background }

        active = true
        awaitIdle()
        pane.assertProperty(Color.RED) { viewport.background }
    }
}
