// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.KeyReadingElement
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.TestMeasurementParentProtocol
import org.jetbrains.compose.swing.node.attachedChild
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

private val LocalStatic = staticCompositionLocalOf { "default" }

private val LocalDynamic = compositionLocalOf { "default" }

private val Opaque =
    ComponentPropertyDescriptor<JComponent, Boolean>(
        name = "opaque",
        read = { it.isOpaque },
        write = { component, value -> component.isOpaque = value },
    )

/** Which modifier nodes a component is handed, in what order, and when. */
class DeclaredNodesTest {
    @Test
    fun layoutNodesAreVisitedBetweenTheAdditiveNodesAtTheirDeclaredPlaceAndPropertyNodesNotAtAll() {
        val owner = TestCompositionOwner()
        val component = ListeningPanel()
        val child = attachedChild(owner, component)

        child.applyModifierDiff(
            SwingModifier
                .then(Layout("l1"))
                .then(Additive("a1"))
                .property(Opaque, false)
                .then(Layout("l2"))
                .then(Layout("l3"))
                .then(Additive("a2")),
        )

        assertEquals(listOf("l1", "a1", "l2", "l3", "a2"), child.component.received.last())
        assertSame(child, component.componentNode)
        owner.dispose()
    }

    @Test
    fun aNodeVisitsTheNodesItsComponentIsHandedAndNothingOnceDetached() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        child.applyModifierDiff(SwingModifier.then(Layout("l")).then(additive))
        val node = additive.created.single()
        val visited = ArrayList<String>()

        node.visitDeclaredNodes { visited += it.label }
        child.applyModifierDiff(SwingModifier.then(Layout("l")))
        node.visitDeclaredNodes { visited += it.label }

