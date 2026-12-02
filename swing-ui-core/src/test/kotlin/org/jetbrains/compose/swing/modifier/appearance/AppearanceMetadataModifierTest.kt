// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier.appearance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.fixtures.modifier.appearance.NameFixture
import org.jetbrains.compose.swing.fixtures.modifier.appearance.TestTagFixture
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.composeInNestedComposition
import org.jetbrains.compose.swing.rawSwingTests
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.TestFactory
import java.awt.Color
import java.awt.Insets
import java.awt.Panel
import java.beans.PropertyChangeListener
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.border.Border
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

private const val PANEL_TAG = "panel"

private val borderDescriptor =
    ComponentPropertyDescriptor<JComponent, Border?>(
        name = "border",
        read = { it.border },
        write = { component, value -> component.border = value },
    )

/**
 * Behavioral coverage for the appearance and metadata [SwingModifier]s that lack a dedicated suite - clientProperty
 * and testTag - and for a declared property moving between compositions. Each test asserts the applied Swing
 * property AND its restoration to the prior default once the declaration leaves - the round-trip contract every
 * property declaration promises.
 */
class AppearanceMetadataModifierTest {
    @Test
    fun aBorderMovedIntoAnotherCompositionStaysDeclaredAndIsPutBackOnRemoval() = runComposeSwingTest {
        val original = JPanel().border
        val declaredBorder = BorderFactory.createEmptyBorder(1, 2, 3, 4)
        var declared by mutableStateOf(true)
        val nested =
            composeInNestedComposition {
                SwingNode(
                    factory = { JPanel() },
                    modifier =
                        SwingModifier.testTag(PANEL_TAG) then
                            (
                                if (declared) {
                                    SwingModifier.property(borderDescriptor, declaredBorder)
                                } else {
                                    SwingModifier
                                }
                            ),
                )
            }
        val panel = onNodeWithTag(PANEL_TAG).fetch<JPanel>()

        nested.moveContentOut()
        awaitIdle()

        assertSame(declaredBorder, panel.border, "a moved component keeps the border its modifier declares")
        assertEquals(Insets(1, 2, 3, 4), panel.insets, "a moved component keeps the insets of the declared border")

        declared = false
        awaitIdle()

        assertSame(original, panel.border, "removing the border after the move puts back the border the component had")
        nested.dispose()
    }

    @Test
    fun aBorderRestoreFailureDuringMoveStillAppliesTheDeclarationInTheDestination() = runComposeSwingTest {
        val original = BorderFactory.createLineBorder(Color.BLUE, 7)
        val declaredBorder = BorderFactory.createEmptyBorder(1, 2, 3, 4)
        val failure = IllegalStateException("border restore listener failed")
        var declared by mutableStateOf(true)
        val nested =
            composeInNestedComposition {
                SwingNode(
                    factory = { JPanel().apply { border = original } },
                    modifier =
                        SwingModifier.testTag(PANEL_TAG) then
                            (
                                if (declared) {
                                    SwingModifier.property(borderDescriptor, declaredBorder)
                                } else {
                                    SwingModifier
                                }
                            ),
                )
            }
        val panel = onNodeWithTag(PANEL_TAG).fetch<JPanel>()
        var throwOnRestore = true
        panel.addPropertyChangeListener(
            "border",
            PropertyChangeListener { event ->
                if (throwOnRestore && event.newValue === original) {
                    throwOnRestore = false
                    throw failure
                }
            },
        )

        nested.moveContentOut()
        val reported = assertFailsWith<IllegalStateException> { awaitIdle() }

        assertSame(failure, reported, "the restoration failure is reported unchanged")
        assertSame(declaredBorder, panel.border, "the moved declaration must still be applied in its new composition")

        declared = false
        awaitIdle()
        assertSame(original, panel.border, "removing the declaration restores the border the component had")
        nested.dispose()
    }

