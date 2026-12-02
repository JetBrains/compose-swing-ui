// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import io.mockk.every
import io.mockk.mockk
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.layout.MeasurementLayoutManager
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import java.beans.PropertyChangeListener
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame

class TraversalRecordRemovalTest {
    @Test
    fun aStandaloneLayoutUpdateKeepsTheLaterLayoutDelegateNearest() = runComposeSwingTest {
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                SwingNode(
                    factory = { JPanel().apply { name = "initial" } },
                    modifier = SwingModifier then LayoutProviderDelegatorElement,
                ) {
                    Label("child", modifier = SwingModifier then receiverElement)
                }
            }
        }
        awaitIdle()

        val layout = assertIs<LayoutProviderNode>(receiver.findNearestAncestor(DELEGATE_TRAVERSAL_KEY))
        assertEquals("initial", layout.text)

        onNodeWithName("initial").fetch().name = "updated"
        awaitIdle()

        assertSame(layout, receiver.findNearestAncestor(DELEGATE_TRAVERSAL_KEY))
        assertEquals("updated", layout.text)
    }

    @Test
    fun aStandaloneEmptyLayoutDeclarationKeepsTheLaterComponentDelegateNearest() = runComposeSwingTest {
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                SwingNode(
                    factory = { JPanel().apply { name = "initial" } },
                    modifier = SwingModifier then ClearingDelegatorElement(),
                ) {
                    Label("child", modifier = SwingModifier then receiverElement)
                }
            }
        }
        awaitIdle()
        assertIs<ProbeLayoutNode>(receiver.findNearestAncestor(PROBE_TRAVERSAL_KEY))

        onNodeWithName("initial").fetch().name = "cleared"
        awaitIdle()

        val nearest = assertIs<ProbeComponentNode>(receiver.findNearestAncestor(PROBE_TRAVERSAL_KEY))
        assertEquals("two", nearest.text)
        val remaining = mutableListOf<String>()
        receiver.traverseAncestors(PROBE_TRAVERSAL_KEY) {
            remaining += assertIs<ProbeComponentNode>(it).text
            true
        }
        assertEquals(listOf("two", "one"), remaining)
    }

    @Test
    fun aVisitorClearingTheVisitedLayoutRecordLeavesTheRemainingRecordsVisitedOnce() = runComposeSwingTest {
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                SwingNode(
                    factory = { JPanel().apply { name = "initial" } },
                    modifier = SwingModifier then ClearingDelegatorElement(),
                ) {
                    Label("child", modifier = SwingModifier then receiverElement)
                }
            }
        }
        awaitIdle()
        val panel = onNodeWithName("initial").fetch()

        val visited = mutableListOf<String>()
        receiver.traverseAncestors(PROBE_TRAVERSAL_KEY) {
            val text = (it as? ProbeComponentNode)?.text ?: "layout"
            visited += text
            if (text == "layout") panel.name = "cleared"
            true
        }

        assertEquals(listOf("layout", "two", "one"), visited)
    }

    @Test
    fun aVisitorClearingAnEarlierLayoutRecordVisitsEachRemainingRecordOnce() = runComposeSwingTest {
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                SwingNode(
                    factory = { JPanel().apply { name = "initial" } },
                    modifier = SwingModifier then ClearingDelegatorElement(layoutFirst = true),
                ) {
                    Label("child", modifier = SwingModifier then receiverElement)
                }
            }
        }
        awaitIdle()
        val panel = onNodeWithName("initial").fetch()

        val visited = mutableListOf<String>()
        receiver.traverseAncestors(PROBE_TRAVERSAL_KEY) {
            val text = assertIs<ProbeComponentNode>(it).text
            visited += text
            if (text == "two") panel.name = "cleared"
            true
        }

        assertEquals(listOf("two", "one"), visited)
    }

    @Test
    fun aVisitorRemovingTheVisitedRecordAndAnEarlierOneVisitsEachSurvivorOnce() = runComposeSwingTest {
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            SwingNode(
                factory = { JPanel().apply { name = "initial" } },
                modifier = SwingModifier then ReplacingDelegatorElement(listOf("two", "four")),
            ) {
                Label("child", modifier = SwingModifier then receiverElement)
            }
        }
        awaitIdle()
        val panel = onNodeWithName("initial").fetch()

        val visited = mutableListOf<String>()
        receiver.traverseAncestors(PROBE_TRAVERSAL_KEY) {
            val text = assertIs<ProbeComponentNode>(it).text
            visited += text
            if (text == "three") panel.name = "replaced"
            true
        }

        assertEquals(listOf("four", "three", "two"), visited)
    }

    @Test
    fun aVisitorReplacingTheVisitedRecordWithAnEarlierInsertionSkipsTheNewRecord() = runComposeSwingTest {
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            SwingNode(
                factory = { JPanel().apply { name = "initial" } },
                modifier = SwingModifier then ReplacingDelegatorElement(listOf("one", "inserted", "two", "four")),
            ) {
                Label("child", modifier = SwingModifier then receiverElement)
            }
        }
        awaitIdle()
        val panel = onNodeWithName("initial").fetch()

        val visited = mutableListOf<String>()
        val nested = mutableListOf<String>()
        receiver.traverseAncestors(PROBE_TRAVERSAL_KEY) {
            val text = assertIs<ProbeComponentNode>(it).text
            visited += text
            if (text == "three") {
                panel.name = "replaced"
                receiver.traverseAncestors(PROBE_TRAVERSAL_KEY) { record ->
                    nested += assertIs<ProbeComponentNode>(record).text
                    true
                }
            }
            true
        }

        assertEquals(listOf("four", "three", "two", "one"), visited)
        assertEquals(listOf("four", "two", "inserted", "one"), nested)
    }

    @Test
    fun theParentLayoutCallbackFindsTheSurvivorAfterAReplacementFailsToAttach() = runComposeSwingTest {
        var receiver: ObservedCallbackNode? = null
        val receiverElement = ObservedCallbackElement { receiver = this }
        val nearestAtHandoff = mutableListOf<TraversableNode?>()
        val layout = mockk<MeasurementLayoutManager>(relaxed = true)
        every { layout.declareComponentLayout(any(), any(), any()) } answers {
            receiver?.let { observed -> nearestAtHandoff += observed.findNearestAncestor(PROBE_TRAVERSAL_KEY) }
        }
        every { layout.preferredLayoutSize(any()) } answers { Dimension() }
        every { layout.minimumLayoutSize(any()) } answers { Dimension() }
        every { layout.maximumLayoutSize(any()) } answers { Dimension(Int.MAX_VALUE, Int.MAX_VALUE) }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JPanel().apply { name = "initial" } },
                    modifier = SwingModifier then FailingReplacementDelegatorElement,
                ) {
                    Label("child", modifier = SwingModifier then receiverElement)
                }
            }
        }
        awaitIdle()
        val child = checkNotNull(receiver)
        assertIs<ProbeLayoutNode>(child.findNearestAncestor(PROBE_TRAVERSAL_KEY))
        nearestAtHandoff.clear()

        val failure =
            assertFailsWith<UnsupportedOperationException> {
                onNodeWithName("initial").fetch().name = "replaced"
            }

        assertEquals("attach refused", failure.message)
        assertEquals("surviving", assertIs<ProbeComponentNode>(nearestAtHandoff.single()).text)
    }
}

