// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.NodeAttachScope
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingComponentNodeListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.invalidateBelow
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onParent
import org.jetbrains.compose.swing.test.interaction.onSibling
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class NodeDemandObservationTest {
    @Test
    fun aDemandReadSubscribesNeitherTheOuterSnapshotNorTheComponentObserver() = runComposeSwingTest {
        val demand = mutableIntStateOf(1)
        val local = mutableIntStateOf(0)
        var snapshotReads = 0
        var notifications = 0
        lateinit var provider: DemandInvalidator.Node
        lateinit var componentNode: SwingComponentNode<*>
        setContent {
            SwingNode(factory = ::JPanel, modifier = DemandInvalidator { provider = it }) {
                SwingNode(
                    factory = { ObservingLabel { componentNode = it } },
                    modifier = ObservedDemand { demand.intValue > 0 },
                )
            }
        }
        val label = onNodeOfType<ObservingLabel>()
        label.assertProperty("attached") { text }
        Snapshot.observe(readObserver = { if (it === demand) snapshotReads++ }) {
            componentNode.observeReads({ notifications++ }) {
                local.intValue
                provider.invalidateBelow()
            }
        }
        assertEquals(0, snapshotReads)

        demand.intValue = 0
        awaitIdle()
        assertEquals(0, notifications)
        label.assertProperty("attached") { text }
        local.intValue++
        awaitIdle()
        assertEquals(1, notifications)

        provider.invalidateBelow()
        awaitIdle()
        label.assertProperty("") { text }
    }

    @Test
    fun aStandaloneInvalidationCanRecoverAfterAnInvalidDemand() = runComposeSwingTest {
        var mode = 1
        val invalidDemand = IllegalStateException("invalid descendant demand")
        lateinit var provider: DemandInvalidator.Node
        lateinit var firstNode: SwingComponentNode<*>
        lateinit var laterNode: SwingComponentNode<*>
        setContent {
            SwingNode(factory = ::JPanel, modifier = DemandInvalidator { provider = it }) {
                SwingNode(
                    factory = { ObservingLabel { firstNode = it } },
                    modifier =
                        ObservedDemand {
                            if (mode < 0) throw invalidDemand
                            mode == 1
                        },
                )
                SwingNode(
                    factory = { ObservingLabel { laterNode = it } },
                    modifier = ObservedDemand { mode == 1 },
                )
            }
        }
        awaitIdle()
        assertEquals("attached", firstNode.text())
        assertEquals("attached", laterNode.text())

        mode = -1
        val failure = assertFailsWith<IllegalStateException> { provider.invalidateBelow() }
        assertSame(invalidDemand, failure)
        assertEquals("attached", laterNode.text())

        mode = 0
        provider.invalidateBelow()
        assertEquals("", firstNode.text())
        assertEquals("", laterNode.text())
        mode = 1
        provider.invalidateBelow()
        assertEquals("attached", firstNode.text())
        assertEquals("attached", laterNode.text())
    }

    @Test
    fun aFailingDemandDoesNotLeaveALaterSiblingUnrequested() = runComposeSwingTest {
        var mode = 1
        val invalidDemand = IllegalStateException("invalid descendant demand")
        lateinit var provider: NameProvider.Node
        lateinit var laterNode: SwingComponentNode<*>
        setContent {
            SwingNode(factory = ::JPanel, modifier = NameProvider { provider = it }) {
                SwingNode(
                    factory = ::ObservingLabel,
                    modifier =
                        ObservedDemand {
                            if (mode < 0) throw invalidDemand
                            mode == 1
                        },
                )
                SwingNode(
                    factory = { ObservingLabel { laterNode = it } },
                    modifier = ObservedDemand { mode == 1 },
                )
            }
        }
        awaitIdle()
        assertEquals("attached", laterNode.text())

        mode = -1
        assertSame(invalidDemand, assertFailsWith<IllegalStateException> { provider.invalidateBelow() })

        mode = 0
        provider.declaredName = "later"
        provider.invalidateProperties()
        assertEquals("", laterNode.text())
    }

    @Test
    fun demandQueuedOnDetachSettlesBeforeParkingReleasesTheComponent() = runComposeSwingTest {
        val active = mutableStateOf(true)
        var demand = false
        lateinit var provider: DemandInvalidator.Node
        lateinit var label: ObservingLabel
        var textAtRelease: String? = null
        setContent {
            SwingNode(factory = ::JPanel, modifier = DemandInvalidator { provider = it }) {
                SwingNode(
                    factory = { ObservingLabel().apply { text = "without a node" } },
                    modifier = ObservedDemand { demand },
                )
            }
            ReusableContentHost(active = active.value) {
                SwingNode(
                    factory = ::JPanel,
                    modifier =
                        DemandInvalidator(
                            onDetach = {
                                demand = true
                                provider.invalidateBelow()
                            },
                        ),
                    onRelease = { textAtRelease = label.text },
                )
            }
        }
        awaitIdle()
        label = onNodeOfType<ObservingLabel>().fetch()
        assertEquals("without a node", label.text)

        active.value = false
        awaitIdle()

        assertEquals("attached", textAtRelease)
    }

    @Test
    fun demandQueuedByAPropertyListenerSettlesBeforeInvalidationReturns() = runComposeSwingTest {
        var demand = false
        lateinit var provider: NameProvider.Node
        setContent {
            SwingNode(
                factory = ::JPanel,
                modifier =
                    NameProvider { provider = it }.propertyChangeListener("name") { event ->
                        if (event.newValue == "active") {
                            demand = true
                            provider.invalidateBelow()
                        }
                    },
            ) {
                SwingNode(
                    factory = { ObservingLabel().apply { text = "without a node" } },
                    modifier = ObservedDemand { demand },
                )
            }
        }
        awaitIdle()
        val label = onNodeOfType<ObservingLabel>()
        label.assertTextEquals("without a node")

        provider.declaredName = "active"
        provider.invalidateProperties()

        label.assertTextEquals("attached")
    }

    @Test
    fun demandWaitsForTheOuterPropertyUpdateAcrossHolders() = runComposeSwingTest {
        val enabledDuringDemand = mutableListOf<Boolean>()
        lateinit var parent: NameProvider.Node
        lateinit var sibling: NameProvider.Node
        setContent {
            SwingNode(
                factory = { JPanel().apply { isEnabled = false } },
                modifier =
                    NameProvider { parent = it }.propertyChangeListener("name") { event ->
                        if (event.newValue == "active") {
                            parent.invalidateBelow()
                            sibling.declaredName = "updated"
                            sibling.invalidateProperties()
                        }
                    },
            ) {
                SwingNode(
                    factory = { ObservingLabel().apply { text = "without a node" } },
                    modifier =
                        ObservedDemand {
                            val enabled = parent.isAttached && parent.component.isEnabled
                            enabledDuringDemand.add(enabled)
                            enabled
                        },
                )
            }
            SwingNode(
                factory = ::JPanel,
                modifier = NameProvider { sibling = it },
            )
        }
        awaitIdle()
        val label = onNodeOfType<ObservingLabel>()
        val parentPanelNode = label.onParent()
        val siblingPanel = parentPanelNode.onSibling()
        label.assertTextEquals("without a node")
        enabledDuringDemand.clear()

        parent.declaredName = "active"
        parent.declaredEnabled = true
        parent.invalidateProperties()

        siblingPanel.assert(SwingMatcher.hasName("updated"))
        parentPanelNode.assertIsEnabled()
        label.assertTextEquals("attached")
        assertEquals(listOf(true), enabledDuringDemand)
    }
}