        assertEquals(listOf("l", "a"), visited)
        owner.dispose()
    }

    @Test
    fun aStandingLayoutNodeMovesWhenTheAdditiveElementsDeclaredBeforeItChange() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Layout("l")).then(Additive("a")))

        child.applyModifierDiff(SwingModifier.then(Additive("b")).then(Layout("l")))

        assertEquals(listOf(listOf("l", "a"), listOf("b", "l")), child.component.received)
        owner.dispose()
    }

    @Test
    fun movingAKeyedDelegatorAfterAReaderHandsTheListenerTheReaderFirst() = verifyKeyedDelegatorMoveOrder()

    @Test
    fun aLayoutNodeUpdatedAsItMovesAcrossAnAdditiveNodeVisitsTheDeclaredOrder() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Layout("l")).then(Additive("a")))
        val visits = ArrayList<List<String>>()

        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("m", visits)))

        assertEquals(listOf(listOf("a", "m")), visits)
        assertEquals(listOf(listOf("l", "a"), listOf("a", "m")), child.component.received)
        owner.dispose()
    }

    @Test
    fun anAdditiveNodeUpdatedAsALayoutNodeMovesAcrossItVisitsTheDeclaredOrder() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("l")))
        val visits = ArrayList<List<String>>()

        child.applyModifierDiff(SwingModifier.then(Layout("l")).then(Additive("b", visits = visits)))

        assertEquals(listOf(listOf("l", "b")), visits)
        assertEquals(listOf(listOf("a", "l"), listOf("l", "b")), child.component.received)
        owner.dispose()
    }

    @Test
    fun theLastNodeOfAChainAttachedWholeVisitsTheDeclaredOrder() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val visits = ArrayList<List<String>>()

        child.applyModifierDiff(
            SwingModifier
                .then(Layout("l1"))
                .then(Additive("a1"))
                .then(Layout("l2"))
                .then(Additive("a2", visits = visits)),
        )

        assertEquals(listOf(listOf("l1", "a1", "l2", "a2")), visits, "the last node visits the declared order")
        assertEquals(
            listOf(listOf("l1", "a1", "l2", "a2")),
            child.component.received,
            "the component is handed the declared order",
        )
        owner.dispose()
    }

    @Test
    fun aNodeEnteringBetweenStandingNodesVisitsTheDeclaredOrder() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("l")))
        val visits = ArrayList<List<String>>()

        child.applyModifierDiff(
            SwingModifier
                .then(Additive("a"))
                .then(Additive("n", visits = visits))
                .then(Layout("l")),
        )

        assertEquals(listOf(listOf("a", "n", "l")), visits)
        assertEquals(listOf(listOf("a", "l"), listOf("a", "n", "l")), child.component.received)
        owner.dispose()
    }

    @Test
    fun aNodeVisitsEveryNodeStillAttachedAfterAPassThatThrewPartway() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        child.applyModifierDiff(SwingModifier.then(additive).then(Additive("b")))

        assertFailsWith<IllegalStateException> {
            child.applyModifierDiff(
                SwingModifier.then(additive).then(Additive("b")).then(FailingToAttach(additive = false)),
            )
        }

        assertEquals(listOf("a", "b"), visitedLabels(additive.created.single()))
        owner.dispose()
    }

    @Test
    fun aNodeDetachedByAKeyChangeVisitsTheOrderLastApplied() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("b")
        child.applyModifierDiff(SwingModifier.key(1).then(Additive("a")).then(additive))

        child.applyModifierDiff(SwingModifier.key(2).then(Additive("c")))

        assertEquals(listOf(listOf("a", "b")), additive.created.single().detachVisits)
        owner.dispose()
    }

    @Test
    fun aPassThatLeavesTheNodesInPlaceHandsNothingOver() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("l")).property(Opaque, false))

        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("l")).property(Opaque, true))

        assertEquals(1, child.component.received.size, "only the attaching pass hands the nodes over")
        owner.dispose()
    }

    @Test
    fun aPassThatAttachesOnlyAPropertyNodeHandsNothingOver() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("l")))

        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("l")).property(Opaque, false))

        assertEquals(listOf(listOf("a", "l")), child.component.received, "only the attaching pass hands the nodes over")
        owner.dispose()
    }

    @Test
    fun aPassThatWritesAnElementHandsTheNodesOverOnce() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("l")))

        child.applyModifierDiff(SwingModifier.then(Additive("b")).then(Layout("l")))

        assertEquals(listOf(listOf("a", "l"), listOf("b", "l")), child.component.received)
        owner.dispose()
    }

    @Test
    fun aNodeThatDoesNotAutoInvalidateHandsNothingOver() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a", autoInvalidates = false)).then(Layout("l")))

        child.applyModifierDiff(SwingModifier.then(Additive("b", autoInvalidates = false)).then(Layout("l")))

        assertEquals(listOf(listOf("a", "l")), child.component.received, "the node owns its update invalidation")
        owner.dispose()
    }

    @Test
    fun structuralChangesHandOverNodesThatDoNotAutoInvalidate() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a", autoInvalidates = false)))

        child.applyModifierDiff(SwingModifier.then(Additive("b", autoInvalidates = false)))
        assertEquals(listOf(listOf("a")), child.component.received, "an update uses the node's policy")

        child.applyModifierDiff(
            SwingModifier.then(Additive("b", autoInvalidates = false)).then(Layout("l", autoInvalidates = false)),
        )
        child.applyModifierDiff(
            SwingModifier.then(Layout("l", autoInvalidates = false)).then(Additive("b", autoInvalidates = false)),
        )
        child.applyModifierDiff(SwingModifier.then(Additive("b", autoInvalidates = false)))

        assertEquals(
            listOf(listOf("a"), listOf("b", "l"), listOf("l", "b"), listOf("b")),
            child.component.received,
            "attach, reorder and removal always hand over the current nodes",
        )
        owner.dispose()
    }

    @Test
    fun anAdditiveElementDeclaredWithAnotherValueIsWrittenInPlace() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val keyed = KeyReadingElement()
        val additive = Additive("a", autoInvalidates = false)
        child.applyDeclaredModifier(SwingModifier.then(keyed).then(additive).then(Layout("l")))
        val visits = ArrayList<List<String>>()

        child.applyDeclaredModifier(
            SwingModifier.then(keyed).then(Additive("b", visits = visits, autoInvalidates = false)).then(Layout("l")),
        )

        assertEquals("b", additive.created.single().label, "the slot's node must take the new element")
        assertEquals(1, visits.size, "the new element must be written once")
        assertEquals(listOf(listOf("a", "l")), child.component.received, "the node owns its update invalidation")
        owner.dispose()
    }

    @Test
    fun anAutoInvalidatingAdditiveElementIsWrittenInPlaceAndHandsTheNodesOverOnce() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val keyed = KeyReadingElement()
        val additive = Additive("a")
        child.applyDeclaredModifier(SwingModifier.then(keyed).then(additive).then(Layout("l")))

        child.applyDeclaredModifier(SwingModifier.then(keyed).then(Additive("b")).then(Layout("l")))

        assertEquals(listOf(listOf("a", "l"), listOf("b", "l")), child.component.received)
        assertEquals(
            "b",
            additive.created.single().label,
            "the slot's node must be written in place with the new element",
        )
        owner.dispose()
    }

    @Test
    fun anAutoInvalidatingKeyedSlotWrittenBeforeAKeyedChangeHandsTheNodesOverOnce() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val writes = AtomicInteger()
        child.applyDeclaredModifier(
            SwingModifier.then(CountingElement("kept", writes)).then(Additive("a")).property(Opaque, false),
        )

        child.applyDeclaredModifier(
            SwingModifier.then(CountingElement("kept", writes)).then(Additive("b")).property(Opaque, true),
        )

        assertTrue(child.component.isOpaque, "the keyed slot must be written with its new value")
        assertEquals(listOf(listOf("a"), listOf("b")), child.component.received)
        assertEquals(
            1,
            writes.get(),
            "an unchanged keyed element declared before the write must not be rewritten by the diverging opaque change",
        )
        owner.dispose()
    }

    @Test
    fun aKeyedElementDeclaredWithAnotherValueIsWritten() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val keyed = KeyReadingElement()
        child.applyDeclaredModifier(SwingModifier.then(keyed).then(Additive("a")).property(Opaque, false))

        child.applyDeclaredModifier(SwingModifier.then(keyed).then(Additive("a")).property(Opaque, true))

        assertTrue(child.component.isOpaque, "the keyed slot must be written with its new value")
        owner.dispose()
    }

    @Test
    fun anAdditiveSlotDeclaredAsAKeyedElementOfItsClassIsDiffed() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyDeclaredModifier(SwingModifier.then(KeyableAdditive("p", additive = true)))
        assertEquals(listOf("p"), child.component.received.last(), "the additive element must hold a chain record")

        child.applyDeclaredModifier(SwingModifier.then(KeyableAdditive("p", additive = false)))

        assertEquals(emptyList(), child.component.received.last(), "a keyed element of the class holds no chain record")
        owner.dispose()
    }

    @Test
    fun aCompositionLocalChangeThatRewritesANodeHandsTheNodesOver() = runComposeSwingTest {
        var value by mutableStateOf("a")
        val nodes = mutableListOf<ConsumingLabelNode>()
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                Panel {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(ConsumingAdditive("a", onCreate = nodes::add)),
                    )
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier =
                            SwingModifier.then(
                                ConsumingAdditive("a", autoInvalidates = false, onCreate = nodes::add),
                            ),
                    )
                }
            }
        }

        value = "changed"
        awaitIdle()

        onAllNodesOfType<ListeningPanel>()[0].assertProperty(
            listOf(listOf("a"), listOf("a")),
            "a needed node hands over",
        ) { received }
        onAllNodesOfType<ListeningPanel>()[1].assertProperty(
            listOf(listOf("a")),
            "the node owns its update invalidation",
        ) { received }
        assertEquals(listOf("changed", "changed"), nodes.map { it.seen }, "a map change reaches a node that reads")
    }

    @Test
    fun aChangedLocalDynamicThatRewritesANodeHandsTheNodesOverOnce() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        setContent {
            CompositionLocalProvider(LocalDynamic provides value) {
                Panel {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(DynamicConsumingAdditive("a")),
                    )
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(DynamicConsumingAdditive("a", autoInvalidates = false)),
                    )
                }
            }
        }

        value = "changed"
        awaitIdle()

        onAllNodesOfType<ListeningPanel>()[0].assertProperty(
            2,
            "the needed node hands over once for the local change",
        ) { received.size }
        onAllNodesOfType<ListeningPanel>()[1].assertProperty(
            1,
            "the node owns its update invalidation",
        ) { received.size }
    }

    @Test
    fun aStaticLocalRefreshOfAnAutoInvalidatingKeyedNodeHandsTheDeclaredNodesOver() = runComposeSwingTest {
        var value by mutableStateOf("first")
        lateinit var node: KeyedStaticConsumerNode
        val element = KeyedStaticConsumerElement { node = it }
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                Panel {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier =
                            SwingModifier.then(element).then(
                                Additive("step", autoInvalidates = false),
                            ),
                    )
                }
            }
        }
        onNodeOfType<ListeningPanel>().assertProperty(listOf(listOf("step"))) { received }
        assertEquals("first", node.label)

        value = "changed"
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(listOf(listOf("step"), listOf("step"))) { received }
        assertEquals("changed", node.label)
    }

    @Test
    fun aDynamicLocalRefreshOfAnAutoInvalidatingKeyedNodeHandsTheDeclaredNodesOver() = runComposeSwingTest {
        var value by mutableStateOf("first")
        lateinit var node: KeyedDynamicConsumerNode
        val element = KeyedDynamicConsumerElement { node = it }
        setContent {
            CompositionLocalProvider(LocalDynamic provides value) {
                Panel {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(element).then(Additive("step", autoInvalidates = false)),
                    )
                }
            }
        }
        onNodeOfType<ListeningPanel>().assertProperty(listOf(listOf("step"))) { received }
        assertEquals("first", node.label)

        value = "changed"
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(listOf(listOf("step"), listOf("step"))) { received }
        assertEquals("changed", node.label)
    }
}

