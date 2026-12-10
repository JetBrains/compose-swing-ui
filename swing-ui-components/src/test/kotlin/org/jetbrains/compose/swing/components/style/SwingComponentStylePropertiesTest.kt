// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.style.accessibleDescription
import org.jetbrains.compose.swing.style.accessibleName
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.emptyBorder
import org.jetbrains.compose.swing.style.toolTip
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.underMetal
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.plaf.BorderUIResource
import javax.swing.plaf.metal.DefaultMetalTheme
import javax.swing.plaf.metal.MetalLookAndFeel
import javax.swing.plaf.metal.OceanTheme
import kotlin.test.Test

/** The accessible properties a style drops while the widget answers with a value of its own. */
class SwingComponentStylePropertiesTest {
    @Test
    fun droppingTheAccessibleNameLetsTheButtonAnswerWithItsOwnText() = runComposeSwingTest {
        var named by mutableStateOf(true)
        var text by mutableStateOf("Save")
        setContent {
            Button(
                text,
                onClick = { },
                style = { if (named) accessibleName("Persist the document") },
            )
        }
        onNodeOfType<JButton>().assertProperty(
            "Persist the document",
            "the accessible name should apply while the modifier is present",
        ) { accessibleContext.accessibleName }

        // A button answers with its text while it holds no name of its own, so a name pinned on removal
        // would go on being announced after the text moved on.
        named = false
        text = "Store"
        awaitIdle()
        onNodeOfType<JButton>().assertProperty(
            "Store",
            "removing the modifier should hand the name back to the button's own text",
        ) { accessibleContext.accessibleName }
    }

    @Test
    fun droppingTheAccessibleDescriptionLetsTheFieldAnswerWithItsTooltip() = runComposeSwingTest {
        var described by mutableStateOf(true)
        var tip by mutableStateOf("Where you live")
        setContent {
            TextField(
                rememberDocumentState(""),
                style = {
                    toolTip(tip)
                    if (described) accessibleDescription("The address to deliver to")
                },
            )
        }
        onNodeOfType<JTextField>().assertProperty(
            "The address to deliver to",
            "the accessible description should apply while the modifier is present",
        ) { accessibleContext.accessibleDescription }

        described = false
        tip = "Where you work"
        awaitIdle()
        onNodeOfType<JTextField>().assertProperty(
            "Where you work",
            "removing the modifier should hand the description back to the field's own tooltip",
        ) { accessibleContext.accessibleDescription }
    }

    @Test
    fun aValidationBorderStandsUntilTheBorderStyleChanges() = runComposeSwingTest {
        var padding by mutableStateOf(4)
        setContent { TextField(rememberDocumentState(""), style = { emptyBorder(padding) }) }
        val field = onNodeOfType<JTextField>()
        val validationBorder = BorderFactory.createLineBorder(Color.RED)
        val rawField = JTextField()
        rawField.border = BorderFactory.createEmptyBorder(4, 4, 4, 4)
        rawField.border = validationBorder

        field.fetch().border = validationBorder
        awaitIdle()

        field.assertProperty(true) { border === rawField.border }

        padding = 6
        awaitIdle()

        field.assertProperty(Insets(6, 6, 6, 6)) { border.getBorderInsets(this) }
    }

    @Test
    fun aLookAndFeelUpdateInstallsItsBorderWithoutReplayingTheTooltip() = runComposeSwingTest {
        underMetal {
            setContent {
                TextField(
                    rememberDocumentState(""),
                    style = {
                        border(null)
                        toolTip("declared")
                    },
                )
            }
            val field = onNodeOfType<JTextField>()
            field.assertProperty(null, "the declared border should remove the border") { border }
            field.fetch().toolTipText = "host"

            SwingUtilities.updateComponentTreeUI(root)
            awaitIdle()

            field.assertProperty(UIManager.getBorder("TextField.border")) { border }
            field.assertProperty("host") { toolTipText }
        }
    }

    @Test
    fun aMetalThemeChangeInstallsItsBorderWithTheSameButtonDelegate() = runComposeSwingTest {
        underMetal {
            val originalTheme = MetalLookAndFeel.getCurrentTheme()
            try {
                MetalLookAndFeel.setCurrentTheme(DefaultMetalTheme())
                UIManager.setLookAndFeel(MetalLookAndFeel())
                setContent { Button("Save", onClick = {}, style = { border(null) }) }
                val button = onNodeOfType<JButton>()
                val delegate = JButton().ui
                button.assertProperty(true, "Metal should share the stock button delegate") { ui === delegate }
                button.assertProperty(null, "the declared border should remove the border") { border }

                MetalLookAndFeel.setCurrentTheme(OceanTheme())
                UIManager.setLookAndFeel(MetalLookAndFeel())
                SwingUtilities.updateComponentTreeUI(root)
                awaitIdle()

                button.assertProperty(true, "Metal should reuse the button delegate") { ui === delegate }
                button.assertProperty(UIManager.getBorder("Button.border")) { border }
            } finally {
                MetalLookAndFeel.setCurrentTheme(originalTheme)
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aLookAndFeelUpdateRespectsBorderOwnership(lookAndFeelOwned: Boolean) = runComposeSwingTest {
        underMetal {
            val empty = BorderFactory.createEmptyBorder(3, 3, 3, 3)
            val declared = if (lookAndFeelOwned) BorderUIResource(empty) else empty
            setContent { TextField(rememberDocumentState(""), style = { border(declared) }) }
            val field = onNodeOfType<JTextField>()
            field.assertProperty(declared) { border }

            SwingUtilities.updateComponentTreeUI(root)
            awaitIdle()

            val expected = if (lookAndFeelOwned) UIManager.getBorder("TextField.border") else declared
            field.assertProperty(expected) { border }
        }
    }
}