private const val PROBE_TRAVERSAL_KEY = "probe-matching"

private data class ClearingDelegatorElement(
    val layoutFirst: Boolean = false,
) : SwingModifier.NodeElement<JPanel, ClearingDelegatorNode>() {
    override val name: String get() = "clearingDelegator"
    override val declaredValues: Map<String, Any?> get() = mapOf("layoutFirst" to layoutFirst)
    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): ClearingDelegatorNode = ClearingDelegatorNode(layoutFirst)

    override fun update(node: ClearingDelegatorNode) = Unit
}

private class ClearingDelegatorNode(
    private val layoutFirst: Boolean,
) : DelegatingNode<JPanel>() {
    private val listener = PropertyChangeListener { declareLayoutElements(emptyList()) }

    override fun onAttach() {
        if (layoutFirst) declareLayoutElements(listOf(ProbeLayoutElement))
        delegate(ProbeComponentElement("one"))
        delegate(ProbeComponentElement("two"))
        if (!layoutFirst) declareLayoutElements(listOf(ProbeLayoutElement))
        component.addPropertyChangeListener("name", listener)
    }

    override fun onDetach() {
        component.removePropertyChangeListener("name", listener)
    }
}

private data class ReplacingDelegatorElement(
    val replacement: List<String>,
) : SwingModifier.NodeElement<JPanel, ReplacingDelegatorNode>() {
    override val name: String get() = "replacingDelegator"
    override val declaredValues: Map<String, Any?> get() = mapOf("replacement" to replacement)
    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): ReplacingDelegatorNode = ReplacingDelegatorNode(replacement)

    override fun update(node: ReplacingDelegatorNode) = Unit
}

