// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.modifier.layout.layoutConstraint
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.BorderLayout
import java.awt.Container
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * [reconcileWithChildren] and [ReconcileWithChildrenScope.restoreDeclaredPlacement] - the public
 * mechanism that replaced the internal `settleWithChildren` and `ToolBar`'s own reach into
 * `ParentDeclaration`.
 */
class ReconcileWithChildrenTest {
    @Test
    fun multipleReconcileWithChildrenRegistrationsRunForTheSameNode() = runComposeSwingTest {
        val events = mutableListOf<String>()
        var tick by mutableIntStateOf(0)
        setContent {
            Panel(PanelLayout.Border()) {
                SwingNode(
                    factory = { JLabel("reconciled") },
                    update = {
                        tick
                        reconcileWithChildren { events += "first" }
                        reconcileWithChildren { events += "second" }
                    },
                )
            }
        }

        events.clear()
        tick++
        awaitIdle()

        assertEquals(listOf("first", "second"), events)
    }

    @Test
    fun subsequentRecompositionReplacesPriorPassChildSettle() = runComposeSwingTest {
        val events = mutableListOf<String>()
        var mode by mutableStateOf("initial")
        var childCount by mutableIntStateOf(1)
        setContent {
            Panel(PanelLayout.Border()) {
                val declaredMode = mode
                SwingNode(
                    factory = { JPanel() },
                    update = {
                        reconcileWithChildren { events += declaredMode }
                    },
                ) {
                    repeat(childCount) { index ->
                        Label("child-$index")
                    }
                }
            }
        }

        events.clear()
        mode = "updated"
        childCount = 2
        awaitIdle()

        assertEquals(listOf("updated"), events)
    }

    @Test
    fun reconcilesRefreshedChildPropertiesWhenInsertingASibling() = runComposeSwingTest {
        var childName by mutableStateOf("initial")
        var showSibling by mutableStateOf(false)
        val settledNames = mutableListOf<List<String?>>()
        setContent {
            CompositionLocalProvider(LocalChildName provides childName) {
                SwingNode(
                    factory = { JPanel() },
                    update = {
                        reconcileWithChildren { settledNames += component.components.map { it.name } }
                    },
                ) {
                    SwingNode(factory = { JLabel("first") }, modifier = NameFromLocalElement)
                    if (showSibling) {
                        Label("second", modifier = SwingModifier.name("sibling"))
                    }
                }
            }
        }
        assertEquals(listOf("initial"), settledNames.lastOrNull())
        settledNames.clear()

        Snapshot.withMutableSnapshot {
            childName = "updated"
            showSibling = true
        }
        awaitIdle()

        onNodeWithText("first").assertProperty("updated") { name }
        assertEquals(listOf("updated", "sibling"), settledNames.lastOrNull())
    }

    @Test
    fun reconcilesRefreshedChildPropertiesWhenAnotherPanelsGroupConstraintChanges() = runComposeSwingTest {
        var childName by mutableStateOf("initial")
        var showSibling by mutableStateOf(false)
        var constraint by mutableStateOf(BorderLayout.NORTH)
        val settledNames = mutableListOf<List<String?>>()
        setContent {
            CompositionLocalProvider(LocalChildName provides childName) {
                SwingNode(
                    factory = { JPanel() },
                    update = {
                        reconcileWithChildren { settledNames += component.components.map { it.name } }
                    },
                ) {
                    SwingNode(factory = { JLabel("first") }, modifier = NameFromLocalElement)
                    if (showSibling) {
                        Label("second", modifier = SwingModifier.name("sibling"))
                    }
                }
            }
            SwingNode(factory = { JPanel(BorderLayout()) }) {
                VirtualSwingNode(SwingModifier.layoutConstraint(constraint)) {
                    Label("group child")
                }
            }
        }
        assertEquals(listOf("initial"), settledNames.lastOrNull())
        settledNames.clear()

        Snapshot.withMutableSnapshot {
            childName = "updated"
            showSibling = true
            constraint = BorderLayout.SOUTH
        }
        awaitIdle()

        onNodeWithText("first").assertProperty("updated") { name }
        onNodeWithText("group child").assertProperty(BorderLayout.SOUTH) {
            assertIs<BorderLayout>(parent.layout).getConstraints(this)
        }
        assertEquals(listOf<List<String?>>(listOf("updated", "sibling")), settledNames)
    }