    @Test
    fun clientPropertyModifierAppliesAndRestoresOnRemoval() = runComposeSwingTest {
        val key = "JComponent.sizeVariant"
        var styled by mutableStateOf(true)
        setContent {
            Label("X", modifier = if (styled) SwingModifier.clientProperty(key, "small") else SwingModifier)
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(
            "small",
            "the client property should apply while present",
        ) { getClientProperty(key) }

        styled = false
        awaitIdle()
        label.assertProperty(
            null,
            "removing the modifier should clear the client property",
        ) { getClientProperty(key) }
    }

    @Test
    fun removingAClientPropertyLeavesTheFontALookAndFeelWorkedOutFromIt() = runComposeSwingTest {
        val key = "JComponent.sizeVariant"
        var styled by mutableStateOf(false)
        setContent { Label("X", modifier = if (styled) SwingModifier.clientProperty(key, "small") else SwingModifier) }
        val label = onNodeOfType<JLabel>().fetch()
        val original = label.font
        val derived = original.deriveFont(original.size2D - 2f)
        // A look and feel that works the font out again from a styling key and leaves it worked out when
        // the key goes. Standing in for one here, the case says the same thing on every platform.
        label.addPropertyChangeListener(key) { event -> if (event.newValue != null) label.font = derived }

        styled = true
        awaitIdle()
        assertEquals(derived, label.font, "the deriving stand-in should have restyled the label")

        styled = false
        awaitIdle()
        assertNull(label.getClientProperty(key), "removing the declaration should put the key back")
        assertEquals(derived, label.font, "the font worked out from the key is not the declaration's to put back")
    }

    @Test
    fun clientPropertyAndBeanPropertyWithTheSameNameAreIndependent() = runComposeSwingTest {
        setContent {
            Label(
                "X",
                modifier = SwingModifier.clientProperty("name", "first").name("bean").clientProperty("name", "last"),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("bean") { name }
        label.assertProperty("last") { getClientProperty("name") }
    }

    @Test
    fun distinctClientPropertiesAreIndependentSlots() = runComposeSwingTest {
        setContent {
            Label("X", modifier = SwingModifier.clientProperty("k1", "v1").clientProperty("k2", "v2"))
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("v1", "key k1 should hold its own value") { getClientProperty("k1") }
        label.assertProperty("v2", "key k2 should hold its own value") { getClientProperty("k2") }
    }

    @Test
    fun testTagOrNullReadsBackWhatTheTestTagModifierApplied() = runComposeSwingTest {
        var tagged by mutableStateOf(true)
        setContent {
            Label("untagged")
            Label("tagged", modifier = if (tagged) SwingModifier.testTag("the-tag") else SwingModifier)
        }
        val label = onNodeWithText("tagged")
        label.assertProperty("the-tag", "the applied tag should read back") { testTagOrNull() }
        onNodeWithText("untagged").assertProperty(
            null,
            "a component the modifier was never applied to should carry no tag",
        ) { testTagOrNull() }

        tagged = false
        awaitIdle()
        label.assertProperty(null, "removing the modifier should clear the tag") { testTagOrNull() }
    }

    @Test
    fun testTagOrNullAnswersNullForAComponentThatHoldsNoClientProperties() {
        assertNull(Panel().testTagOrNull(), "a component that is no JComponent carries no tag")
    }

    @Test
    fun applyingATestTagFiresAPropertyChangeUnderThePlainPropertyName() = runComposeSwingTest {
        var tagged by mutableStateOf(false)
        val seen = mutableListOf<Any?>()
        // The name a client-property write fires under is what a bound listener matches on, so it is
        // contract towards callers and the test states it rather than reading it back off the key.
        setContent {
            val tag = if (tagged) SwingModifier.testTag("the-tag") else SwingModifier
            Label(
                "X",
                modifier =
                    SwingModifier.propertyChangeListener("org.jetbrains.compose.swing.testTag") {
                        seen += it.newValue
                    } then tag,
            )
        }

        tagged = true
        awaitIdle()
        assertEquals(listOf<Any?>("the-tag"), seen, "applying a tag should notify a listener bound to that name")
    }

    @TestFactory
    fun nameRawSwing() = NameFixture.rawSwingTests()

    @TestFactory
    fun nameCounts() = NameFixture.countTests()

    @TestFactory
    fun testTagRawSwing() = TestTagFixture.rawSwingTests()

    @TestFactory
    fun testTagCounts() = TestTagFixture.countTests()
}