private class ReplacingDelegatorNode(
    replacement: List<String>,
) : DelegatingNode<JPanel>() {
    private val listener =
        PropertyChangeListener {
            declareElements(replacement.map(::ProbeComponentElement))
        }

    override fun onAttach() {
        declareElements(listOf("one", "two", "three", "four").map(::ProbeComponentElement))
        component.addPropertyChangeListener("name", listener)
    }

    override fun onDetach() {
        component.removePropertyChangeListener("name", listener)
    }
}

private data object FailingReplacementDelegatorElement :
    SwingModifier.NodeElement<JPanel, FailingReplacementDelegatorNode>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): FailingReplacementDelegatorNode = FailingReplacementDelegatorNode()

    override fun update(node: FailingReplacementDelegatorNode) = Unit
}

private class FailingReplacementDelegatorNode : DelegatingNode<JPanel>() {
    private val listener = PropertyChangeListener { declareLayoutElements(listOf(RefusedLayoutElement)) }

    override fun onAttach() {
        delegate(ProbeComponentElement("surviving"))
        declareLayoutElements(listOf(ProbeLayoutElement))
        component.addPropertyChangeListener("name", listener)
    }

    override fun onDetach() {
        component.removePropertyChangeListener("name", listener)
    }
}

private data class ProbeComponentElement(
    val text: String,
) : SwingModifier.NodeElement<JPanel, ProbeComponentNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("text" to text)

    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val key: Any get() = text
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): ProbeComponentNode = ProbeComponentNode(text)

    override fun update(node: ProbeComponentNode) = Unit
}

private class ProbeComponentNode(
    val text: String,
) : SwingModifier.ComponentNode<JPanel>(),
    TraversableNode {
    override val traverseKey: String get() = PROBE_TRAVERSAL_KEY
}

private data object ProbeLayoutElement : ParentLayoutNodeElement<ProbeLayoutNode>() {
    override val parentProtocol: ParentProtocol<*> get() = MeasuringProtocol

    override fun create(): ProbeLayoutNode = ProbeLayoutNode()

    override fun update(node: ProbeLayoutNode) = Unit
}

private class ProbeLayoutNode :
    ParentLayoutNode(),
    TraversableNode {
    override val parentProtocol: ParentProtocol<*> get() = MeasuringProtocol
    override val traverseKey: String get() = PROBE_TRAVERSAL_KEY
}

private data object RefusedLayoutElement : ParentLayoutNodeElement<RefusedLayoutNode>() {
    override val parentProtocol: ParentProtocol<*> get() = MeasuringProtocol

    override fun create(): RefusedLayoutNode = RefusedLayoutNode()

    override fun update(node: RefusedLayoutNode) = Unit
}

private class RefusedLayoutNode :
    ParentLayoutNode(),
    TraversableNode {
    override val parentProtocol: ParentProtocol<*> get() = MeasuringProtocol
    override val traverseKey: String get() = PROBE_TRAVERSAL_KEY

    override fun onAttach(): Unit = throw UnsupportedOperationException("attach refused")
}

private data object LayoutProviderDelegatorElement : SwingModifier.NodeElement<JPanel, LayoutProviderDelegatorNode>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): LayoutProviderDelegatorNode = LayoutProviderDelegatorNode()

    override fun update(node: LayoutProviderDelegatorNode) = Unit
}

private class LayoutProviderDelegatorNode : DelegatingNode<JPanel>() {
    private val listener = PropertyChangeListener { declareLayout() }

    override fun onAttach() {
        delegate(AdditiveTextProviderElement("component"))
        declareLayout()
        component.addPropertyChangeListener("name", listener)
    }

    override fun onDetach() {
        component.removePropertyChangeListener("name", listener)
    }

    private fun declareLayout() {
        declareLayoutElements(listOf(LayoutProviderElement(component.name)))
    }
}

private data class LayoutProviderElement(
    val text: String,
) : ParentLayoutNodeElement<LayoutProviderNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("text" to text)

    override val parentProtocol: ParentProtocol<*> get() = MeasuringProtocol

    override fun create(): LayoutProviderNode = LayoutProviderNode(text)

    override fun update(node: LayoutProviderNode) {
        node.text = text
    }
}

private class LayoutProviderNode(
    var text: String,
) : ParentLayoutNode(),
    TraversableNode {
    override val parentProtocol: ParentProtocol<*> get() = MeasuringProtocol
    override val traverseKey: String get() = DELEGATE_TRAVERSAL_KEY
}