private fun verifyKeyedDelegatorMoveOrder() = runComposeSwingTest {
    val delegator = WriterDelegationElement(Writer())
    val reader = DeclaredReaderElement()
    var delegatorFirst by mutableStateOf(true)
    setContent {
        SwingNode(
            factory = { ListeningLabel() },
            modifier =
                if (delegatorFirst) {
                    SwingModifier.then(delegator).then(reader)
                } else {
                    SwingModifier.then(reader).then(delegator)
                },
        )
    }
    val label = onNodeOfType<ListeningLabel>().fetch()
    val (delegate, readerNode) = label.handoffs.last()
    assertSame(reader.node, readerNode)

    delegatorFirst = false
    awaitIdle()

    onNodeOfType<ListeningLabel>().assertProperty(
        listOf(readerNode, delegate),
        "the listener is handed the nodes in declaration order",
    ) {
        assertSame(label, this)
        handoffs.last()
    }
}

private data class WriterDelegationElement(
    val writer: Writer,
) : SwingModifier.NodeElement<JLabel, DelegatorNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "delegator"

    override fun create(): DelegatorNode = DelegatorNode()

    override fun update(node: DelegatorNode) {
        node.write(writer)
    }
}

private class DelegatorNode : DelegatingNode<JLabel>() {
    private var delegated = false

