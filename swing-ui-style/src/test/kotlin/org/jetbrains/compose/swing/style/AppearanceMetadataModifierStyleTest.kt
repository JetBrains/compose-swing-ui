// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.border.Border
import javax.swing.border.EmptyBorder
import javax.swing.border.LineBorder
import javax.swing.plaf.LabelUI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * Behavioral coverage for the font, border, cursor, focusable and preferredSize style setters. Each test
 * asserts the applied Swing property AND its restoration to the prior default once the declaration leaves -
 * the round-trip contract every property declaration promises.
 */
class AppearanceMetadataModifierStyleTest {
    @Test
    fun fontStyleAppliesAndRestoresOnRemoval() = runComposeSwingTest {
        val custom = Font("Monospaced", Font.BOLD, 22)
        var styled by mutableStateOf(true)
        setContent {
            Label("untouched")
            Label("styled", style = { if (styled) font(custom) })
        }
        val styledLabel = onNodeWithText("styled")
        val default = onNodeWithText("untouched").fetch<JLabel>().font
        styledLabel.assertProperty(custom, "the custom font should apply while present") { font }

        styled = false
        awaitIdle()
        styledLabel.assertProperty(default, "removing the font should restore the default font") { font }
    }

    @Test
    fun borderStyleAppliesAndRestoresOnRemoval() = runComposeSwingTest {
        val custom: Border = BorderFactory.createLineBorder(Color.RED, 3)
        var styled by mutableStateOf(true)
        setContent {
            Label("untouched")
            Label("styled", style = { if (styled) border(custom) })
        }
        val styledLabel = onNodeWithText("styled")
        val default = onNodeWithText("untouched").fetch<JLabel>().border
        assertSame(custom, styledLabel.fetch<JLabel>().border, "the custom border should apply while present")

        styled = false
        awaitIdle()
        assertSame(
            default,
            styledLabel.fetch<JLabel>().border,
            "a style that stops setting the border should restore the default one",
        )
    }

    @Test
    fun borderTakesADeclaredBorderThatComparesEqualToTheOneInPlace() = runComposeSwingTest {
        var declared by mutableStateOf(ValueBorder(2), referentialEqualityPolicy())
        setContent { Label("label", style = { border(declared) }) }
        val label = onNodeOfType<JLabel>()
        val first = label.fetch<JLabel>().border

        declared = ValueBorder(2)
        awaitIdle()
        val second = label.fetch<JLabel>().border
        // The declaration carries the caller's own object, so what the caller's equals says about the
        // two borders decides nothing: the border last declared is the one the component carries.
        assertEquals(first, second, "the two borders have to compare equal for the case to say anything")
        assertNotSame(first, second, "the border the latest declaration carries should reach the component")
    }

