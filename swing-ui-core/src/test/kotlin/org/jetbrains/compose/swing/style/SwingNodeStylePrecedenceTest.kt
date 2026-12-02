// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.performClick
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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

    @Test
    fun styleOverridesCoreBackgroundUntilRemoved() = runComposeSwingTest {
        var coreOn by mutableStateOf(false)
        var styleOn by mutableStateOf(false)
        var coreColor by mutableStateOf(Color.RED, referentialEqualityPolicy())
        var styleColor by mutableStateOf(Color.BLUE, referentialEqualityPolicy())
        setContent {
            SwingNode(factory = { JPanel().apply { background = Color.GREEN } }) {
                SwingNode(
                    factory = { CountingPanel().apply { background = null } },
                    modifier =
                        if (styleOn) {
                            (
                                if (coreOn) {
                                    SwingModifier.property(ComponentProperties.background, coreColor)
                                } else {
                                    SwingModifier
                                }
                            ).styleable { background(styleColor) }
                        } else {
                            if (coreOn) {
                                SwingModifier.property(ComponentProperties.background, coreColor)
                            } else {
                                SwingModifier
                            }
                        },
                )
            }
        }
        val panel = onNodeOfType<CountingPanel>()
        val mountedPanel = panel.fetch()
        assertFalse(mountedPanel.isBackgroundSet)
        assertEquals(Color.GREEN, mountedPanel.background)

        coreOn = true
        styleOn = true
        awaitIdle()
        assertEquals(Color.BLUE, mountedPanel.background)

        val writes = mountedPanel.backgroundWrites
        coreColor = Color(Color.RED.rgb)
        styleColor = Color(Color.BLUE.rgb)
        awaitIdle()
        assertEquals(writes, mountedPanel.backgroundWrites)
        assertEquals(Color.BLUE, mountedPanel.background)

        styleOn = false
        awaitIdle()
        assertEquals(Color.RED, mountedPanel.background)

        coreOn = false
        awaitIdle()
        assertFalse(mountedPanel.isBackgroundSet)
        mountedPanel.parent.background = Color.YELLOW
        assertEquals(Color.YELLOW, mountedPanel.background)
    }

    private class CountingPanel : JPanel() {
        var backgroundWrites = 0
            private set

        override fun setBackground(color: Color?) {
            backgroundWrites++
            super.setBackground(color)
        }
    }
}
