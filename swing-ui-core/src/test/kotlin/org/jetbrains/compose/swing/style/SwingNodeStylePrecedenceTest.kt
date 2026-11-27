// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.performClick
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test

class SwingNodeStylePrecedenceTest {
    @Test
    fun emptyExplicitStyleKeepsChangedUpdateValue() = runComposeSwingTest {
        var updateColor by mutableStateOf(Color.RED)
        val emptyStyle = SwingStyle<ContainerStyleScope> {}

        setContent {
            Panel(PanelLayout.Flow()) {
                SwingNode(
                    factory = { JLabel("Styled label") },
                    modifier = SwingModifier.styleable(emptyStyle),
                    update = { set(updateColor) { background = it } },
                )
                Button("Change update color", onClick = { updateColor = Color.GREEN })
            }
        }

        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.RED) { background }

        onNodeWithText("Change update color").performClick()
        awaitIdle()
        label.assertProperty(Color.GREEN) { background }
    }

    @Test
    fun removingCallerBackgroundRevealsLatestKindDefault() = runComposeSwingTest {
        var defaultColor by mutableStateOf(Color.RED)
        var useCallerBackground by mutableStateOf(true)
        val kind =
            SwingStyleKind<ComponentStyleScope, Unit>(
                scope = { base, _ -> base },
                default = { background(defaultColor) },
            )
        val callerStyle =
            SwingStyle<ComponentStyleScope> {
                if (useCallerBackground) background(Color.BLUE)
            }

        setContent {
            Panel(PanelLayout.Flow()) {
                SwingNode(
                    factory = { JLabel("Styled label") },
                    modifier = SwingModifier.styleable(kind, callerStyle),
                )
                Button("Change default color", onClick = { defaultColor = Color.GREEN })
                Button("Remove caller background", onClick = { useCallerBackground = false })
            }
        }

        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.BLUE) { background }

        onNodeWithText("Change default color").performClick()
        awaitIdle()
        label.assertProperty(Color.BLUE) { background }

        onNodeWithText("Remove caller background").performClick()
        awaitIdle()
        label.assertProperty(Color.GREEN) { background }
    }
}