    fun write(element: Writer) {
        if (!delegated) {
            delegate(element)
            delegated = true
        }
    }
}

private data class Writer(
    val value: String = "delegate",
) : SwingModifier.NodeElement<JLabel, WriterNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "writer"
    override val additive: Boolean get() = true

    override fun create(): WriterNode = WriterNode()

    override fun update(node: WriterNode) = Unit
}

private class WriterNode : SwingModifier.ComponentNode<JLabel>() {
    override val shouldAutoInvalidate: Boolean get() = true
}

private class ListeningLabel :
    JLabel(),
    DeclaredNodesListener {
    val handoffs = mutableListOf<List<SwingModifier.Node>>()

    override fun onDeclaredNodesChanged(
        componentNode: SwingComponentNode<*>,
        nodes: List<SwingModifier.Node>,
    ) {
        handoffs += nodes
    }
}

private data class DeclaredReaderElement(
    val node: SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode(),
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val additive: Boolean get() = true
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "reader"

    override fun create(): SwingModifier.ComponentNode<JLabel> = node

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}

private val SwingModifier.Node.label: String
    get() =
        when (this) {
            is LabelNode -> label
            is LabelLayoutNode -> label
            else -> error("unexpected node $this")
        }

/** Records the labels of every node list it is handed. */
internal class ListeningPanel :
    JPanel(),
    DeclaredNodesListener {
    val received = ArrayList<List<String>>()
    var componentNode: SwingComponentNode<*>? = null

    override fun onDeclaredNodesChanged(
        componentNode: SwingComponentNode<*>,
        nodes: List<SwingModifier.Node>,
    ) {
        this.componentNode = componentNode
        received += nodes.map { it.label }
    }
}