    @Test
    fun borderSurvivesANewDelegateInstallingAnEqualBorder() = runComposeSwingTest {
        val declared = ValueBorder(2)
        val replacement = declared.copy()
        setContent {
            SwingNode(
                factory = { JLabel().apply { setUI(object : LabelUI() {}) } },
                modifier = SwingModifier.styleable(TestNodeKind) { border(declared) },
            )
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertSame(declared, label.border)

        label.setUI(
            object : LabelUI() {
                override fun installUI(component: JComponent) {
                    component.border = replacement
                }
            },
        )

        assertSame(declared, label.border, "the UI change should reapply the declared border instance")
    }

    @Test
    fun lineBorderAppliesTheColorAndThickness() = runComposeSwingTest {
        setContent { Label("X", style = { lineBorder(Color.RED, 3) }) }
        onNodeOfType<JLabel>()
            .assertProperty(Color.RED, "the declared color should reach the border") {
                assertIs<LineBorder>(border, "the builder should install a line border").lineColor
            }.assertProperty(3, "the declared thickness should reach the border") {
                assertIs<LineBorder>(border).thickness
            }
    }

    @Test
    fun lineBorderDefaultsToASingleThickness() = runComposeSwingTest {
        setContent { Label("X", style = { lineBorder(Color.BLUE) }) }
        onNodeOfType<JLabel>().assertProperty(1, "the default thickness should match the line Swing itself draws") {
            assertIs<LineBorder>(border, "the builder should install a line border").thickness
        }
    }

    @Test
    fun emptyBorderAppliesTheInsets() = runComposeSwingTest {
        setContent { Label("X", style = { emptyBorder(1, 2, 3, 4) }) }
        onNodeOfType<JLabel>().assertProperty(
            Insets(1, 2, 3, 4),
            "the sides should be taken in top, left, bottom, right order",
        ) { border.getBorderInsets(this) }
    }

    @Test
    fun emptyBorderInsetsFormAppliesTheInsets() = runComposeSwingTest {
        setContent { Label("X", style = { emptyBorder(Insets(1, 2, 3, 4)) }) }
        onNodeOfType<JLabel>().assertProperty(Insets(1, 2, 3, 4), "the insets should reach the border") {
            border.getBorderInsets(this)
        }
    }

    @Test
    fun emptyBorderUniformFormAppliesEverySide() = runComposeSwingTest {
        setContent { Label("X", style = { emptyBorder(5) }) }
        onNodeOfType<JLabel>().assertProperty(Insets(5, 5, 5, 5), "one count should cover every side") {
            border.getBorderInsets(this)
        }
    }

    @Test
    fun lineBorderKeepsTheSameBorderWhileItsValuesAreUnchanged() = runComposeSwingTest {
        var caption by mutableStateOf("first")
        setContent {
            Label(caption, style = {
                lineBorder(Color.RED, 2)
                background(if (caption == "first") Color.BLUE else Color.GREEN)
            })
        }
        val label = onNodeOfType<JLabel>()
        val first = label.fetch<JLabel>().border
        label.assertProperty(Color.BLUE) { background }

        caption = "second"
        awaitIdle()
        label.assertProperty(Color.GREEN) { background }
        // The declaration is made of values, so a recomposition that leaves them alone leaves the
        // border the component already holds in place instead of exchanging it for an equal one.
        assertSame(first, label.fetch<JLabel>().border, "an unchanged declaration should keep the border")
    }

    @Test
    fun lineBorderReplacesTheBorderWhenItsColorChanges() = runComposeSwingTest {
        var color by mutableStateOf(Color.RED)
        setContent { Label("X", style = { lineBorder(color) }) }
        val label = onNodeOfType<JLabel>()
        val first = label.fetch<JLabel>().border

        color = Color.BLUE
        awaitIdle()
        label.assertProperty(true, "a changed color should rebuild the border") { border !== first }
        label.assertProperty(Color.BLUE, "the new color should reach the border") {
            assertIs<LineBorder>(border, "the rebuilt border should still be a line border").lineColor
        }
    }

    @Test
    fun lineBorderRestoresTheDefaultOnRemoval() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        setContent {
            Label("untouched")
            Label("styled", style = { if (styled) lineBorder(Color.RED) })
        }
        val styledLabel = onNodeWithText("styled")
        val default = onNodeWithText("untouched").fetch<JLabel>().border
        assertIs<LineBorder>(styledLabel.fetch<JLabel>().border, "the line border should apply while present")

        styled = false
        awaitIdle()
        assertSame(
            default,
            styledLabel.fetch<JLabel>().border,
            "a style that stops setting the border should restore the default one",
        )
    }

    @Test
    fun theLastBorderTheStyleSetsWins() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        var lineLast by mutableStateOf(false)
        setContent {
            Label("untouched")
            Label(
                "styled",
                style = {
                    if (styled) {
                        if (lineLast) {
                            emptyBorder(4)
                            lineBorder(Color.RED)
                        } else {
                            lineBorder(Color.RED)
                            emptyBorder(4)
                        }
                    }
                },
            )
        }
        val styledLabel = onNodeWithText("styled")
        val default = onNodeWithText("untouched").fetch<JLabel>().border
        // A line border of the default thickness would report 1 on every side, and the two of them
        // compounded would report 5: the component carries the last declaration alone.
        styledLabel.assertIsOfType<JLabel>().assertProperty(
            Insets(4, 4, 4, 4),
            "the last declaration should own the component's one border",
        ) { border.getBorderInsets(this) }

        lineLast = true
        awaitIdle()
        styledLabel.assertIsOfType<JLabel>().assertProperty(Color.RED) { (border as LineBorder).lineColor }
        styledLabel.assertIsOfType<JLabel>().assertProperty(Insets(1, 1, 1, 1)) { insets }

