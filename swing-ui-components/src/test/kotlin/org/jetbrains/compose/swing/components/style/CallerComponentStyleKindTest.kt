// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.button.ButtonKind
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.text.EditorPane
import org.jetbrains.compose.swing.components.text.EditorPaneKind
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.foreground
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JButton
import javax.swing.JEditorPane
import kotlin.test.Test

class CallerComponentStyleKindTest {
    @Test
    fun callerButtonWithButtonKindMatchesLibraryButtonIncludingThemeAndRestore() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        val style =
            SwingStyle<ButtonStyleScope> {
                if (styled) {
                    contentAreaFilled(false)
                    borderPainted(false)
                    focusPainted(false)
                }
            }
        setContent {
            Panel(
                style = {
                    provideNestedStyle(Buttons) {
                        foreground(Color.BLUE)
                        rolloverEnabled(false)
                    }
                },
            ) {
                Button("Library", onClick = {}, style = style)
                SwingNode(
                    factory = { JButton("Caller") },
                    modifier = SwingModifier.styleable(ButtonKind, style),
                )
            }
        }

        val buttons = onAllNodesOfType<JButton>()
        val libraryButton = buttons[0]
        val callerButton = buttons[1]

        for (button in listOf(libraryButton, callerButton)) {
            button.assertProperty(false) { isContentAreaFilled }
            button.assertProperty(false) { isBorderPainted }
            button.assertProperty(false) { isFocusPainted }
            button.assertProperty(false) { isRolloverEnabled }
            button.assertProperty(Color.BLUE) { foreground }
        }

        styled = false
        awaitIdle()

        val defaultButton = JButton()
        libraryButton.assertProperty(defaultButton.isContentAreaFilled) { isContentAreaFilled }
        callerButton.assertProperty(defaultButton.isContentAreaFilled) { isContentAreaFilled }
        libraryButton.assertProperty(defaultButton.isBorderPainted) { isBorderPainted }
        callerButton.assertProperty(defaultButton.isBorderPainted) { isBorderPainted }
        libraryButton.assertProperty(defaultButton.isFocusPainted) { isFocusPainted }
        callerButton.assertProperty(defaultButton.isFocusPainted) { isFocusPainted }
        callerButton.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun callerEditorPaneWithEditorPaneKindTakesThemeAndTextStyles() = runComposeSwingTest {
        setContent {
            Panel(
                style = {
                    provideNestedStyle(EditorPanes) {
                        caretColor(Color.RED)
                    }
                },
            ) {
                EditorPane(markup = "lib", onLinkActivate = {})
                SwingNode(
                    factory = { JEditorPane() },
                    modifier =
                        SwingModifier.styleable(EditorPaneKind) {
                            selectionColor(Color.GREEN)
                        },
                )
            }
        }

        val panes = onAllNodesOfType<JEditorPane>()
        panes[0].assertProperty(Color.RED) { caretColor }
        panes[1].assertProperty(Color.RED) { caretColor }
        panes[1].assertProperty(Color.GREEN) { selectionColor }
    }
}
