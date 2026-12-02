// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.style.InsetLayout
import org.jetbrains.compose.swing.style.InsetNode
import org.jetbrains.compose.swing.style.InsetProperty
import org.jetbrains.compose.swing.style.PlainProbe
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** A node's delegated layout reaches the measuring parent however the modifier that declares the delegator changed. */
class DelegatedLayoutCollectionTest {
    @Test
    fun aStyleWithoutANodeBetweenAStyleAndAnActiveElementKeepsTheStylesLayout() = runComposeSwingTest {
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier
                            .styleable(PlainProbe) { InsetProperty.provide(4) }
                            .styleable(PlainProbe, SwingStyle)
                            .testTag("tagged"),
                )
            }
        }

        onNodeOfType<JLabel>().assertProperty(listOf(4)) { layout.amountsOf(this) }
    }

    @Test
    fun aLayoutDelegateAddedWhileANodeMovesReachesTheDestination() = runComposeSwingTest {
        var attaches = 0
        val host = LayoutHost(attached = { if (++attaches == 2) add(InsetNode(4)) })
        val second = InsetLayout()
        var moved by mutableStateOf(false)
        val content =
            movableContentOf {
                SwingNode(factory = { JLabel() }, modifier = SwingModifier then DeclaredNode(host))
            }
        setContent {
            val context = rememberCompositionContext()
            NestedContentHost(parent = context) { SwingNode(factory = { JPanel() }) { if (!moved) content() } }
            NestedContentHost(parent = context) { SwingNode(factory = { JPanel(second) }) { if (moved) content() } }
        }
        awaitIdle()

        moved = true
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(listOf(4)) { second.amountsOf(this) }
    }

    @Test
    fun aLayoutDelegateAddedOutsideAnUpdateAfterAFailedUpdateReachesTheParent() = runComposeSwingTest {
        val layout = InsetLayout()
        val host = LayoutHost()
        var failing by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier = SwingModifier then DeclaredNode(host) then FailingUpdate(failing),
                )
            }
        }
        awaitIdle()

        failing = true
        assertFailsWith<IllegalStateException> { awaitIdle() }
        host.add(InsetNode(4))

        onNodeOfType<JLabel>().assertProperty(listOf(4)) { layout.amountsOf(this) }
    }

    @Test
    fun aDemandlessSiblingDoesNotHideAStylesLayout() = runComposeSwingTest {
        val layout = InsetLayout()
        var show by mutableStateOf(false)
        var needed by mutableStateOf(true)
        var tag by mutableStateOf(0)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier
                            .styleable(PlainProbe) { if (show) InsetProperty.provide(4) }
                            .then(DemandElement(needed, tag))
                            .styleable(PlainProbe, SwingStyle),
                )
            }
        }
        awaitIdle()
        needed = false
        awaitIdle()
        tag = 1
        awaitIdle()

        show = true
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(listOf(4)) { layout.amountsOf(this) }
    }
}

private fun RecordingMeasurementLayout.amountsOf(component: Component): List<Int> =
    elementsOf(component).filterIsInstance<InsetNode>().map { it.amount }

private class LayoutHost(
    private val attached: LayoutHost.() -> Unit = {},
) : DelegatingNode<JLabel>() {
    fun <N : SwingModifier.Node> add(node: N): N = delegate(node)

    override fun onAttach() = attached(this)
}

private data class DeclaredNode(
    private val node: SwingModifier.ComponentNode<JLabel>,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): SwingModifier.ComponentNode<JLabel> = node

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit

    override val declaredValues: Map<String, Any?> get() = mapOf("node" to node)
}

/** A node element whose demand ends while a style below it still declares a layout. */
private data class DemandElement(
    val needed: Boolean,
    val tag: Int,
) : SwingModifier.NodeElement<JLabel, DemandElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val declaredValues: Map<String, Any?> get() = mapOf("needed" to needed, "tag" to tag)

    override fun NodeAttachScope.needsNode(): Boolean = needed

    override fun create(): Node = Node()

    override fun update(node: Node) = Unit

    class Node : SwingModifier.ComponentNode<JLabel>()
}

/** A node element whose update throws while [failing]. */
private data class FailingUpdate(
    val failing: Boolean,
) : SwingModifier.NodeElement<JLabel, FailingUpdate.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val declaredValues: Map<String, Any?> get() = mapOf("failing" to failing)

    override fun create(): Node = Node()

    override fun update(node: Node) = check(!failing) { "the update failed" }

    class Node : SwingModifier.ComponentNode<JLabel>()
}