        styled = false
        awaitIdle()
        // Both declarations shared the one slot, so removing them puts back the border the component
        // started with rather than the one the earlier declaration would have captured.
        assertSame(
            default,
            styledLabel.fetch<JLabel>().border,
            "removing both declarations should restore the default border",
        )
    }

    @Test
    fun cursorStyleAppliesAndRestoresOnRemoval() = runComposeSwingTest {
        val hand = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        var styled by mutableStateOf(true)
        setContent {
            Label("untouched")
            Label("styled", style = { if (styled) cursor(hand) })
        }
        val styledLabel = onNodeWithText("styled")
        val default = onNodeWithText("untouched").fetch<JLabel>().cursor
        styledLabel.assertProperty(hand, "the custom cursor should apply while present") { cursor }

        styled = false
        awaitIdle()
        styledLabel.assertProperty(
            default,
            "removing the cursor should restore the default cursor",
        ) { cursor }
    }

    @Test
    fun droppingAFontLeavesTheFontTheStandingClientPropertyDerives() = runComposeSwingTest {
        val key = "JComponent.sizeVariant"
        val declaredFont = Font("Monospaced", Font.BOLD, 22)
        var styled by mutableStateOf(false)
        var fontDeclared by mutableStateOf(false)
        setContent {
            Label(
                "X",
                modifier = if (styled) SwingModifier.clientProperty(key, "small") else SwingModifier,
                style = { if (fontDeclared) font(declaredFont) },
            )
        }
        val label = onNodeOfType<JLabel>()
        val component = label.fetch()
        val original = component.font
        val derived = original.deriveFont(original.size2D - 2f)
        // A look and feel that works the font out again from a styling key, which is what the font the
        // style leaves standing has to answer to.
        component.addPropertyChangeListener(key) { component.font = derived }

        styled = true
        awaitIdle()
        label.assertProperty(derived, "the deriving stand-in should have worked the font out from the key") {
            assertSame(component, this)
            font
        }

        fontDeclared = true
        awaitIdle()
        label.assertProperty(declaredFont, "the declared font should stand over the derived one") {
            assertSame(component, this)
            font
        }

        fontDeclared = false
        awaitIdle()
        label.assertProperty(
            derived,
            "dropping the font should leave the font the standing key derives, not the one the style found",
        ) {
            assertSame(component, this)
            font
        }
    }

    @Test
    fun focusableStyleAppliesAndRestoresOnRemoval() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        setContent {
            Label("untouched")
            Label("styled", style = { if (styled) focusable(false) })
        }
        val styledLabel = onNodeWithText("styled")
        // Every AWT component reports itself focusable until something says otherwise; the style is
        // what says otherwise. Were the default false, both assertions below would pass with no style
        // applied at all.
        val default = onNodeWithText("untouched").fetch<JLabel>().isFocusable
        styledLabel.assertProperty(false, "the style should make the label unfocusable") { isFocusable }

        styled = false
        awaitIdle()
        styledLabel.assertProperty(
            default,
            "removing focusable should restore the default focusability",
        ) { isFocusable }
    }

    @Test
    fun preferredSizeStyleAppliesAndRestoresOnRemoval() = runComposeSwingTest {
        var sized by mutableStateOf(true)
        setContent {
            Label("X", style = { if (sized) preferredSize(Dimension(123, 45)) })
        }
        val sizedLabel = onNodeOfType<JLabel>()
        sizedLabel.assertProperty(Dimension(123, 45), "the preferred size should apply while present") { preferredSize }
        sizedLabel.assertProperty(true, "the preferred-size-set flag should be on while present") { isPreferredSizeSet }

        sized = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(
            false,
            "removing the preferred size should clear the preferred-size-set flag",
        ) { isPreferredSizeSet }
    }

    @Test
    fun preferredSizeWidthHeightOverloadAppliesTheDimension() = runComposeSwingTest {
        setContent {
            Label("X", style = { preferredSize(123, 45) })
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Dimension(123, 45), "the overload should apply the dimension") { preferredSize }
        label.assertProperty(true, "the overload should set the preferred-size-set flag") { isPreferredSizeSet }
    }
}

/**
 * A border of the shape a caller writes: a value, so two built from the same [width] compare equal while
 * being distinct objects, which is what a declaration rebuilt on every recomposition produces.
 */
private data class ValueBorder(
    val width: Int,
) : Border by EmptyBorder(width, width, width, width)
