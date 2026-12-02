// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.DeclaredNodesListener
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.modifier.invalidateProperties
import org.jetbrains.compose.swing.modifier.key
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertProperty
import java.awt.EventQueue
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTabbedPane
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ModifierRestoreCheckSlotLifecycleTest {
    @Test
    fun aLeftoverIsReportedWhenTheLastContributionLeaves() = runComposeSwingTest {
        var first by mutableStateOf(true)
        var second by mutableStateOf(true)
        setContent {
            val lower = if (first) SwingModifier.property(incompleteNameRestore, "first") else SwingModifier
            val upper = if (second) SwingModifier.property(incompleteNameRestore, "second") else SwingModifier
            SwingNode(factory = { JLabel("target") }, modifier = lower then upper)
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("second") { name }

        first = false
        awaitIdle()
        label.assertProperty("second") { name }

        second = false
        val failure = assertFailsWith<AssertionError> { awaitIdle() }
        assertContains(failure.message.orEmpty(), "name: found <null>, left <second>")
    }

    @Test
    fun aReacquiredSlotIsComparedWithItsNewOriginal() = runComposeSwingTest {
        var value by mutableStateOf<String?>("first")
        setContent {
            val modifier = value?.let { SwingModifier.property(incompleteNameRestore, it) } ?: SwingModifier
            SwingNode(
                factory = { JLabel("target").apply { name = "original" } },
                modifier = modifier.property(enabledProperty, false),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("first") { name }

        value = null
        awaitIdle()
        label.assertProperty("original") { name }
        label.fetch().name = "elsewhere"

        value = "second"
        awaitIdle()
        label.assertProperty("second") { name }

        value = null
        val failure = assertFailsWith<AssertionError> { awaitIdle() }
        assertContains(failure.message.orEmpty(), "name: found <elsewhere>, left <second>")
    }

    @Test
    fun aSlotRestoreReportsALeftoverBeyondItsDescriptor() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        setContent {
            val modifier = if (declared) SwingModifier.property(tabbedPaneName, "written") else SwingModifier
            SwingNode(
                factory = { JTabbedPane().apply { addTab("original", JLabel()) } },
                modifier = modifier,
            )
        }
        onNodeOfType<JTabbedPane>().assertProperty("written") { getTitleAt(0) }

        declared = false
        val failure = assertFailsWith<AssertionError> { awaitIdle() }
        assertContains(failure.message.orEmpty(), "tabTitles: found <[original]>, left <[written]>")
    }

    @Test
    fun aSlotRestoreCanFinishInTheEmptyNodeNotification() = runComposeSwingTest {
        var attached by mutableStateOf(true)
        setContent {
            if (attached) {
                SwingNode(
                    factory = {
                        TabPaneWithNodeNotification {
                            assertEquals("written", getTitleAt(0))
                            setTitleAt(0, "original")
                        }
                    },
                    modifier = SwingModifier.property(tabbedPaneName, "written"),
                )
            }
        }
        val pane = onNodeOfType<JTabbedPane>().assertProperty("written") { getTitleAt(0) }.fetch()

        attached = false
        // The departure is compared after the empty-node notification, so the repair made there is in time.
        awaitIdle()
        assertEquals("original", pane.getTitleAt(0))
    }

    @Test
    fun aSlotRestoreCanFinishAfterInvalidatingARetainedPropertyDuringNotification() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        var repaired = false
        setContent {
            val declaredName = if (declared) SwingModifier.property(tabbedPaneName, "written") else SwingModifier
            SwingNode(
                factory = {
                    TabPaneWithNodeNotification(
                        onNodes = { nodes ->
                            if (!repaired && !declared && name == null) {
                                repaired = true
                                assertEquals("written", getTitleAt(0))
                                val retained = nodes.filterIsInstance<RetainedPropertyNode>().single()
                                retained.enabled = false
                                retained.invalidateProperties()
                                setTitleAt(0, "original")
                            }
                        },
                    )
                },
                modifier = RetainedProperty then declaredName,
            )
        }
        val pane = onNodeOfType<JTabbedPane>().assertProperty("written") { getTitleAt(0) }.fetch()

        declared = false
        awaitIdle()
        assertEquals("original", pane.getTitleAt(0))
        assertFalse(pane.isEnabled)
    }

    @Test
    fun aLaterEventCannotRepairALeftoverFromTheDeparture() = runComposeSwingTest {
        var context: CompositionContext? = null
        setContent { context = rememberCompositionContext() }
        val mounted =
            JPanel().setContent(parent = checkNotNull(context)) {
                SwingNode(
                    factory = { TabPaneWithNodeNotification { assertEquals("written", getTitleAt(0)) } },
                    modifier = SwingModifier.property(tabbedPaneName, "written"),
                )
            }
        awaitIdle()
        val pane = onNodeOfType<JTabbedPane>().assertProperty("written") { getTitleAt(0) }.fetch()

        mounted.dispose()
        EventQueue.invokeLater { pane.setTitleAt(0, "original") }
        val failure = assertFailsWith<AssertionError> { awaitEventsDelivered() }
        assertContains(failure.message.orEmpty(), "tabTitles: found <[original]>, left <[written]>")
        assertEquals("original", pane.getTitleAt(0))
    }

    @Test
    fun replacingAKeyedClientPropertyKeepsItsLaterWrite() = runComposeSwingTest {
        var revision by mutableStateOf(0)
        var declared by mutableStateOf(true)
        setContent {
            val modifier =
                if (declared) SwingModifier.key(revision).clientProperty("k", "declared") else SwingModifier
            SwingNode(
                factory = { JLabel("target").apply { putClientProperty("k", "original") } },
                modifier = modifier,
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("declared") { getClientProperty("k") }

        revision++
        awaitIdle()
        label.assertProperty("declared") { getClientProperty("k") }

        declared = false
        awaitIdle()
        label.assertProperty("original") { getClientProperty("k") }
    }

    @Test
    fun aNoneDescriptorKeepsItsContribution() = runComposeSwingTest {
        var first by mutableStateOf(true)
        setContent {
            val lower = if (first) SwingModifier.property(installedName, "leaving") else SwingModifier
            SwingNode(
                factory = { JLabel("target") },
                modifier = lower.property(installedName, "kept"),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("kept") { name }

        first = false
        awaitIdle()
        label.assertProperty("kept") { name }
    }

    @Test
    fun aNoneDescriptorLeavesTheInstalledValueWithoutAReport() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        setContent {
            val modifier = if (declared) SwingModifier.property(installedName, "installed") else SwingModifier
            SwingNode(factory = { JLabel("target") }, modifier = modifier)
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("installed") { name }

        declared = false
        awaitIdle()
        label.assertProperty("installed") { name }
    }

    private val incompleteNameRestore =
        ComponentPropertyDescriptor<JLabel, String?>(
            "name",
            read = { it.name },
            write = { label, name -> if (name != null && name != "elsewhere") label.name = name },
        )

    private val installedName =
        ComponentPropertyDescriptor<JLabel, String?>(
            "name",
            read = { it.name },
            write = { label, name -> label.name = name },
            restores = RestorePolicy.None,
        )

    private val tabbedPaneName =
        ComponentPropertyDescriptor<JTabbedPane, String?>(
            "name",
            read = { it.name },
            write = { pane, name ->
                pane.name = name
                if (name != null) pane.setTitleAt(0, name)
            },
        )
}

private class TabPaneWithNodeNotification(
    private val onNodes: JTabbedPane.(List<SwingModifier.Node>) -> Unit = {},
    private val onEmpty: JTabbedPane.() -> Unit = {},
) : JTabbedPane(),
    DeclaredNodesListener {
    init {
        addTab("original", JLabel())
    }

    override fun onDeclaredNodesChanged(
        componentNode: SwingComponentNode<*>,
        nodes: List<SwingModifier.Node>,
    ) {
        onNodes(nodes)
        if (nodes.isEmpty()) onEmpty()
    }
}

private data object RetainedProperty : SwingModifier.NodeElement<JTabbedPane, RetainedPropertyNode>() {
    override val targetType: Class<JTabbedPane> get() = JTabbedPane::class.java

    override fun create(): RetainedPropertyNode = RetainedPropertyNode()

    override fun update(node: RetainedPropertyNode) = Unit
}

private class RetainedPropertyNode :
    SwingModifier.ComponentNode<JTabbedPane>(),
    PropertyModifierNode {
    var enabled = true

    override fun ComponentPropertyScope.applyProperties() {
        set(ComponentProperties.enabled, enabled)
    }
}
