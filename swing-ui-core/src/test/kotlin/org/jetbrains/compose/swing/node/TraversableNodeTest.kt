// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TraversableNodeTest {
    @Test
    fun theFirstProviderDoesNotInvalidateAnObservedTraversal() = runComposeSwingTest {
        var provided by mutableStateOf(false)
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        val notifications = mutableListOf<ObservedCallbackNode>()
        setContent {
            Panel(modifier = if (provided) SwingModifier.provider("first") else SwingModifier) {
                Label("child", modifier = SwingModifier then receiverElement)
            }
        }
        receiver.observeReads({ notifications += it }) {
            assertNull(receiver.findNearestAncestor("matching"))
        }

        provided = true
        awaitIdle()

        assertEquals("first", (receiver.findNearestAncestor("matching") as? TextProviderNode)?.text)
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun movingBetweenProvidersDoesNotInvalidateAnObservedTraversal() = runComposeSwingTest {
        var moved by mutableStateOf(false)
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            val child = remember { movableContentOf { Label("child", modifier = SwingModifier then receiverElement) } }
            Panel(modifier = SwingModifier.provider("source")) { if (!moved) child() }
            Panel(modifier = SwingModifier.provider("target")) { if (moved) child() }
        }
        val originalReceiver = receiver
        val source = originalReceiver.findNearestAncestor("matching") as TextProviderNode
        val notifications = mutableListOf<ObservedCallbackNode>()
        originalReceiver.observeReads({ notifications += it }) {
            assertEquals("source", (originalReceiver.findNearestAncestor("matching") as? TextProviderNode)?.text)
        }

        moved = true
        awaitIdle()

        assertEquals("target", (originalReceiver.findNearestAncestor("matching") as? TextProviderNode)?.text)
        assertTrue(notifications.isEmpty())

        source.text = "updated source"
        awaitIdle()

        assertEquals(1, notifications.size)
    }

    @Test
    fun aSnapshotReadFromTheFoundAncestorInvalidatesTheObserver() = runComposeSwingTest {
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            Panel(modifier = SwingModifier.provider("first")) {
                Label("child", modifier = SwingModifier then receiverElement)
            }
        }
        val provider = receiver.findNearestAncestor("matching") as TextProviderNode
        val seen = mutableListOf<String>()
        receiver.observeReads({ seen += (it.findNearestAncestor("matching") as TextProviderNode).text }) {
            assertEquals("first", (receiver.findNearestAncestor("matching") as TextProviderNode).text)
        }

        provider.text = "second"
        awaitIdle()

        assertEquals(listOf("second"), seen)
    }

    @Test
    fun movingAnAncestorWithNoMatchingKeyInTheCompositionDoesNotInvalidateTraversal() = runComposeSwingTest {
        var moved by mutableStateOf(false)
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            val group =
                remember {
                    movableContentOf { Panel { Label("child", modifier = SwingModifier then receiverElement) } }
                }
            SwingNode(factory = { JPanel().apply { name = "source" } }) {
                if (!moved) group()
            }
            SwingNode(factory = { JPanel().apply { name = "target" } }) {
                if (moved) group()
            }
        }
        onNodeWithText("child").assertProperty("source") { parent.parent.name }
        val notifications = mutableListOf<ObservedCallbackNode>()
        receiver.observeReads({ notifications += it }) {
            assertNull(receiver.findNearestAncestor("matching"))
        }

        moved = true
        awaitIdle()

        onNodeWithText("child").assertProperty("target") { parent.parent.name }
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun insertingAndRemovingANearerProviderDoesNotInvalidateAnObservedTraversal() = runComposeSwingTest {
        var near by mutableStateOf(false)
        var unrelated by mutableStateOf(false)
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            Panel(modifier = SwingModifier then TextProviderElement("matching", "far")) {
                Panel(
                    modifier =
                        SwingModifier
                            .then(if (near) TextProviderElement("matching", "near") else SwingModifier)
                            .then(if (unrelated) TextProviderElement("other", "unrelated") else SwingModifier),
                ) {
                    VirtualSwingNode {
                        Label("child", modifier = SwingModifier then receiverElement)
                    }
                }
            }
        }

        fun nearestText() = (receiver.findNearestAncestor("matching") as? TextProviderNode)?.text

        val notifications = mutableListOf<ObservedCallbackNode>()
        receiver.observeReads({ notifications += it }) { assertEquals("far", nearestText()) }

        unrelated = true
        awaitIdle()
        assertEquals("far", nearestText())
        assertTrue(notifications.isEmpty())

        near = true
        awaitIdle()
        assertEquals("near", nearestText())
        assertTrue(notifications.isEmpty())
        receiver.observeReads({ notifications += it }) { assertEquals("near", nearestText()) }

        near = false
        awaitIdle()
        assertEquals("far", nearestText())
        assertTrue(notifications.isEmpty())
    }

    @Test
    fun onAttachVisitsNewAndStandingProvidersInReverseDeclarationOrder() = runComposeSwingTest {
        var inserted by mutableStateOf(false)
        lateinit var child: ObservedCallbackNode
        val childElement = ObservedCallbackElement { child = this }
        val seen = mutableListOf<String>()
        val first =
            TextProviderElement("matching", "inserted", key = "inserted") {
                child.traverseAncestors("matching") {
                    seen += assertIs<TextProviderNode>(it).text
                    true
                }
            }
        val last = TextProviderElement("matching", "standing")
        val incoming = TextProviderElement("matching", "incoming", key = "incoming")
        setContent {
            Panel(modifier = if (inserted) first then last then incoming else last) {
                Label("child", modifier = SwingModifier then childElement)
            }
        }

        inserted = true
        awaitIdle()

        assertEquals(listOf("incoming", "standing", "inserted"), seen)
    }

    @Test
    fun aLookupStartsBeforeTheReceiverOnItsOwnComponent() = runComposeSwingTest {
        lateinit var receiver: ObservedCallbackNode
        val read = ObservedCallbackElement { receiver = this }
        val before = TextProviderElement("matching", "before", key = "before")
        val after = TextProviderElement("matching", "after", key = "after")
        setContent {
            Panel(modifier = SwingModifier.provider("ancestor")) {
                Label("child", modifier = before then read then after)
            }
        }

        val seen = mutableListOf<String>()
        receiver.traverseAncestors("matching") {
            seen += assertIs<TextProviderNode>(it).text
            true
        }
        assertEquals(listOf("before", "ancestor"), seen)
    }

    @Test
    fun aSameKeyLookupFindsTheCurrentPredecessorAfterInsertRemoveAndMove() = runComposeSwingTest {
        var insertNearer by mutableStateOf(false)
        var moved by mutableStateOf(false)
        lateinit var marker: ObservedCallbackNode
        val capture = ObservedCallbackElement { marker = this }
        val receiver = TextProviderElement("matching", "receiver", key = "receiver")
        val nearer = TextProviderElement("matching", "nearer", key = "nearer")
        setContent {
            val subtree =
                remember {
                    movableContentOf {
                        Panel {
                            val before = if (insertNearer) nearer else SwingModifier
                            Label("receiver", modifier = before then receiver then capture)
                            Label("demand", modifier = MatchingAncestorDemand)
                        }
                    }
                }
            Panel(modifier = SwingModifier.provider("source")) { if (!moved) subtree() }
            Panel(modifier = SwingModifier.provider("destination")) { if (moved) subtree() }
        }

        val original = assertIs<TextProviderNode>(marker.findNearestAncestor("matching"))

        fun assertPredecessor(expected: String) {
            assertSame(original, marker.findNearestAncestor("matching"))
            assertEquals(expected, assertIs<TextProviderNode>(original.findNearestAncestor("matching")).text)
        }

        assertPredecessor("source")

        insertNearer = true
        awaitIdle()
        assertPredecessor("nearer")

        insertNearer = false
        awaitIdle()
        assertPredecessor("source")

        moved = true
        awaitIdle()
        assertPredecessor("destination")
    }

    @Test
    fun aLaterOuterNodeIsNearerThanAnEarlierDelegateOfTheSameKey() = runComposeSwingTest {
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        val modifier = SwingModifier then TextProviderDelegatorElement then AdditiveTextProviderElement("outer")
        setContent {
            SwingNode(factory = ::JPanel, modifier = modifier) {
                SwingNode(factory = ::JLabel, modifier = SwingModifier then receiverElement)
            }
        }
        awaitIdle()

        val nearest = receiver.findNearestAncestor(DELEGATE_TRAVERSAL_KEY) as AdditiveTextProviderNode
        assertEquals("outer", nearest.text)
    }

    @Test
    fun aProviderAppearingInAnotherCompositionDoesNotInvalidateTheObserver() = runComposeSwingTest {
        lateinit var context: CompositionContext
        lateinit var observer: ObservedCallbackNode
        lateinit var receiver: ObservedCallbackNode
        val observerElement = ObservedCallbackElement { observer = this }
        val receiverElement = ObservedCallbackElement { receiver = this }
        var provided by mutableStateOf(false)
        val seen = mutableListOf<String?>()
        setContent {
            context = rememberCompositionContext()
            Label("observer", modifier = SwingModifier then observerElement)
        }
        val composition =
            JPanel().setContent(parent = context) {
                Panel(modifier = if (provided) SwingModifier.provider("nested") else SwingModifier) {
                    Label("receiver", modifier = SwingModifier then receiverElement)
                }
            }
        try {
            awaitIdle()

            fun read() {
                seen += (receiver.findNearestAncestor("matching") as? TextProviderNode)?.text
            }
            observer.observeReads({ read() }) { read() }
            assertEquals<List<String?>>(listOf(null), seen)

            provided = true
            awaitIdle()

            assertEquals("nested", (receiver.findNearestAncestor("matching") as? TextProviderNode)?.text)
            assertEquals<List<String?>>(listOf(null), seen)
        } finally {
            composition.dispose()
        }
    }

    @Test
    fun aChildMovedIntoAChangingGroupFindsItsNewAncestorAfterPlacement() = runComposeSwingTest {
        var moved by mutableStateOf(false)
        lateinit var receiver: ObservedCallbackNode
        val receiverElement = ObservedCallbackElement { receiver = this }
        setContent {
            val label = remember { movableContentOf { Label("child", modifier = SwingModifier then receiverElement) } }
            val group =
                remember {
                    movableContentOf<String, @Composable () -> Unit> { declaration, content ->
                        VirtualSwingNode(SwingModifier.mark(declaration)) { content() }
                    }
                }
            SwingNode(
                factory = { MeasuringHost().apply { name = "source" } },
                modifier = SwingModifier.provider("source"),
            ) {
                if (!moved) {
                    group("old") {}
                    label()
                }
            }
            SwingNode(
                factory = { MeasuringHost().apply { name = "target" } },
                modifier = SwingModifier.provider("target"),
            ) {
                if (moved) group("new") { label() }
            }
        }
        val child = onNodeWithText("child")
        assertEquals("source", (receiver.findNearestAncestor("matching") as? TextProviderNode)?.text)

        Snapshot.withMutableSnapshot { moved = true }
        awaitIdle()

        assertEquals("target", (receiver.findNearestAncestor("matching") as? TextProviderNode)?.text)
        child.assertProperty("target") { parent.name }
        child.assertProperty(listOf("new")) { (parent as MeasuringHost).recording.tagsOf(this) }
    }

    @Test
    fun aDetachCallbackLeavingACompositionDoesNotFindAnAncestorOfTheDestination() = runComposeSwingTest {
        var inDestination by mutableStateOf(false)
        var hosted by mutableStateOf(true)
        val seenOnDetach = mutableListOf<TraversableNode?>()
        setContent {
            val context = rememberCompositionContext()
            val content =
                remember {
                    movableContentOf {
                        Label("child", modifier = SwingModifier then DetachRecordingElement { seenOnDetach += it })
                    }
                }
            if (hosted) {
                NestedContentHost(parent = context) {
                    if (!inDestination) content()
                }
            }
            Panel(modifier = SwingModifier.provider("destination")) { if (inDestination) content() }
        }
        awaitIdle()

        inDestination = true
        awaitIdle()

        assertEquals(listOf<TraversableNode?>(null), seenOnDetach)
        hosted = false
        awaitIdle()
    }

    private fun SwingModifier.provider(text: String): SwingModifier = this then TextProviderElement("matching", text)
}

