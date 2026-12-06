// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestMeasurementParentProtocol
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.FlowLayout
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val LocalPendingA = staticCompositionLocalOf { "a" }

class PendingDelegatorLocalRefreshLayoutTest {
    @Test
    fun aLaterParentLayoutNodeIsLaidOutAgainWhenALocalChangeLeavesAnEarlierDelegatorDeclarationsPending() =
        runComposeSwingTest {
            var value by mutableStateOf("one")
            setContent {
                CompositionLocalProvider(LocalPendingA provides value) {
                    SwingNode(factory = { JPanel(RecordingMeasurementLayout(FlowLayout())) }) {
                        SwingNode(
                            factory = { CountingLabel() },
                            modifier = SwingModifier then PendingDeclarer() then LaterLayout,
                        )
                    }
                }
            }
            val label = onNodeOfType<CountingLabel>().fetch()
            label.revalidates = 0

            value = "two"
            awaitIdle()

            assertTrue(
                label.revalidates > 0,
                "the later layout node reads a changed local, so its component revalidates",
            )
        }

    @Test
    fun aRetainedLayoutDelegateRevalidatesOnceLikeADirectLayoutNode() = runComposeSwingTest {
        var value by mutableStateOf("one")
        setContent {
            CompositionLocalProvider(LocalPendingA provides value) {
                SwingNode(factory = { JPanel(RecordingMeasurementLayout(FlowLayout())) }) {
                    SwingNode(factory = { CountingLabel() }, modifier = SwingModifier then LaterLayout)
                    SwingNode(factory = { CountingLabel() }, modifier = PendingDeclarer(withLayout = true))
                }
            }
        }
        val (direct, delegated) = onAllNodesOfType<CountingLabel>().fetchAll()
        direct.revalidates = 0
        delegated.revalidates = 0

        value = "two"
        awaitIdle()

        assertEquals(1, direct.revalidates, "direct layout node")
        assertEquals(1, delegated.revalidates, "retained layout delegate")
    }

    private class CountingLabel : JLabel() {
        var revalidates = 0

        override fun revalidate() {
            revalidates++
            super.revalidate()
        }
    }

    private data class PendingDeclarer(
        val withLayout: Boolean = false,
    ) : SwingModifier.NodeElement<JLabel, PendingDeclarerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "pendingDeclarer"

        override fun create(): PendingDeclarerNode = PendingDeclarerNode()

        override fun update(node: PendingDeclarerNode) = node.declare(withLayout)
    }

    private class PendingDeclarerNode :
        DelegatingNode<JLabel>(),
        CompositionLocalConsumerModifierNode {
        fun declare(withLayout: Boolean) {
            declareElements(listOf(LocalValueMarker(currentValueOf(LocalPendingA))))
            if (withLayout) declareLayoutElements(listOf(LaterLayout))
        }
    }

    private data class LocalValueMarker(
        val value: String,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val additive: Boolean get() = true
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "marker"

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }

    private data object LaterLayout : ParentLayoutNodeElement<LayoutNode>() {
        override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

        override fun create(): LayoutNode = LayoutNode()

        override fun update(node: LayoutNode) = Unit
    }

    private class LayoutNode :
        ParentLayoutNode(),
        CompositionLocalConsumerModifierNode {
        override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

        override fun onAttach() {
            currentValueOf(LocalPendingA)
        }
    }
}