    @Test
    fun unrelatedGroupChangeLeavesChildSettlementVisibleToAnEarlierSideEffect() = runComposeSwingTest {
        var childCount by mutableIntStateOf(1)
        var constraint by mutableStateOf(BorderLayout.NORTH)
        var firstPanel: JPanel? = null
        var observedName: String? = null
        setContent {
            val count = childCount
            SwingNode(
                factory = { JPanel() },
                update = {
                    reconcileWithChildren {
                        firstPanel = component
                        component.name = component.componentCount.toString()
                    }
                },
            ) {
                repeat(count) { index -> Label("child-$index") }
            }
            SideEffect { observedName = checkNotNull(firstPanel).name }
            SwingNode(factory = { JPanel(BorderLayout()) }) {
                VirtualSwingNode(SwingModifier.layoutConstraint(constraint)) {
                    Label("group child")
                }
            }
        }
        assertEquals("1", observedName)

        Snapshot.withMutableSnapshot {
            childCount = 2
            constraint = BorderLayout.SOUTH
        }
        awaitIdle()

        assertEquals("2", observedName)
        onNodeWithText("group child").assertProperty(BorderLayout.SOUTH) {
            assertIs<BorderLayout>(parent.layout).getConstraints(this)
        }
    }

    @Test
    fun restoreDeclaredPlacementPutsTheComponentBackUnderItsDeclaredRegion() = runComposeSwingTest {
        var tick by mutableIntStateOf(0)
        setContent {
            Panel(PanelLayout.Border()) {
                SwingNode(
                    factory = { JLabel("moved") },
                    modifier = SwingModifier.north(),
                    update = {
                        tick
                        reconcileWithChildren { restoreDeclaredPlacement() }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        val panel = label.parent as Container
        val layout = panel.layout as BorderLayout
        assertSame(label, layout.getLayoutComponent(BorderLayout.NORTH), "the label starts in its declared region")

        // Something outside the composition - a look and feel docking a bar under another region, say -
        // moves the component, bypassing the applier entirely.
        panel.remove(label)
        panel.add(label, BorderLayout.SOUTH)
        assertSame(
            label,
            layout.getLayoutComponent(BorderLayout.SOUTH),
            "the move landed the label in the new region",
        )
        assertNull(layout.getLayoutComponent(BorderLayout.NORTH), "the move vacated the declared region")

        // The next pass that reconciles this node calls restoreDeclaredPlacement, which is the first
        // point where the runtime is in a position to put the component back.
        tick++
        awaitIdle()

        assertSame(
            label,
            layout.getLayoutComponent(BorderLayout.NORTH),
            "restoreDeclaredPlacement should undo the move",
        )
        assertNull(
            layout.getLayoutComponent(BorderLayout.SOUTH),
            "the region taken outside the composition should be vacated",
        )
    }

    @Test
    fun restoreDeclaredPlacementLeavesTheComponentAloneWhenItStandsInAnotherParent() = runComposeSwingTest {
        var tick by mutableIntStateOf(0)
        setContent {
            Panel(PanelLayout.Border()) {
                SwingNode(
                    factory = { JLabel("moved") },
                    modifier = SwingModifier.north(),
                    update = {
                        tick
                        reconcileWithChildren { restoreDeclaredPlacement() }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        val panel = label.parent as Container
        val elsewhere = JPanel()

        // The label leaves the container the composition put it in entirely, rather than moving to
        // another region of the same one.
        panel.remove(label)
        elsewhere.add(label)
        assertSame(elsewhere, label.parent, "the label now stands in a parent the composition never put it in")

        tick++
        awaitIdle()

        assertSame(
            elsewhere,
            label.parent,
            "restoreDeclaredPlacement should do nothing for a component standing in another parent",
        )
    }

    @Test
    fun restoreDeclaredPlacementLeavesAnUnconstrainedComponentAlone() = runComposeSwingTest {
        var tick by mutableIntStateOf(0)
        setContent {
            Panel(PanelLayout.Border()) {
                SwingNode(
                    factory = { JLabel("unconstrained") },
                    update = {
                        tick
                        reconcileWithChildren { restoreDeclaredPlacement() }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        val panel = label.parent as Container
        val layout = panel.layout as BorderLayout

        panel.remove(label)
        panel.add(label, BorderLayout.SOUTH)
        assertSame(label, layout.getLayoutComponent(BorderLayout.SOUTH))

        tick++
        awaitIdle()

        assertSame(
            label,
            layout.getLayoutComponent(BorderLayout.SOUTH),
            "restoreDeclaredPlacement should do nothing for an unconstrained component",
        )
        assertNull(
            layout.getLayoutComponent(BorderLayout.CENTER),
            "the unconstrained component should remain outside the default region",
        )
    }

    private data object NameFromLocalElement : SwingModifier.NodeElement<JLabel, NameFromLocalNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "name"

        override fun create(): NameFromLocalNode = NameFromLocalNode()

        override fun update(node: NameFromLocalNode) {
            node.component.name = node.currentValueOf(LocalChildName)
        }
    }

    private class NameFromLocalNode :
        SwingModifier.ComponentNode<JLabel>(),
        CompositionLocalConsumerModifierNode {
        private var originalName: String? = null

        override fun onAttach() {
            originalName = component.name
        }

        override fun onDetach() {
            component.name = originalName
        }
    }
}

private val LocalChildName = staticCompositionLocalOf { "default" }
