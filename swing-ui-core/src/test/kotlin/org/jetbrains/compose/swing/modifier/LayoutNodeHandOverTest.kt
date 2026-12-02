// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.every
import io.mockk.mockk
import org.jetbrains.compose.swing.layout.MeasurementLayoutManager
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import javax.swing.JPanel
import kotlin.test.Test

/** Which passes over the layout nodes of a modifier hand a component under a measuring parent its nodes. */
class LayoutNodeHandOverTest {
    @Test
    fun layoutNodePolicyControlsHandOverAfterInPlaceWrites() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                val modifier = SwingModifier.then(Layout("${value}1")).then(Layout("${value}2"))
                SwingNode(factory = { ListeningPanel() }, modifier = modifier)
                SwingNode(
                    factory = { ListeningPanel() },
                    modifier =
                        SwingModifier
                            .then(Layout("${value}1", autoInvalidates = false))
                            .then(Layout("${value}2", autoInvalidates = false)),
                )
            }
        }

        value = "b"
        awaitIdle()

        onAllNodesOfType<ListeningPanel>()[0].assertProperty(
            listOf(listOf("a1", "a2"), listOf("b1", "b2")),
            "one hand-over for the pass",
        ) { received }
        onAllNodesOfType<ListeningPanel>()[1].assertProperty(
            listOf(listOf("a1", "a2")),
            "false opts out of update handovers",
        ) { received }
    }

    @Test
    fun aPropertyContributionHandsOverWithEitherLayoutNodePolicy() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                SwingNode(
                    factory = { ListeningPanel() },
                    modifier =
                        SwingModifier
                            .property(ComponentProperties.opaque, value == "a")
                            .then(Layout("${value}1"))
                            .then(Layout("${value}2")),
                )
                SwingNode(
                    factory = { ListeningPanel() },
                    modifier =
                        SwingModifier
                            .property(ComponentProperties.opaque, value == "a")
                            .then(Layout("${value}1", autoInvalidates = false))
                            .then(Layout("${value}2", autoInvalidates = false)),
                )
            }
        }

        value = "b"
        awaitIdle()

        onAllNodesOfType<ListeningPanel>()[0].assertProperty(
            listOf(listOf("PropertyNode", "a1", "a2"), listOf("PropertyNode", "b1", "b2")),
            "one hand-over for the update",
        ) { received }
        onAllNodesOfType<ListeningPanel>()[1].assertProperty(
            listOf(listOf("PropertyNode", "a1", "a2"), listOf("PropertyNode", "b1", "b2")),
            "the property contribution hands over despite the layout policy",
        ) { received }
    }

    @Test
    fun oneAutoInvalidatingLayoutNodeHandsTheNodesOverOnce() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                val modifier =
                    SwingModifier
                        .property(ComponentProperties.opaque, true)
                        .then(Layout("${value}1", autoInvalidates = value == "b"))
                        .then(Layout("${value}2", autoInvalidates = false))
                SwingNode(factory = { ListeningPanel() }, modifier = modifier)
            }
        }

        value = "b"
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("PropertyNode", "a1", "a2"), listOf("PropertyNode", "b1", "b2")),
            "one hand-over for the update",
        ) { received }
    }

    @Test
    fun aLayoutNodeThatDoesNotAutoInvalidateHandsOverOnlyWhenThePropertyChanges() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                // The property declared first changes on the last update only.
                val modifier =
                    SwingModifier
                        .property(ComponentProperties.opaque, value != "c")
                        .then(Layout(value, autoInvalidates = false))
                SwingNode(factory = { ListeningPanel() }, modifier = modifier)
            }
        }

        value = "b"
        awaitIdle()
        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("PropertyNode", "a")),
            "false suppresses the update handover",
        ) { received }

        value = "c"
        awaitIdle()
        onNodeOfType<ListeningPanel>().assertProperty(false) { isOpaque }
        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("PropertyNode", "a"), listOf("PropertyNode", "c")),
            "the changed property contributes after the quiet layout update",
        ) { received }
    }

    @Test
    fun aLayoutNodeJoiningBesideAWrittenOneHandsTheNodesOver() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                val joining = if (value == "a") SwingModifier else Layout("joined")
                SwingNode(factory = { ListeningPanel() }, modifier = SwingModifier.then(Layout(value)).then(joining))
            }
        }

        value = "b"
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("a"), listOf("b", "joined")),
            "the joining node hands over",
        ) { received }
    }

    @Test
    fun anEqualPropertyDeclarationStaysQuietAndAChangedOneHandsOver() = runComposeSwingTest {
        var tick by mutableIntStateOf(0)
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                SwingNode(
                    factory = { ListeningPanel() },
                    modifier =
                        SwingModifier
                            .property(ComponentProperties.opaque, tick > 1)
                            .then(Layout("l"))
                            .then(Additive("a")),
                )
            }
        }

        tick = 1
        awaitIdle()
        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("PropertyNode", "l", "a")),
            "an equal declaration leaves the handovers unchanged",
        ) { received }

        tick = 2
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(
            true,
            "the second update writes the new property value",
        ) { isOpaque }
        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("PropertyNode", "l", "a"), listOf("PropertyNode", "l", "a")),
            "the changed property hands over the same declared nodes",
        ) { received }
    }
}

/** A layout manager that takes parent-layout declarations, so a child under it may declare a [Layout]. */
private fun measuringLayout(): MeasurementLayoutManager = mockk<MeasurementLayoutManager>(relaxed = true) {
    every { preferredLayoutSize(any()) } returns Dimension()
    every { minimumLayoutSize(any()) } returns Dimension()
    every { maximumLayoutSize(any()) } returns Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
}
