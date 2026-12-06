// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JComponent
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StagedDeclarationListenerTest {
    @Test
    fun aListenerDeclarationDuringADelegatingNodesStagedListAppliesAfterIt() = runComposeSwingTest {
        val node = Holder()
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier
                        .propertyChangeListener("name") { event ->
                            if (event.newValue == "outer" && !node.fired) {
                                node.fired = true
                                node.requireNode().declareNow(listOf("outer", "inner"))
                            }
                        }.then(StagedPropertyDeclaration(node)),
            )
        }
        val label = onNodeOfType<JLabel>()

        label.assertProperty("outer") { name }
        label.assertProperty("inner") { toolTipText }
    }

    @Test
    fun aListenerReplacementDuringAnEventReplayJoinsTheFootprintOfLaterDelegates() = runComposeSwingTest {
        val node = Holder()
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier
                        .then(ForegroundReplayer)
                        .propertyChangeListener("name") { event ->
                            if (node.armed && event.newValue == "owned" && !node.fired) {
                                node.fired = true
                                node.requireNode().declareNow(listOf("owned", "listener"))
                            }
                        }.then(StagedPropertyDeclaration(node, "owned", declaresDelegate = true)),
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        awaitIdle()
        node.armed = true

        label.foreground = Color.RED

        assertEquals("delegated", label.toolTipText)
    }

    @Test
    fun aListenerReleasingAPropertyDuringAnEventReplayLetsALaterDelegateWriteItAgain() = runComposeSwingTest {
        val node = Holder()
        setContent {
            SwingNode(
                factory = { JLabel().apply { toolTipText = "original" } },
                modifier =
                    SwingModifier
                        .then(OpaqueReplayer)
                        .propertyChangeListener("name") { event ->
                            if (node.armed && event.newValue == "owned" && !node.fired) {
                                node.fired = true
                                node.requireNode().declareNameOnly("owned")
                            }
                        }.then(StagedPropertyDeclaration(node, "owned", declaresDelegate = true)),
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        awaitIdle()
        assertEquals("delegated", label.toolTipText)
        node.armed = true

        label.isOpaque = !label.isOpaque

        assertEquals(true, node.fired, "the listener queued its replacement during the replay")
        assertEquals("delegated", label.toolTipText)
    }

    @Test
    fun aListenerReleaseReplaysLaterWritersOfOtherPropertiesWrittenByAnEarlierDeclaration() = runComposeSwingTest {
        val node = Holder()
        val foreground =
            ComponentPropertyDescriptor<JLabel, Color?>(
                name = "foreground",
                read = { if (it.isForegroundSet) it.foreground else null },
                write = { label, color -> label.foreground = color },
            )
        val earlier =
            ComponentPropertyFixtures.Declare(
                listOf(
                    ComponentProperty(ComponentPropertyFixtures.ToolTipText, "earlier"),
                    ComponentProperty(foreground, Color.RED),
                ),
            )
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier
                        .then(earlier)
                        .then(OpaqueReplayer)
                        .propertyChangeListener("name") { event ->
                            if (node.armed && event.newValue == "owned" && !node.fired) {
                                node.fired = true
                                node.requireNode().declareNameOnly("owned")
                            }
                        }.then(StagedPropertyDeclaration(node, "owned", declaresDelegate = true))
                        .property(foreground, Color.BLUE),
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        awaitIdle()
        assertEquals("delegated", label.toolTipText)
        assertEquals(Color.BLUE, label.foreground)
        var replayedRed = false
        label.addPropertyChangeListener("foreground") { event ->
            if (event.newValue == Color.RED) replayedRed = true
        }
        node.armed = true

        label.isOpaque = !label.isOpaque
        awaitIdle()

        assertTrue(replayedRed, "the release replayed the earlier foreground declaration")
        assertEquals("delegated", label.toolTipText)
        assertEquals(Color.BLUE, label.foreground)
    }

    @Test
    internal fun aListenerReleasePreservesForegroundWhenTheEarlierDelegatorOnlyReplaysItsTooltip() =
        runComposeSwingTest {
            val node = Holder()
            val foreground =
                ComponentPropertyDescriptor<JLabel, Color?>(
                    name = "foreground",
                    read = { if (it.isForegroundSet) it.foreground else null },
                    write = { label, color -> label.foreground = color },
                )
            setContent {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier
                            .then(ForegroundAndTooltip)
                            .then(OpaqueReplayer)
                            .propertyChangeListener("name") { event ->
                                if (node.armed && event.newValue == "owned" && !node.fired) {
                                    node.fired = true
                                    node.requireNode().declareNameOnly("owned")
                                }
                            }.then(StagedPropertyDeclaration(node, "owned", declaresDelegate = true))
                            .property(foreground, Color.BLUE),
                )
            }
            val label = onNodeOfType<JLabel>().fetch<JLabel>()
            awaitIdle()
            assertEquals(Color.BLUE, label.foreground)
            assertEquals("delegated", label.toolTipText)
            var replayedTooltip = false
            label.addPropertyChangeListener(JComponent.TOOL_TIP_TEXT_KEY) { event ->
                if (event.newValue == "earlier") replayedTooltip = true
            }
            node.armed = true

            label.foreground = Color.GREEN
            label.isOpaque = !label.isOpaque
            awaitIdle()

            assertTrue(replayedTooltip, "the release replayed the earlier tooltip declaration")
            assertEquals("delegated", label.toolTipText)
            assertEquals(Color.GREEN, label.foreground)
        }

    private data object ForegroundAndTooltip : SwingModifier.NodeElement<JLabel, ForegroundAndTooltipNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "foregroundAndTooltip"
        override val heldProperties: Set<String> get() = setOf("foreground")
        override val restores: RestorePolicy get() = RestorePolicy.None

        override fun create(): ForegroundAndTooltipNode = ForegroundAndTooltipNode()

        override fun update(node: ForegroundAndTooltipNode) {
            node.component.foreground = Color.RED
            node.declareTooltip()
        }
    }

    private class ForegroundAndTooltipNode : DelegatingNode<JLabel>() {
        fun declareTooltip() =
            declareProperties(listOf(ComponentProperty(ComponentPropertyFixtures.ToolTipText, "earlier")))
    }

    private data object OpaqueReplayer : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "opaqueReplayer"
        override val heldProperties: Set<String> get() = setOf("name")
        override val rewriteOn: List<String> get() = listOf("opaque")
        override val restores: RestorePolicy get() = RestorePolicy.None

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) {
            node.component.name = "source"
        }
    }

    private data object ForegroundReplayer : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "replayer"
        override val heldProperties: Set<String> get() = setOf("name")
        override val rewriteOn: List<String> get() = listOf("foreground")
        override val restores: RestorePolicy get() = RestorePolicy.None

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) {
            node.component.name = "source"
        }
    }

    private data object TooltipWriter : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "tooltipWriter"
        override val heldProperties: Set<String> get() = setOf("toolTipText")
        override val restores: RestorePolicy get() = RestorePolicy.None

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) {
            node.component.toolTipText = "delegated"
        }
    }

    private class Holder {
        var node: StagedPropertyDeclarationNode? = null
        var fired = false
        var armed = false

        fun requireNode(): StagedPropertyDeclarationNode = checkNotNull(node)
    }

    private data class StagedPropertyDeclaration(
        val holder: Holder,
        val value: String = "outer",
        val declaresDelegate: Boolean = false,
    ) : SwingModifier.NodeElement<JLabel, StagedPropertyDeclarationNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = if (declaresDelegate) setOf("name") else emptySet()
        override val name: String get() = "stager"

        override fun create(): StagedPropertyDeclarationNode = StagedPropertyDeclarationNode().also { holder.node = it }

        override fun update(node: StagedPropertyDeclarationNode) {
            node.declareNow(listOf(value, if (declaresDelegate) "inner" else value))
            if (declaresDelegate) node.addDelegateOnce()
        }
    }

    private class StagedPropertyDeclarationNode : DelegatingNode<JLabel>() {
        private var delegated = false

        fun addDelegateOnce() {
            if (delegated) return
            delegated = true
            delegate(TooltipWriter)
        }

        fun declareNameOnly(value: String) = declareProperties(
            listOf(ComponentProperty(ComponentPropertyFixtures.Name, value)),
        )

        fun declareNow(values: List<String>) = declareProperties(
            listOf(
                ComponentProperty(ComponentPropertyFixtures.Name, values[0]),
                ComponentProperty(ComponentProperties.toolTipText, values[1]),
            ),
        )
    }
}
