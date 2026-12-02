// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Declare
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.LabelWithClientProperty
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.ManualName
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Name
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.NameAndText
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.OtherName
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.PropertyNode
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.ReadName
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Text
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Width
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.emptyBorder
import org.jetbrains.compose.swing.style.size
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.border.Border
import javax.swing.border.EmptyBorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ComponentPropertyTest {
    @Test
    fun reorderingEqualValuesChangesWhichDeclarationWins() = runComposeSwingTest {
        val declarations =
            listOf(
                ComponentProperty(Name, "name"),
                ComponentProperty(NameAndText, "both", alsoOverwrites = listOf(Name)),
            )
        var reversed by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then Declare(if (reversed) declarations.asReversed() else declarations),
            )
        }
        onNodeOfType<JLabel>().assertProperty("both") { name }

        reversed = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("name") { name }
    }

    @Test
    fun anEqualValueMovesItsRewriteListenerToTheNewEvent() = runComposeSwingTest {
        var event by mutableStateOf("text")
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then Declare(listOf(ComponentProperty(Name, "declared", rewriteOn = event))),
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        label.name = "external"
        label.text = "first event"
        assertEquals("declared", label.name)

        event = "ToolTipText"
        awaitIdle()
        label.name = "external"
        label.text = "old event"
        assertEquals("external", label.name)
        label.toolTipText = "new event"
        assertEquals("declared", label.name)
    }

    @Test
    fun twoHandlesOfOneNameAreRefusedInAList() = runComposeSwingTest {
        lateinit var declare: PropertyNode
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then Declare(emptyList()) { declare = it })
        }
        awaitIdle()

        val failure =
            assertFailsWith<IllegalArgumentException> {
                declare.replace(listOf(ComponentProperty(Name, "first"), ComponentProperty(OtherName, "second")))
            }
        assertTrue(failure.message.orEmpty().contains("name"))
    }

    @Test
    fun aDescriptorCanCheckItsTargetBeforeDeclaringAProperty() = runComposeSwingTest {
        lateinit var declare: PropertyNode
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then Declare(emptyList()) { declare = it })
        }
        awaitIdle()

        val descriptor =
            ComponentPropertyDescriptor<JButton, String?>("buttonText", { it.text }) { c, v -> c.text = v }
        assertTrue(descriptor.handles(JButton()))
        assertFalse(descriptor.handles(JLabel()))
        val failure =
            assertFailsWith<IllegalArgumentException> { declare.replace(listOf(ComponentProperty(descriptor, "text"))) }
        assertTrue(failure.message.orEmpty().contains("buttonText"))
        assertTrue(failure.message.orEmpty().contains(JLabel::class.java.name))
    }

    @Test
    fun aSecondHandleReadsTheEarlierDeclarationAndThenTheOriginal() = runComposeSwingTest {
        var earlier by mutableStateOf(true)
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier =
                    SwingModifier then
                        Declare(if (earlier) listOf(ComponentProperty(Name, "earlier")) else emptyList()) then
                        Declare(listOf(ComponentProperty(Name, "later"))) { reader = it },
            )
        }
        awaitIdle()
        assertEquals("earlier", reader.below(OtherName))

        earlier = false
        awaitIdle()
        assertEquals("original", reader.below(OtherName))
        onNodeOfType<JLabel>().assertProperty("later") { name }
    }

    @Test
    fun aSizeCompositeMakesTheWidthBelowUnknown() = runComposeSwingTest {
        root.layout = null
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier
                        .styleable { size(Dimension(30, 40)) } then
                        Declare(listOf(ComponentProperty(Width, 50))) { reader = it },
            )
        }
        awaitIdle()
        assertNull(reader.below(Width))
        onNodeOfType<JLabel>().assertProperty(50) { width }
    }

    @Test
    fun lookupBeforeALaterDirectWriterDoesNotReadItsValue() = runComposeSwingTest {
        var hasLaterWriter by mutableStateOf(true)
        lateinit var reader: PropertyNode
        setContent {
            val later = if (hasLaterWriter) ManualName("later") else SwingModifier
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier = SwingModifier then Declare(emptyList()) { reader = it } then later,
            )
        }
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("later") { name }
        assertNull(reader.below(OtherName))

        hasLaterWriter = false
        awaitIdle()
        assertEquals("original", reader.below(OtherName))
    }

    @Test
    fun lookupBeforeALaterDirectWriterDoesNotUseItsValueFromACapture() = runComposeSwingTest {
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier =
                    SwingModifier then Declare(emptyList()) { reader = it } then
                        ManualName("middle") then Declare(listOf(ComponentProperty(Name, "last"))),
            )
        }
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("last") { name }
        assertNull(reader.below(OtherName))
    }

    @Test
    fun aClientPropertyWithTheSameKeyDoesNotSupplyTheBeanOriginal() = runComposeSwingTest {
        val clientKey = "text"
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { JLabel("original").apply { putClientProperty(clientKey, 42) } },
                modifier =
                    SwingModifier.clientProperty(clientKey, 7) then Declare(emptyList()) { reader = it },
            )
        }
        awaitIdle()

        val below: String? = reader.below(Text)
        assertEquals("original", below)
        onNodeOfType<JLabel>().assertProperty(7) { getClientProperty(clientKey) }
    }

    @Test
    fun aClientPropertyElementDoesNotDeclareABeanPropertyOfItsDisplayName() = runComposeSwingTest {
        lateinit var reader: PropertyNode
        val bean =
            ComponentPropertyDescriptor<LabelWithClientProperty, String>(
                "clientProperty",
                { it.clientProperty },
                { label, value -> label.clientProperty = value },
            )
        setContent {
            SwingNode(
                factory = { LabelWithClientProperty() },
                modifier = SwingModifier.clientProperty("other", "client") then Declare(emptyList()) { reader = it },
            )
        }
        awaitIdle()

        assertEquals("bean", reader.below(bean))
    }

    @Test
    fun lookupReadsAnEarlierCustomElementsDeclaredValue() = runComposeSwingTest {
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then ManualName("earlier") then
                        Declare(listOf(ComponentProperty(Name, "override"))) { reader = it },
            )
        }
        awaitIdle()

        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        assertEquals("override", label.name)
        assertEquals("earlier", reader.below(OtherName))
        label.name = "external"
        assertEquals("earlier", reader.below(OtherName))
        label.name = "override"
    }

    @Test
    fun lookupReadsTheBorderDeclaredByAnEarlierStyle() = runComposeSwingTest {
        val border =
            ComponentPropertyDescriptor<JLabel, Border?>("border", { it.border }) { label, value ->
                label.border = value
            }
        val overridingBorder = EmptyBorder(4, 4, 4, 4)
        lateinit var reader: PropertyNode
        var earlier: Border? = null
        setContent {
            SwingNode(
                factory = ::JLabel,
                modifier =
                    SwingModifier
                        .propertyChangeListener("border") { event ->
                            if (earlier == null) earlier = assertIs<Border?>(event.newValue)
                        }.styleable { emptyBorder(2) } then
                        Declare(listOf(ComponentProperty(border, overridingBorder))) { reader = it },
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        assertSame(overridingBorder, label.border)
        assertEquals(2, earlier?.getBorderInsets(label)?.top)
        assertSame(earlier, reader.below(border))
    }

    @Test
    fun lookupDuringAStyleMoveUsesTheIncomingOrder() = runComposeSwingTest {
        var reversed by mutableStateOf(false)
        val values = mutableListOf<String?>()
        val writer = stylePropertyOf<Unit> { Declare(listOf(ComponentProperty(Name, "earlier")), false) }
        val reader = stylePropertyOf<Boolean> { ReadName(it) { value -> values += value } }
        setContent {
            val moved = reversed
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier =
                    SwingModifier.styleable {
                        if (moved) reader.provide(true)
                        writer.provide(Unit)
                        if (!moved) reader.provide(false)
                    },
            )
        }
        awaitIdle()
        assertEquals(listOf<String?>("earlier"), values)

        reversed = true
        awaitIdle()
        assertEquals(listOf<String?>("earlier", "original"), values)
    }

    @Test
    fun restoreDiagnosticsHonorTheListEntrysRestorePolicy() = runComposeSwingTest {
        var present by mutableStateOf(true)
        val setterCalls = mutableListOf<String?>()
        val refusesOriginal =
            ComponentPropertyDescriptor<JLabel, String?>("text", { it.text }) { c, v ->
                setterCalls += v
                if (v != "original") c.text = v
            }
        val writer = Declare(listOf(ComponentProperty(refusesOriginal, "declared", RestorePolicy.None)))
        setContent {
            SwingNode(factory = { JLabel("original") }, modifier = if (present) writer else SwingModifier)
        }
        onNodeOfType<JLabel>().assertProperty("declared") { text }
        setterCalls.clear()

        present = false
        awaitIdle()
        assertTrue("original" in setterCalls, "The restore setter should receive the original text")
        onNodeOfType<JLabel>().assertProperty("declared") { text }
    }

    @Test
    fun anEqualListAdoptsACallbackChange() = runComposeSwingTest {
        val initialName = ManualName("initial")
        var callbackValue by mutableStateOf("first callback")
        val declarations = listOf(ComponentProperty(Text, "declared"))
        val onUpdated: (PropertyNode) -> Unit = {}
        val calls = mutableListOf<String>()
        setContent {
            val value = callbackValue
            SwingNode(
                factory = { JLabel() },
                modifier =
                    (SwingModifier then initialName then Declare(declarations, onUpdated = onUpdated))
                        .propertyChangeListener("name") { calls += value },
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()

        callbackValue = "second callback"
        awaitIdle()
        label.name = "external"
        assertEquals(listOf("second callback"), calls)
        label.name = "initial"
    }
}
