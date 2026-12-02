// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.menu.MenuItem
import org.jetbrains.compose.swing.composeMenu
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.TestButtonKind
import org.jetbrains.compose.swing.style.opaque
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.underMetal
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Insets
import java.awt.event.KeyEvent
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JMenuItem
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.plaf.nimbus.NimbusLookAndFeel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ButtonAndTextAppearanceStyleTest {
    @Test
    fun paintingFlagsReachAButtonTogether() = runComposeSwingTest {
        setContent {
            Button("Save", onClick = {}, style = {
                borderPainted(false)
                focusPainted(false)
                contentAreaFilled(false)
            })
        }
        onNodeOfType<JButton>().apply {
            assertProperty(false) { isBorderPainted }
            assertProperty(false) { isFocusPainted }
            assertProperty(false) { isContentAreaFilled }
        }
    }

    @Test
    fun opaqueDeclarationSurvivesFillChange() = runComposeSwingTest {
        underMetal {
            var filled by mutableStateOf(true)
            setContent {
                Button(
                    "Save",
                    onClick = { },
                    style = {
                        contentAreaFilled(filled)
                        opaque(true)
                    },
                )
            }

            onNodeOfType<JButton>().assertProperty(true, "the declared flag is what the button carries") { isOpaque }

            filled = false
            awaitIdle()
            onNodeOfType<JButton>().assertProperty(
                false,
                "the look and feel's write on the new fill is the latest write, and no slot writes the flag again",
            ) { isOpaque }
        }
    }

    @Test
    fun droppingOpacityFollowsTheKeptFillOnAnOpaqueByDefaultButton() = runComposeSwingTest {
        underMetal {
            var declaredOpaque by mutableStateOf(true)
            setContent {
                Button(
                    "Save",
                    onClick = {},
                    style = {
                        contentAreaFilled(false)
                        if (declaredOpaque) opaque(true)
                    },
                )
            }
            onNodeOfType<JButton>().assertProperty(true, "the declared flag is what the button carries") { isOpaque }

            declaredOpaque = false
            awaitIdle()
            onNodeOfType<JButton>().assertProperty(
                false,
                "the removed flag follows the kept fill, not the look and feel's default",
            ) { isOpaque }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun removedOpacityRestoresTheFlagUnderKeptFill(explicitOriginal: Boolean) = runComposeSwingTest {
        underMetal {
            var filled by mutableStateOf(true)
            var declaredOpaque by mutableStateOf(false)
            setContent {
                SwingNode(
                    factory = { JButton("Save").apply { if (explicitOriginal) isOpaque = false } },
                    modifier =
                        SwingModifier.styleable(TestButtonKind) {
                            if (!filled) contentAreaFilled(false)
                            if (declaredOpaque) opaque(true)
                        },
                )
            }

            val button = onNodeOfType<JButton>()
            button.assertProperty(true) { isContentAreaFilled }
            button.assertProperty(!explicitOriginal) { isOpaque }

            filled = false
            declaredOpaque = true
            awaitIdle()
            button.assertProperty(false) { isContentAreaFilled }
            button.assertProperty(true) { isOpaque }

            filled = true
            declaredOpaque = false
            awaitIdle()
            button.assertProperty(true) { isContentAreaFilled }
            button.assertProperty(
                !explicitOriginal,
                "an explicit flag is restored; one that followed the fill follows the kept fill",
            ) { isOpaque }
        }
    }

    @Test
    fun removedFillLetsTheLookAndFeelRederiveOpacity() = runComposeSwingTest {
        underMetal {
            var declared by mutableStateOf(true)
            setContent {
                SwingNode(
                    factory = { JButton("Save").apply { isOpaque = false } },
                    modifier = SwingModifier.styleable(TestButtonKind) { if (declared) contentAreaFilled(false) },
                )
            }

            onNodeOfType<JButton>().apply {
                assertProperty(false, "the declared fill is what the button carries") { isContentAreaFilled }
                assertProperty(false, "the button is left at the flag it carried") { isOpaque }
            }

            declared = false
            awaitIdle()

            onNodeOfType<JButton>().apply {
                assertProperty(true, "dropping the fill restores the one the button had") { isContentAreaFilled }
                assertProperty(true, "the look and feel derives the flag again once the fill is back") { isOpaque }
            }
        }
    }

    @Test
    fun mnemonicAndMarginRestoreIndependently() = runComposeSwingTest {
        var declared by mutableStateOf(false)
        val declaredMargin = Insets(9, 9, 9, 9)
        setContent {
            Button(
                "Save",
                onClick = { },
                style = {
                    if (declared) {
                        mnemonic('S')
                        margin(declaredMargin)
                    }
                },
            )
        }

        var carried: Insets? = null
        onNodeOfType<JButton>().assertProperty(true) {
            carried = margin
            true
        }

        declared = true
        awaitIdle()
        onNodeOfType<JButton>().apply {
            assertProperty(KeyEvent.VK_S, "the declared mnemonic is what the button carries") { mnemonic }
            assertProperty(declaredMargin, "the declared margin is what the button carries") { margin }
        }

        declared = false
        awaitIdle()

        onNodeOfType<JButton>().apply {
            assertProperty(0, "dropping the mnemonic leaves the button without one") { mnemonic }
            assertProperty(carried, "and dropping the margin puts back the one it came with") { margin }
        }
    }

    @Test
    fun staggeredFillAndOpacityRemovalLetsTheLookAndFeelRederiveOpacity() = runComposeSwingTest {
        underMetal {
            var flag by mutableStateOf(false)
            var fill by mutableStateOf(false)
            setContent {
                SwingNode(
                    factory = { JButton("Save").apply { isOpaque = false } },
                    modifier =
                        SwingModifier.styleable(TestButtonKind) {
                            if (fill) contentAreaFilled(false)
                            if (flag) opaque(true)
                        },
                )
            }

            onNodeOfType<JButton>().apply {
                assertProperty(true, "the button starts filled") { isContentAreaFilled }
                assertProperty(false, "and transparent, which is not the flag the fill implies") { isOpaque }
            }
            flag = true
            awaitIdle()
            fill = true
            awaitIdle()
            flag = false
            awaitIdle()
            onNodeOfType<JButton>().assertProperty(
                false,
                "the withdrawn opaque(true) no longer holds the flag while the declared fill is false",
            ) { isOpaque }
            fill = false
            awaitIdle()

            onNodeOfType<JButton>().apply {
                assertProperty(true, "dropping the fill restores the one the button had") { isContentAreaFilled }
                assertProperty(true, "the look and feel derives the flag again once the fill is back") { isOpaque }
            }
        }
    }

    @Test
    fun fillAndOpacityRemovedTogetherRestoreOriginal() = runComposeSwingTest {
        underMetal {
            var declared by mutableStateOf(false)
            setContent {
                Button(
                    "Save",
                    onClick = {},
                    style = {
                        if (declared) {
                            contentAreaFilled(false)
                            opaque(true)
                        }
                    },
                )
            }

            var original = false
            onNodeOfType<JButton>().assertProperty(true) {
                original = isOpaque
                true
            }

            declared = true
            awaitIdle()
            declared = false
            awaitIdle()

            onNodeOfType<JButton>().assertProperty(
                original,
                "removing both restores the flag the button was built with",
            ) { isOpaque }
        }
    }

    @Test
    fun removedMenuOpacityRestoresOriginal() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        val popup =
            composeMenu {
                MenuItem(
                    "Open",
                    onClick = { },
                    style = {
                        if (declared) opaque(false)
                        contentAreaFilled(false)
                    },
                )
            }
        val item = popup.getComponent(0) as JMenuItem
        assertFalse(item.isOpaque, "the declared flag is what the menu item carries")

        declared = false
        awaitIdle()
        assertEquals(
            JMenuItem("Open").isOpaque,
            item.isOpaque,
            "dropping the flag leaves the menu item where one carrying no declaration stands",
        )
    }

    @Test
    fun unchangedBorderPaintingFollowsLookAndFeel() = runComposeSwingTest {
        underMetal {
            val popup = composeMenu { MenuItem("Open", onClick = { }, style = { borderPainted(true) }) }
            val item = popup.getComponent(0) as JMenuItem
            assertTrue(item.isBorderPainted, "the declared painting is what the item shows")
            withLookAndFeelDefaults("MenuItem.borderPainted" to false) {
                SwingUtilities.updateComponentTreeUI(popup)
            }

            assertFalse(item.isBorderPainted, "the item follows the look and feel's answer")
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun lookAndFeelChangesOnlyUnwrittenValues(fill: Boolean) = runComposeSwingTest {
        underMetal {
            setContent {
                Button("Save", onClick = {}, style = {
                    if (fill) contentAreaFilled(true) else iconTextGap(4)
                })
                CheckBox("Wrap", checked = false, onCheckedChange = {}, style = {
                    if (fill) contentAreaFilled(false) else iconTextGap(11)
                })
            }
            onNodeOfType<JButton>().assertProperty(if (fill) true else 4) {
                if (fill) isContentAreaFilled else iconTextGap
            }
            onNodeOfType<JCheckBox>().assertProperty(if (fill) false else 11) {
                if (fill) isContentAreaFilled else iconTextGap
            }
            val defaults =
                if (fill) {
                    arrayOf("Button.contentAreaFilled" to false)
                } else {
                    arrayOf("Button.iconTextGap" to 13, "CheckBox.iconTextGap" to 13)
                }
            withLookAndFeelDefaults(*defaults) {
                UIManager.setLookAndFeel(NimbusLookAndFeel())
                SwingUtilities.updateComponentTreeUI(root)
            }
            onNodeOfType<JButton>().assertProperty(if (fill) false else 13) {
                if (fill) isContentAreaFilled else iconTextGap
            }
            onNodeOfType<JCheckBox>().assertProperty(if (fill) false else 11) {
                if (fill) isContentAreaFilled else iconTextGap
            }
        }
    }

    // UIManager overrides survive a look-and-feel change; remove them after observing the installed values.
    private inline fun <R> withLookAndFeelDefaults(
        vararg defaults: Pair<String, Any>,
        body: () -> R,
    ): R {
        defaults.forEach { (key, value) -> UIManager.put(key, value) }
        try {
            return body()
        } finally {
            defaults.forEach { (key, _) -> UIManager.put(key, null) }
        }
    }
}
