// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.Declare
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.ManualName
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.Name
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.OtherName
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.PropertyNode
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.Text
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ComponentPropertyReplayTest {
    @Test
    fun aDepartureReplaysDisjointManualWritesAlongsideAList() = assertDepartureReplaysManualWrites(inStyle = false)

    @Test
    fun aDepartureReplaysDisjointManualWritesInsideALaterStyle() = assertDepartureReplaysManualWrites(inStyle = true)

    private fun assertDepartureReplaysManualWrites(inStyle: Boolean) = runComposeSwingTest {
        var present by mutableStateOf(true)
        val later = ManualName("declared", listOf(ComponentProperty(ComponentProperties.toolTipText, "listed")))
        val styled = stylePropertyOf<Unit> { later }
        setContent {
            val earlier = if (present) SwingModifier.property(Text, "earlier") else SwingModifier
            SwingNode(
                factory = { JLabel() },
                modifier = if (inStyle) earlier.styleable { styled.provide(Unit) } else earlier then later,
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        label.name = "external name"
        label.toolTipText = "external tip"
        val writes = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { writes += label.name }

        present = false
        awaitIdle()
        assertEquals(listOf<String?>("declared"), writes)
        labelNode.assertProperty("listed") {
            assertSame(label, this)
            toolTipText
        }
    }

    @Test
    fun simultaneousOuterAndInnerDeparturesReplayTheWholeMixedWriter() = runComposeSwingTest {
        var present by mutableStateOf(true)
        val later = ManualName("declared", listOf(ComponentProperty(ComponentProperties.toolTipText, "listed")))
        val inner =
            stylePropertyOf<Unit> {
                checkNotNull(SwingModifier.property(Text, "inner").foldIn<SwingModifier.Element?>(null) { _, e -> e })
            }
        val mixed = stylePropertyOf<Unit> { later }
        setContent {
            val keep = present
            val earlier = if (keep) SwingModifier.property(ComponentProperties.toolTipText, "outer") else SwingModifier
            SwingNode(
                factory = { JLabel() },
                modifier =
                    earlier.styleable {
                        if (keep) inner.provide(Unit)
                        mixed.provide(Unit)
                    },
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        label.name = "external name"
        label.toolTipText = "external tip"
        val writes = mutableListOf<String>()
        label.addPropertyChangeListener("name") { writes += "name ${it.newValue}" }
        label.addPropertyChangeListener("ToolTipText") { writes += "tooltip ${it.newValue}" }

        present = false
        awaitIdle()
        assertEquals(listOf("name declared", "tooltip listed"), writes)
        labelNode.assertProperty("listed") { toolTipText }
    }

    @Test
    fun clearingACustomListReassertsTheStylePropertyBelowIt() = runComposeSwingTest {
        lateinit var node: PropertyNode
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
                        StyledNameProperty.provide("base")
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
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        labelNode.assertProperty("override") { name }
        val writes = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { writes += label.name }

        node.replace(emptyList())
        assertEquals(listOf<String?>("base"), writes)
        labelNode.assertProperty("base") { name }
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
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        labelNode.assertProperty("override") { name }
        labelNode.assertTextEquals("last")
        val texts = mutableListOf<String?>()
        label.addPropertyChangeListener("text") { texts += label.text }

        node.replace(emptyList())
        assertEquals(listOf<String?>("earlier", "last"), texts)
        labelNode.assertProperty("base") { name }
        labelNode.assertTextEquals("last")
    }

    @Test
    fun removingTheTrailingStyleDescriptorKeepsTheUnchangedPrefix() = runComposeSwingTest {
        var present by mutableStateOf(true)
        setContent {
            val keep = present
            SwingNode(
                factory = { JLabel().apply { this.name = "own" } },
                modifier =
                    SwingModifier.styleable {
                        StyledTextProperty.provide("declared")
                        if (keep) StyledNameProperty.provide("styled")
                    },
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        val texts = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { if (it.newValue == "own") label.text = "derived" }
        label.addPropertyChangeListener("text") { texts += label.text }
        labelNode.assertProperty("styled") { name }

        present = false
        awaitIdle()
        assertEquals(listOf<String?>("derived"), texts)
        labelNode.assertTextEquals("derived")
        labelNode.assertProperty("own") { name }
    }

    @Test
    fun clearingAListAfterStyleDescriptorsReplaysTheirWholeDeclaration() = runComposeSwingTest {
        lateinit var node: PropertyNode
        val custom =
            stylePropertyOf<Unit> {
                Declare(listOf(ComponentProperty(Name, "override")), false) { declared -> node = declared }
            }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable {
                        StyledNameProperty.provide("base")
                        StyledTextProperty.provide("declared")
                        custom.provide(Unit)
                    },
            )
        }
        val labelNode = onNodeOfType<JLabel>()
        val label = labelNode.fetch()
        val texts = mutableListOf<String?>()
        label.addPropertyChangeListener("name") { if (it.newValue == "base") label.text = "derived" }
        label.addPropertyChangeListener("text") { texts += label.text }
        labelNode.assertProperty("override") { name }

        node.replace(emptyList())
        assertEquals(listOf<String?>("derived", "declared"), texts)
        labelNode.assertProperty("base") { name }
        labelNode.assertTextEquals("declared")
    }
}

private val StyledNameProperty = stylePropertyOf(Name)
private val StyledTextProperty = stylePropertyOf(Text)