private data class NameProvider(
    val onCreate: (Node) -> Unit,
) : SwingModifier.NodeElement<JPanel, NameProvider.Node>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java

    override fun create(): Node = Node().also(onCreate)

    override fun update(node: Node) = Unit

    class Node :
        SwingModifier.ComponentNode<JPanel>(),
        PropertyModifierNode {
        var declaredName: String? = null
        var declaredEnabled: Boolean? = null

        override fun ComponentPropertyScope.applyProperties() {
            set(PanelName, declaredName)
            declaredEnabled?.let { set(ComponentProperties.enabled, it) }
        }
    }
}

private val PanelName =
    ComponentPropertyDescriptor<JPanel, String?>("name", { it.name }, { panel, value -> panel.name = value })

private data class DemandInvalidator(
    val onDetach: () -> Unit = {},
    val onCreate: (Node) -> Unit = {},
) : SwingModifier.NodeElement<Component, DemandInvalidator.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): Node = Node(onDetach).also(onCreate)

    override fun update(node: Node) = Unit

    class Node(
        private val onDetached: () -> Unit,
    ) : SwingModifier.ComponentNode<Component>() {
        override fun onDetach() = onDetached()
    }
}

private fun SwingComponentNode<*>.text(): String? = (component as JLabel).text

private class ObservingLabel(
    private val onAttach: (SwingComponentNode<*>) -> Unit = {},
) : JLabel(),
    SwingComponentNodeListener {
    override fun onAttached(node: SwingComponentNode<*>) = onAttach(node)

    override fun onDetached(node: SwingComponentNode<*>) = Unit
}

private data class ObservedDemand(
    val demand: () -> Boolean,
) : SwingModifier.NodeElement<ObservingLabel, ObservedDemand.Node>() {
    override val targetType: Class<ObservingLabel> get() = ObservingLabel::class.java

    override fun NodeAttachScope.needsNode(): Boolean = demand()

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.text = "attached"
    }

    class Node : SwingModifier.ComponentNode<ObservingLabel>() {
        private var original: String? = null

        override fun onAttach() {
            original = component.text
        }

        override fun onDetach() {
            component.text = original
        }
    }
}
