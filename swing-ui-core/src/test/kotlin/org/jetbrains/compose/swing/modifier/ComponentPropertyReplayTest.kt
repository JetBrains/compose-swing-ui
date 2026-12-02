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
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.ToolTipText
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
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
    fun aDepartureReplaysDisjointManualWritesAlongsideAList() = assertDepartureReplaysManualWrites(inStyle = false)

    @Test
    fun aDepartureReplaysDisjointManualWritesInsideALaterStyle() = assertDepartureReplaysManualWrites(inStyle = true)

    private fun assertDepartureReplaysManualWrites(inStyle: Boolean) = runComposeSwingTest {
        var present by mutableStateOf(true)
        val later = ManualName("declared", listOf(ComponentProperty(ToolTipText, "listed")))
        val styled = stylePropertyOf<Unit> { later }
        setContent {
            val earlier = if (present) SwingModifier.property(Text, "earlier") else SwingModifier
            SwingNode(
                factory = { JLabel() },
                modifier = if (inStyle) earlier.styleable { styled.provide(Unit) } else earlier then later,
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        label.name = "external name"
        label.toolTipText = "external tip"
        val writes = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { writes += label.name }

        present = false
        awaitIdle()
        assertEquals(listOf<String?>("declared"), writes)
        assertEquals("listed", label.toolTipText)
    }

    @Test
    fun simultaneousOuterAndInnerDeparturesReplayTheWholeMixedWriter() = runComposeSwingTest {
        var present by mutableStateOf(true)
        val later = ManualName("declared", listOf(ComponentProperty(ToolTipText, "listed")))
        val inner =
            stylePropertyOf<Unit> {
                checkNotNull(SwingModifier.property(Text, "inner").foldIn<SwingModifier.Element?>(null) { _, e -> e })
            }
        val mixed = stylePropertyOf<Unit> { later }
        setContent {
            val keep = present
            val earlier = if (keep) SwingModifier.property(ToolTipText, "outer") else SwingModifier
            SwingNode(
                factory = { JLabel() },
                modifier =
                    earlier.styleable {
                        if (keep) inner.provide(Unit)
                        mixed.provide(Unit)
                    },
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        label.name = "external name"
        label.toolTipText = "external tip"
        val writes = mutableListOf<String>()
        label.addPropertyChangeListener("name") { writes += "name ${it.newValue}" }
        label.addPropertyChangeListener("ToolTipText") { writes += "tooltip ${it.newValue}" }

        present = false
        awaitIdle()
        assertEquals(listOf("name declared", "tooltip listed"), writes)
        assertEquals("listed", label.toolTipText)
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
    fun clearingACustomListReassertsTheStylePropertyBelowIt() = runComposeSwingTest {
        lateinit var node: PropertyNode
        val styledName = stylePropertyOf(Name)
        val custom =
            stylePropertyOf<Unit> { _ ->
                Declare(listOf(ComponentProperty(Name, "override")), false) {
                    node =
                        it
                }
            }
        setContent {
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier =
                    SwingModifier.styleable {
                        styledName.provide("base")
                        custom.provide(Unit)
                    },
            )
        }
        onNodeOfType<JLabel>().assertProperty("override") { name }

        node.replace(emptyList())
        onNodeOfType<JLabel>().assertProperty("base") { name }
    }

    @Test
    fun clearingAStyleOwnedListReassertsTheOuterModifierBelowIt() = runComposeSwingTest {
        lateinit var node: PropertyNode
        val custom =
            stylePropertyOf<Unit> { _ ->
                Declare(listOf(ComponentProperty(OtherName, "override")), false) { node = it }
            }
        setContent {
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier = SwingModifier.property(Name, "base").styleable { custom.provide(Unit) },
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        assertEquals("override", label.name)
        val writes = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { writes += label.name }

        node.replace(emptyList())
        assertEquals(listOf<String?>("base"), writes)
        assertEquals("base", label.name)
    }

    @Test
    fun clearingAStyleOwnedListReplaysTheSuffixFromTheOuterManualWriter() = runComposeSwingTest {
        lateinit var node: PropertyNode
        val custom =
            stylePropertyOf<Unit> {
                Declare(listOf(ComponentProperty(Name, "override")), false) { declared -> node = declared }
            }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    ManualName("base", text = "earlier")
                        .styleable { custom.provide(Unit) }
                        .property(Text, "last"),
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        assertEquals("override", label.name)
        assertEquals("last", label.text)
        val texts = mutableListOf<String?>()
        label.addPropertyChangeListener("text") { texts += label.text }

        node.replace(emptyList())
        assertEquals(listOf<String?>("earlier", "last"), texts)
        assertEquals("base", label.name)
        assertEquals("last", label.text)
    }

    @Test
    fun removingTheTrailingStyleDescriptorKeepsTheUnchangedPrefix() = runComposeSwingTest {
        var present by mutableStateOf(true)
        val text = stylePropertyOf(Text)
        val name = stylePropertyOf(Name)
        setContent {
            val keep = present
            SwingNode(
                factory = { JLabel().apply { this.name = "own" } },
                modifier =
                    SwingModifier.styleable {
                        text.provide("declared")
                        if (keep) name.provide("styled")
                    },
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        val texts = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { if (it.newValue == "own") label.text = "derived" }
        label.addPropertyChangeListener("text") { texts += label.text }
        assertEquals("styled", label.name)

        present = false
        awaitIdle()
        assertEquals(listOf<String?>("derived"), texts)
        assertEquals("derived", label.text)
        assertEquals("own", label.name)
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
    fun clearingAListAfterStyleDescriptorsReplaysTheirWholeDeclaration() = runComposeSwingTest {
        lateinit var node: PropertyNode
        val name = stylePropertyOf(Name)
        val text = stylePropertyOf(Text)
        val custom =
            stylePropertyOf<Unit> {
                Declare(listOf(ComponentProperty(Name, "override")), false) { declared -> node = declared }
            }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable {
                        name.provide("base")
                        text.provide("declared")
                        custom.provide(Unit)
                    },
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        val texts = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { if (it.newValue == "base") label.text = "derived" }
        label.addPropertyChangeListener("text") { texts += label.text }
        assertEquals("override", label.name)

        node.replace(emptyList())
        assertEquals(listOf<String?>("derived", "declared"), texts)
        assertEquals("base", label.name)
        assertEquals("declared", label.text)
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