/** Labels what [visitDeclaredNodes][SwingModifier.Node.visitDeclaredNodes] visits from [node]; other nodes by class. */
internal fun visitedLabels(node: SwingModifier.Node): List<String> {
    val labels = ArrayList<String>()
    node.visitDeclaredNodes {
        labels += if (it is LabelNode || it is LabelLayoutNode) it.label else it.javaClass.simpleName
    }
    return labels
}

/** An additive element; each `update` adds what its node visits to [visits]. */
internal open class Additive(
    private val label: String,
    private var failsOnce: Boolean = false,
    private val visits: MutableList<List<String>>? = null,
    private val autoInvalidates: Boolean = true,
) : SwingModifier.NodeElement<Component, LabelNode>() {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "label" to label,
            "failsOnce" to failsOnce,
            "visits" to visits,
            "autoInvalidates" to autoInvalidates,
        )

    val created = ArrayList<LabelNode>()

    override val additive: Boolean get() = true

    override val heldProperties: Set<String> get() = emptySet()

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): LabelNode = LabelNode(autoInvalidates).also { created += it }

    override fun update(node: LabelNode) {
        if (failsOnce) {
            failsOnce = false
            error("update fails")
        }
        node.label = label
        visits?.add(visitedLabels(node))
    }

    override fun equals(other: Any?): Boolean = other is Additive && other.label == label

    override fun hashCode(): Int = label.hashCode()
}

/** A non-additive element written in place while [label] stays equal; each write increments [writes]. */
private class CountingElement(
    private val label: String,
    private val writes: AtomicInteger,
) : SwingModifier.NodeElement<Component, LabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label, "writes" to writes)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): LabelNode = LabelNode()

    override fun update(node: LabelNode) {
        writes.incrementAndGet()
        node.label = label
    }

    override fun equals(other: Any?): Boolean =
        other is CountingElement && other.label == label && other.writes === writes

    override fun hashCode(): Int = 31 * label.hashCode() + System.identityHashCode(writes)
}

/** An additive element of its own class whose [additive] a declaration can also decide, keyed by [label]. */
internal class KeyableAdditive(
    private val label: String,
    override val additive: Boolean,
) : SwingModifier.NodeElement<Component, LabelNode>() {
    val created = ArrayList<LabelNode>()

    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label, "additive" to additive)

    override val targetType: Class<Component> get() = Component::class.java

    override val key: Any get() = label

    override fun create(): LabelNode = LabelNode().also { created += it }

    override fun update(node: LabelNode) {
        node.label = label
    }

    override fun equals(other: Any?): Boolean =
        other is KeyableAdditive && other.label == label && other.additive == additive

    override fun hashCode(): Int = 31 * label.hashCode() + additive.hashCode()
}

/** An additive element whose node reads [LocalStatic] in `update`, so a local refresh rewrites it. */
private class ConsumingAdditive(
    private val label: String,
    private val autoInvalidates: Boolean = true,
    private val onCreate: (ConsumingLabelNode) -> Unit = {},
) : SwingModifier.NodeElement<Component, ConsumingLabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label, "autoInvalidates" to autoInvalidates)

    override val additive: Boolean get() = true

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ConsumingLabelNode = ConsumingLabelNode(autoInvalidates).also(onCreate)

    override fun update(node: ConsumingLabelNode) {
        node.label = label
        node.seen = node.currentValueOf(LocalStatic)
    }

    override fun equals(other: Any?): Boolean = other is ConsumingAdditive && other.label == label

    override fun hashCode(): Int = label.hashCode()
}

private class ConsumingLabelNode(
    autoInvalidates: Boolean,
) : LabelNode(autoInvalidates),
    CompositionLocalConsumerModifierNode {
    var seen: String? = null
}

