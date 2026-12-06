// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Declare
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.ManualName
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Name
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.OtherName
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.PropertyNode
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Text
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ComponentPropertyReplayTest {
    @Test
    fun anOutOfPassWriteReassertsALaterOverlappingRecord() = runComposeSwingTest {
        lateinit var first: PropertyNode
        val names = mutableListOf<String?>()
        val recordingName =
            ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }) { c, v ->
                names += v
                c.name = v
            }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        Declare(listOf(ComponentProperty(recordingName, "first"))) { first = it } then
                        Declare(listOf(ComponentProperty(OtherName, "last"))),
            )
        }
        awaitIdle()

        names.clear()
        first.replace(listOf(ComponentProperty(recordingName, "changed")))
        assertEquals(listOf<String?>("changed"), names)
        onNodeOfType<JLabel>().assertProperty("last") { name }
    }

    @Test
    fun aCallbackWriteKeepsAnExternalValueOnADisjointLaterRecord() = runComposeSwingTest {
        lateinit var first: PropertyNode
        val later = Declare(listOf(ComponentProperty(Text, "declared")))
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then Declare(listOf(ComponentProperty(Name, "first"))) { first = it } then later,
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        label.text = "external"
        val writes = mutableListOf<String>()
        label.addPropertyChangeListener("name") { writes += "name ${it.newValue}" }
        label.addPropertyChangeListener("text") { writes += "text ${it.newValue}" }

        first.replace(listOf(ComponentProperty(Name, "changed")))
        assertEquals(listOf("name changed"), writes)
        assertEquals("external", label.text)
    }

    @Test
    fun aChangedEarlierWriterReplaysTheListWithoutUpdatingItsElement() = runComposeSwingTest {
        var earlier by mutableStateOf("earlier")
        val updates = ArrayList<String?>()
        val later = Declare(listOf(ComponentProperty(OtherName, "later"))) { updates += it.below(OtherName) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier.property(Name, earlier) then later,
            )
        }

        earlier = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("later") { name }
        assertEquals(listOf<String?>("earlier"), updates)
    }

    @Test
    fun aDepartedWriterReplaysTheWholeList() = runComposeSwingTest {
        var present by mutableStateOf(true)
        val later = Declare(listOf(ComponentProperty(Name, "later"), ComponentProperty(Text, "declared")))
        setContent {
            val earlier = if (present) SwingModifier.property(OtherName, "earlier") else SwingModifier
            SwingNode(factory = { JLabel() }, modifier = earlier then later)
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        label.text = "external"

        present = false
        awaitIdle()
        assertEquals("later", label.name)
        assertEquals("declared", label.text)
    }

    @Test
    fun aPreviouslyEmptyListReplaysTheLaterWriter() = runComposeSwingTest {
        var declarations by mutableStateOf(emptyList<ComponentProperty<*>>())
        val writes = mutableListOf<String?>()
        val recordingName =
            ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }) { c, v ->
                writes += v
                c.name = v
            }
        val later = Declare(listOf(ComponentProperty(recordingName, "last")))
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then Declare(declarations) then later)
        }
        onNodeOfType<JLabel>().assertProperty("last") { name }
        writes.clear()

        declarations = listOf(ComponentProperty(recordingName, "first"))
        awaitIdle()
        assertEquals(listOf<String?>("first", "last"), writes)
        onNodeOfType<JLabel>().assertProperty("last") { name }
    }

    @Test
    fun changingAnEarlierWriterReplaysManualWritesAlongsideAList() = runComposeSwingTest {
        var earlier by mutableStateOf("first")
        val later = ManualName("last", listOf(ComponentProperty(Text, "declared")))
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier.property(Name, earlier) then later)
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        assertEquals("last", label.name)
        label.text = "external"

        earlier = "changed"
        awaitIdle()
        assertEquals("last", label.name)
        assertEquals("declared", label.text)
    }

    @Test
    fun aCallbackReplaysAManualWriteThatOverlapsOnlyOutsideTheLaterList() = runComposeSwingTest {
        lateinit var earlier: PropertyNode
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        Declare(listOf(ComponentProperty(Name, "first"))) { earlier = it } then
                        ManualName("last", listOf(ComponentProperty(Text, "declared"))),
            )
        }
        onNodeOfType<JLabel>().assertProperty("last") { name }

        earlier.replace(listOf(ComponentProperty(Name, "changed")))
        onNodeOfType<JLabel>().assertProperty("last") { name }
    }

    @Test
    fun releasingACompanionReplaysFromItsEarlierWriter() = runComposeSwingTest {
        val mode =
            ComponentPropertyDescriptor<JLabel, String?>("toolTipText", { it.toolTipText }) { label, value ->
                label.toolTipText = value
                if (value == "A") label.name = value
            }
        val prefix = ComponentProperty(Text, "declared")
        val earlierName = ComponentProperty(Name, "earlier")
        val initial = listOf(prefix, earlierName, ComponentProperty(mode, "A", alsoOverwrites = listOf(Name)))
        lateinit var node: PropertyNode
        setContent {
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier = Declare(initial) { node = it },
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        assertEquals("A", label.name)
        label.text = "external"
        val writes = mutableListOf<String>()
        label.addPropertyChangeListener("name") { writes += "name ${it.newValue}" }
        label.addPropertyChangeListener("text") { writes += "text ${it.newValue}" }
        label.addPropertyChangeListener("ToolTipText") { writes += "tooltip ${it.newValue}" }

        node.replace(listOf(prefix, earlierName, ComponentProperty(mode, "B")))
        assertEquals(listOf("name earlier", "tooltip B"), writes)
        assertEquals("external", label.text)
    }

    @Test
    fun aNameChangeListenerUpdatesTextInALaterModifier() = runComposeSwingTest {
        lateinit var earlier: PropertyNode
        val later = Declare(listOf(ComponentProperty(Text, "declared", rewriteOn = "name")))
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        Declare(listOf(ComponentProperty(Name, "first", rewriteOn = "text"))) { earlier = it } then
                        later,
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        label.text = "external"
        assertEquals("external", label.text)

        earlier.replace(listOf(ComponentProperty(Name, "changed", rewriteOn = "text")))
        assertEquals("changed", label.name)
        assertEquals("declared", label.text)
    }

    @Test
    fun aCallbackWriteKeepsTheOrderOfListenersInItsOwnList() = runComposeSwingTest {
        lateinit var node: PropertyNode
        val later = ComponentProperty(Text, "declared", rewriteOn = "name")
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    Declare(listOf(ComponentProperty(Name, "first", rewriteOn = "text"), later)) { node = it },
            )
        }
        val events = mutableListOf<String?>()
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        label.addPropertyChangeListener("name") { events += label.text }
        label.text = "external"
        events.clear()

        node.replace(listOf(ComponentProperty(Name, "changed", rewriteOn = "text"), later))
        assertEquals(listOf<String?>("declared"), events)
        assertEquals("declared", label.text)
    }

    @Test
    fun aNestedReplacementRunsAfterTheInFlightReplacement() = runComposeSwingTest {
        lateinit var node: PropertyNode
        val writes = mutableListOf<String?>()
        setContent {
            SwingNode(
                factory = { JLabel("original text").apply { name = "original name" } },
                modifier =
                    (SwingModifier then Declare(emptyList()) { node = it })
                        .propertyChangeListener("name") { if (it.newValue == "first") node.replace(emptyList()) }
                        .propertyChangeListener("text") { writes += assertIs<String?>(it.newValue) },
            )
        }
        awaitIdle()

        node.replace(listOf(ComponentProperty(Name, "first"), ComponentProperty(Text, "second")))
        assertEquals(listOf<String?>("second", "original text"), writes)
        onNodeOfType<JLabel>().assertProperty("original name") { name }
        onNodeOfType<JLabel>().assertProperty("original text") { text }
    }
}
