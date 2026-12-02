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
import javax.swing.JComponent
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
    fun layoutNodePolicyControlsHandOverAfterDiffWrites() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                // The property declared first changes with the layout elements, so the pass diffs the modifier.
                val modifier =
                    SwingModifier
                        .property(Opaque, value == "a")
                        .then(Layout("${value}1"))
                        .then(Layout("${value}2"))
                SwingNode(factory = { ListeningPanel() }, modifier = modifier)
                SwingNode(
                    factory = { ListeningPanel() },
                    modifier =
                        SwingModifier
                            .property(Opaque, value == "a")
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
    fun oneAutoInvalidatingLayoutNodeHandsTheNodesOverOnce() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                // The property declared first changes with the layout elements, so the pass diffs the modifier.
                val modifier =
                    SwingModifier
                        .property(Opaque, value == "a")
                        .then(Layout("${value}1", autoInvalidates = value == "b"))
                        .then(Layout("${value}2", autoInvalidates = false))
                SwingNode(factory = { ListeningPanel() }, modifier = modifier)
            }
        }

        value = "b"
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("a1", "a2"), listOf("b1", "b2")),
            "one hand-over for the pass",
        ) { received }
    }

    @Test
    fun aLayoutNodeThatDoesNotAutoInvalidateDoesNotHandOverOnWrites() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                // The property declared first changes on the last pass only, which therefore diffs the modifier.
                val modifier =
                    SwingModifier
                        .property(Opaque, value != "c")
                        .then(Layout(value, autoInvalidates = false))
                SwingNode(factory = { ListeningPanel() }, modifier = modifier)
            }
        }

        value = "b"
        awaitIdle()
        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("a")),
            "false suppresses the update handover",
        ) { received }

        value = "c"
        awaitIdle()
        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("a")),
            "false suppresses the update handover",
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
    fun aPropertyOnlyWriteDoesNotHandOverTheNodeList() = runComposeSwingTest {
        var pass by mutableIntStateOf(0)
        setContent {
            SwingNode(factory = { JPanel(measuringLayout()) }) {
                SwingNode(
                    factory = { ListeningPanel() },
                    modifier = SwingModifier.property(Opaque, pass > 1).then(Layout("l")).then(Additive("a")),
                )
            }
        }

        pass = 1
        awaitIdle()
        pass = 2
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(
            true,
            "the second pass writes the property declared with another value",
        ) { isOpaque }
        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("l", "a")),
            "only the attaching pass hands the nodes over",
        ) { received }
    }
}

/** A layout manager that takes parent-layout declarations, so a child under it may declare a [Layout]. */
private fun measuringLayout(): MeasurementLayoutManager = mockk<MeasurementLayoutManager>(relaxed = true) {
    every { preferredLayoutSize(any()) } returns Dimension()
    every { minimumLayoutSize(any()) } returns Dimension()
    every { maximumLayoutSize(any()) } returns Dimension(Int.MAX_VALUE, Int.MAX_VALUE)
}

private val Opaque =
    ComponentPropertyDescriptor<JComponent, Boolean>(
        name = "opaque",
        read = { it.isOpaque },
        write = { component, value -> component.isOpaque = value },
    )