/** An additive element whose node reads [LocalDynamic] in `update`, so a change of its value rewrites it. */
private class DynamicConsumingAdditive(
    private val label: String,
    private val autoInvalidates: Boolean = true,
) : SwingModifier.NodeElement<Component, DynamicConsumingLabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label, "autoInvalidates" to autoInvalidates)

    override val additive: Boolean get() = true

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): DynamicConsumingLabelNode = DynamicConsumingLabelNode(autoInvalidates)

    override fun update(node: DynamicConsumingLabelNode) {
        node.label = "$label:${node.currentValueOf(LocalDynamic)}"
    }

    override fun equals(other: Any?): Boolean = other is DynamicConsumingAdditive && other.label == label

    override fun hashCode(): Int = label.hashCode()
}

private class DynamicConsumingLabelNode(
    autoInvalidates: Boolean,
) : LabelNode(autoInvalidates),
    CompositionLocalConsumerModifierNode

private class KeyedStaticConsumerElement(
    private val onCreate: (KeyedStaticConsumerNode) -> Unit,
) : SwingModifier.NodeElement<Component, KeyedStaticConsumerNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): KeyedStaticConsumerNode = KeyedStaticConsumerNode().also(onCreate)

    override fun update(node: KeyedStaticConsumerNode) {
        node.label = node.currentValueOf(LocalStatic)
    }

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class KeyedStaticConsumerNode :
    LabelNode(),
    CompositionLocalConsumerModifierNode

private class KeyedDynamicConsumerElement(
    private val onCreate: (KeyedDynamicConsumerNode) -> Unit,
) : SwingModifier.NodeElement<Component, KeyedDynamicConsumerNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): KeyedDynamicConsumerNode = KeyedDynamicConsumerNode().also(onCreate)

    override fun update(node: KeyedDynamicConsumerNode) {
        node.label = node.currentValueOf(LocalDynamic)
    }

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class KeyedDynamicConsumerNode :
    LabelNode(),
    CompositionLocalConsumerModifierNode

internal open class LabelNode(
    override val shouldAutoInvalidate: Boolean = true,
) : SwingModifier.ComponentNode<Component>() {
    var label = ""

    var attaches = 0

    /** What this node visited in each `onDetach`. */
    val detachVisits = ArrayList<List<String>>()

    override fun onAttach() {
        attaches++
    }

    override fun onDetach() {
        detachVisits += visitedLabels(this)
    }
}

/** An element whose node fails to attach; additive unless [additive] says otherwise. */
internal class FailingToAttach(
    override val additive: Boolean = true,
) : SwingModifier.NodeElement<Component, LabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("additive" to additive)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): LabelNode = object : LabelNode() {
        override fun onAttach(): Unit = error("onAttach fails")
    }

    override fun update(node: LabelNode) = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

/**
 * A parent-layout element; each `update` adds what its node visits to [visits]. Its node has the parent lay the
 * component out again after an update only where [autoInvalidates].
 */
internal class Layout(
    private val label: String,
    private val visits: MutableList<List<String>>? = null,
    private val autoInvalidates: Boolean = true,
) : ParentLayoutNodeElement<LabelLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "label" to label,
            "visits" to visits,
            "autoInvalidates" to autoInvalidates,
        )

    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override val additive: Boolean get() = true

    val created = ArrayList<LabelLayoutNode>()

    override fun create(): LabelLayoutNode = LabelLayoutNode(autoInvalidates).also { created += it }

    override fun update(node: LabelLayoutNode) {
        node.label = label
        node.shouldAutoInvalidate = autoInvalidates
        visits?.add(visitedLabels(node))
    }

    override fun equals(other: Any?): Boolean = other is Layout && other.label == label

    override fun hashCode(): Int = label.hashCode()
}

internal class LabelLayoutNode(
    override var shouldAutoInvalidate: Boolean,
) : ParentLayoutNode() {
    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    var label = ""

    /** Set by a test; nothing in the node writes it. */
    var state = ""

    var attaches = 0

    var detaches = 0

    override fun onAttach() {
        attaches++
    }

    override fun onDetach() {
        detaches++
    }
}