private data object MatchingAncestorDemand : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun needsNode(scope: NodeDemandScope): Boolean = scope.findNearestAncestor("matching") != null

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}

private data class TextProviderElement(
    val keyName: String,
    val text: String,
    override val key: String = keyName,
    val attached: () -> Unit = {},
) : SwingModifier.NodeElement<JComponent, TextProviderNode>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java
    override val declaredValues: Map<String, Any?> get() = mapOf("keyName" to keyName, "text" to text)
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): TextProviderNode = TextProviderNode(keyName, text, attached)

    override fun update(node: TextProviderNode) = Unit
}

private class TextProviderNode(
    override val traverseKey: String,
    text: String,
    private val attached: () -> Unit,
) : SwingModifier.ComponentNode<JComponent>(),
    TraversableNode {
    var text by mutableStateOf(text)

    override fun onAttach() = attached()
}

private data object TextProviderDelegatorElement : SwingModifier.NodeElement<JPanel, TextProviderDelegatorNode>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): TextProviderDelegatorNode = TextProviderDelegatorNode()

    override fun update(node: TextProviderDelegatorNode) = node.install()
}

private class TextProviderDelegatorNode : DelegatingNode<JPanel>() {
    private var installed = false

    fun install() {
        if (installed) return
        installed = true
        delegate(AdditiveTextProviderElement("delegate"))
    }
}

internal data class AdditiveTextProviderElement(
    val text: String,
) : SwingModifier.NodeElement<JPanel, AdditiveTextProviderNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("text" to text)

    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val additive: Boolean get() = true
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): AdditiveTextProviderNode = AdditiveTextProviderNode(text)

    override fun update(node: AdditiveTextProviderNode) = Unit
}

internal class AdditiveTextProviderNode(
    val text: String,
) : SwingModifier.ComponentNode<JPanel>(),
    TraversableNode {
    override val traverseKey: String get() = DELEGATE_TRAVERSAL_KEY
}

internal const val DELEGATE_TRAVERSAL_KEY = "matching"

private class DetachRecordingElement(
    private val onDetach: SwingModifier.Node.(TraversableNode?) -> Unit,
) : SwingModifier.NodeElement<JComponent, DetachRecordingNode>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): DetachRecordingNode = DetachRecordingNode(onDetach)

    override fun update(node: DetachRecordingNode) = Unit

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class DetachRecordingNode(
    private val recorded: SwingModifier.Node.(TraversableNode?) -> Unit,
) : SwingModifier.ComponentNode<JComponent>() {
    override fun onDetach() = recorded(findNearestAncestor(DELEGATE_TRAVERSAL_KEY))
}
