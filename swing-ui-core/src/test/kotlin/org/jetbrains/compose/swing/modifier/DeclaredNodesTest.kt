// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.TestMeasurementParentProtocol
import org.jetbrains.compose.swing.node.attachedChild
import org.jetbrains.compose.swing.runSwingTest
import java.awt.Component
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Which modifier nodes a component is handed, in what order, and when. */
class DeclaredNodesTest {
    @Test
    fun eachNodeIsVisitedInDeclarationOrder() = runSwingTest {
        val owner = TestCompositionOwner()
        val component = ListeningPanel()
        val child = attachedChild(owner, component)

        child.applyModifierDiff(
            SwingModifier
                .then(Layout("l1"))
                .then(Additive("a1"))
                .property(ComponentProperties.opaque, false)
                .then(Layout("l2"))
                .then(Layout("l3"))
                .then(Additive("a2")),
        )

        assertEquals(listOf("l1", "a1", "PropertyNode", "l2", "l3", "a2"), child.component.received.last())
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
    fun exchangingComponentAndLayoutDeclarationsPublishesTheirNewOrder() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Layout("l")).then(Additive("a")))

        child.applyModifierDiff(SwingModifier.then(Additive("b")).then(Layout("l")))

        assertEquals(listOf(listOf("l", "a"), listOf("b", "l")), child.component.received)
        owner.dispose()
    }

    @Test
    fun aReplacementLayoutNodeVisitsAfterTheComponentNode() {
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
    fun aReplacementComponentNodeVisitsAfterTheLayoutNode() {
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
    fun theLastNodeOfANewModifierVisitsTheDeclaredOrder() {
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
    fun aNodeEnteringAndLeavingBetweenKeptNodesKeepsThemAndVisitsTheDeclaredOrder() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val kept = Additive("a")
        val layout = Layout("l")
        child.applyModifierDiff(SwingModifier.then(kept).then(layout))
        val keptNode = kept.created.single()
        val layoutNode = layout.created.single()
        val visits = ArrayList<List<String>>()

        child.applyModifierDiff(
            SwingModifier
                .then(kept)
                .then(Additive("n", visits = visits))
                .then(layout),
        )
        child.applyModifierDiff(SwingModifier.then(kept).then(layout))

        assertEquals(listOf(listOf("a", "n", "l")), visits)
        assertEquals(
            listOf(listOf("a", "l"), listOf("a", "n", "l"), listOf("a", "l")),
            child.component.received,
        )
        assertSame(keptNode, kept.created.single(), "an insertion and a removal keep the node")
        assertSame(layoutNode, layout.created.single(), "an insertion and a removal keep the layout node")
        assertEquals(emptyList(), keptNode.detachVisits)
        assertEquals(listOf(1, 0), listOf(layoutNode.attaches, layoutNode.detaches))
        owner.dispose()
    }

    @Test
    fun aNodeVisitsEveryPeerStillAttachedAfterAnUpdateFails() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        child.applyModifierDiff(SwingModifier.then(additive).then(Additive("b")))

        assertFailsWith<IllegalStateException> {
            child.applyModifierDiff(SwingModifier.then(additive).then(FailingToAttach()))
        }

        assertEquals(listOf("a"), visitedLabels(additive.created.single()))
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
    fun anEqualModifierLeavesThePassedOverNodesAlone() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(
            SwingModifier.then(Additive("a")).then(Layout("l")).property(ComponentProperties.opaque, false),
        )

        child.applyModifierDiff(
            SwingModifier.then(Additive("a")).then(Layout("l")).property(ComponentProperties.opaque, false),
        )

        assertEquals(1, child.component.received.size, "only initial attachment hands the nodes over")
        owner.dispose()
    }

    @Test
    fun aPropertyNodeAppearsInTheDeclaredNodesWhenItAttaches() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("l")))

        child.applyModifierDiff(
            SwingModifier.then(Additive("a")).then(Layout("l")).property(ComponentProperties.opaque, false),
        )

        assertEquals(listOf(listOf("a", "l"), listOf("a", "l", "PropertyNode")), child.component.received)
        owner.dispose()
    }

    @Test
    fun anInvalidatingUpdateHandsTheNodesOverOnce() {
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
    fun invalidatingDeclaredNodesOutsideAPassHandsTheNodesOverAgainAndANodeThatLeftHandsNothing() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a", autoInvalidates = false)
        child.applyModifierDiff(SwingModifier.then(additive).then(Layout("l")))
        val node = additive.created.single()

        node.invalidateDeclaredNodes()
        child.applyModifierDiff(SwingModifier.then(Layout("l")))
        node.invalidateDeclaredNodes()

        assertEquals(listOf(listOf("a", "l"), listOf("a", "l"), listOf("l")), child.component.received)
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
    fun anUnequalElementAtTheSamePositionUpdatesItsNode() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a", autoInvalidates = false)
        child.applyModifierDiff(SwingModifier.then(additive).then(Layout("l")))
        val visits = ArrayList<List<String>>()

        child.applyModifierDiff(
            SwingModifier.then(Additive("b", visits = visits, autoInvalidates = false)).then(Layout("l")),
        )

        assertEquals("b", additive.created.single().label, "the slot's node must take the new element")
        assertEquals(1, visits.size, "the new element must be written once")
        assertEquals(listOf(listOf("a", "l")), child.component.received, "the node owns its update invalidation")
        owner.dispose()
    }

    @Test
    fun anAutoInvalidatingElementUpdatesItsNodeAndHandsTheNodesOverOnce() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        child.applyModifierDiff(SwingModifier.then(additive).then(Layout("l")))

        child.applyModifierDiff(SwingModifier.then(Additive("b")).then(Layout("l")))

        assertEquals(listOf(listOf("a", "l"), listOf("b", "l")), child.component.received)
        assertEquals(
            "b",
            additive.created.single().label,
            "the slot's node must be written in place with the new element",
        )
        owner.dispose()
    }

    @Test
    fun aLayoutNodeStandsWithItsStateThroughAKeyChange() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        val layout = Layout("l")
        child.applyModifierDiff(
            SwingModifier
                .key(1)
                .then(additive)
                .then(layout)
                .then(Additive("b")),
        )
        val node = layout.created.single()
        node.state = "kept"

        child.applyModifierDiff(
            SwingModifier
                .key(2)
                .then(additive)
                .then(layout)
                .then(Additive("b")),
        )

        assertEquals(1, layout.created.size, "a key change must not create the layout node again")
        assertEquals(listOf(1, 0), listOf(node.attaches, node.detaches), "the layout node must stay attached")
        assertEquals("kept", node.state)
        assertEquals(2, additive.created.size, "the key change attaches the component node again")
        assertEquals(2, child.component.received.size)
        assertEquals(listOf("a", "l", "b"), child.component.received.last())
        owner.dispose()
    }

    @Test
    fun aLayoutNodeIsRetainedWhenAComponentElementBeforeItComesAndGoes() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val layout = Layout("l")
        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(layout))
        val node = layout.created.single()
        node.state = "kept"

        child.applyModifierDiff(SwingModifier.then(layout))
        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(layout))

        assertSame(node, layout.created.single())
        assertEquals(listOf(1, 0), listOf(node.attaches, node.detaches))
        assertEquals("kept", node.state)
        assertEquals(listOf(listOf("a", "l"), listOf("l"), listOf("a", "l")), child.component.received)
        owner.dispose()
    }

    @Test
    fun aComponentNodeIsRetainedWhenALayoutElementBeforeItComesAndGoes() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        child.applyModifierDiff(SwingModifier.then(Layout("l")).then(additive))
        val node = additive.created.single()

        child.applyModifierDiff(SwingModifier.then(additive))
        child.applyModifierDiff(SwingModifier.then(Layout("l")).then(additive))

        assertSame(node, additive.created.single())
        assertEquals(emptyList(), node.detachVisits)
        assertEquals(listOf(listOf("l", "a"), listOf("a"), listOf("l", "a")), child.component.received)
        owner.dispose()
    }

    @Test
    fun aFailedAttachHandsOverTheNodesThatAttachedAndReleaseTakesThemBack() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        assertFailsWith<IllegalStateException> {
            child.applyModifierDiff(SwingModifier.then(Additive("a")).then(FailingToAttach()))
        }

        assertEquals(listOf(listOf("a")), child.component.received, "the node that attached is passed over")

        child.onRelease()

        assertEquals(listOf(listOf("a"), emptyList()), child.component.received)
        owner.dispose()
    }

    @Test
    fun aDeclarationAfterAFailedUpdateReusesTheNodeWhenEqualAndUpdatesItWhenChanged() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        assertFailsWith<IllegalStateException> {
            child.applyModifierDiff(SwingModifier.then(Additive("a", failsOnce = true)))
        }
        assertEquals(listOf(listOf("")), child.component.received, "the node that attached before the failure")

        child.applyModifierDiff(SwingModifier.then(Additive("a")))

        assertEquals(listOf(listOf("")), child.component.received, "an equal declaration reuses the node")

        child.applyModifierDiff(SwingModifier.then(Additive("b")))

        assertEquals(listOf(listOf(""), listOf("b")), child.component.received)
        owner.dispose()
    }

    @Test
    fun aKeyChangeHandsOverTheNodesAttachedAgain() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        child.applyModifierDiff(SwingModifier.key(1).then(additive))

        child.applyModifierDiff(SwingModifier.key(2).then(additive))

        assertEquals(listOf(listOf("a"), listOf("a")), child.component.received)
        assertEquals(2, additive.created.size, "the key change attaches the slot again")
        owner.dispose()
    }

    @Test
    fun aNodeReplacingAnotherKindFindsItselfInItsPlaceAsItAttaches() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val layout = Layout("l")
        child.applyModifierDiff(SwingModifier.then(layout).then(Additive("a")))
        val replacing = VisitingOnAttach()

        child.applyModifierDiff(SwingModifier.then(layout).then(replacing))

        val node = replacing.created.single()
        assertEquals(listOf(layout.created.single(), node), node.attachVisits)
        owner.dispose()
    }

    @Test
    fun aNodeFindsItselfInItsPlaceAsItAttaches() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val layout = Layout("l")
        val first = VisitingOnAttach()
        child.applyModifierDiff(SwingModifier.then(first).then(layout))
        val entering = VisitingOnAttach()
        child.applyModifierDiff(SwingModifier.then(first).then(layout).then(entering))
        child.applyModifierDiff(
            SwingModifier
                .key(1)
                .then(first)
                .then(layout)
                .then(entering),
        )

        val l = layout.created.single()
        val (a, keyedA) = first.created
        val (e, keyedE) = entering.created
        assertEquals(listOf(a, l), a.attachVisits, "attached whole")
        assertEquals(listOf(a, l, e), e.attachVisits, "entering an attached modifier")
        assertEquals(listOf(keyedA, l, keyedE), keyedA.attachVisits, "attached whole again by a key change")
        assertEquals(listOf(keyedA, l, keyedE), keyedE.attachVisits, "attached whole again by a key change")
        owner.dispose()
    }

    @Test
    fun aNewNodeThatFailsToAttachIsOmittedFromVisits() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        child.applyModifierDiff(SwingModifier.then(additive))

        assertFailsWith<IllegalStateException> {
            child.applyModifierDiff(SwingModifier.then(additive).then(FailingToAttach()))
        }

        assertEquals(listOf("a"), visitedLabels(additive.created.single()))
        owner.dispose()
    }

    @Test
    fun aNodeWhoseReplacementFailsToAttachStillDetachesOnce() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        child.applyModifierDiff(SwingModifier.then(additive))
        val node = additive.created.single()

        assertFailsWith<IllegalStateException> { child.applyModifierDiff(SwingModifier.then(FailingToAttach())) }

        assertEquals(emptyList(), visitedLabels(node))
        child.onRelease()
        assertEquals(listOf(listOf("a")), node.detachVisits)
        owner.dispose()
    }

    @Test
    fun releaseHandsOverAnEmptyListAfterAFailedUpdateDetachedTheNodes() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.key(1).then(Additive("a")))
        assertFailsWith<IllegalStateException> {
            child.applyModifierDiff(SwingModifier.key(2).then(FailingToAttach()))
        }

        child.onRelease()

        assertEquals(listOf(listOf("a"), emptyList()), child.component.received)
        owner.dispose()
    }

    @Test
    fun reusingOrDeactivatingTheComponentHandsOverNoNodes() {
        val owner = TestCompositionOwner()
        val reused = attachedChild(owner, ListeningPanel())
        val deactivated = attachedChild(owner, ListeningPanel())
        reused.applyModifierDiff(SwingModifier.then(Additive("a")))
        deactivated.applyModifierDiff(SwingModifier.then(Additive("a")))

        reused.onReuse()
        deactivated.onDeactivate()

        assertEquals(
            listOf(listOf("a"), emptyList()),
            reused.component.received,
            "a reused component is handed no nodes",
        )
        assertEquals(
            listOf(listOf("a"), emptyList()),
            deactivated.component.received,
            "a deactivated component is handed no nodes",
        )
        owner.dispose()
    }

    @Test
    fun releasingTheComponentRestoresItsPropertiesAndHandsOverNoNodesOnce() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(
            SwingModifier.then(Additive("a")).then(Layout("l")).property(ComponentProperties.opaque, false),
        )

        child.onRelease()

        assertEquals(listOf(listOf("a", "l", "PropertyNode"), emptyList()), child.component.received)
        assertTrue(child.component.isOpaque, "the released property returns to its original value")
        owner.dispose()
    }
}

private val SwingModifier.Node.label: String
    get() =
        when (this) {
            is LabelNode -> label
            is LabelLayoutNode -> label
            is PropertyElement.Node -> "PropertyNode"
            else -> javaClass.simpleName
        }

/** Records the labels of every node list it is handed. */
internal class ListeningPanel :
    JPanel(),
    DeclaredNodesListener {
    val received = ArrayList<List<String>>()
    var declaredNodes: List<SwingModifier.Node> = emptyList()
        private set
    var componentNode: SwingComponentNode<*>? = null

    override fun onDeclaredNodesChanged(
        componentNode: SwingComponentNode<*>,
        nodes: List<SwingModifier.Node>,
    ) {
        this.componentNode = componentNode
        declaredNodes = nodes
        received += nodes.map { it.label }
    }
}

/** Labels what [visitDeclaredNodes][SwingModifier.Node.visitDeclaredNodes] visits from [node]. */
private fun visitedLabels(node: SwingModifier.Node): List<String> {
    val labels = ArrayList<String>()
    node.visitDeclaredNodes { labels += it.label }
    return labels
}

/** Each update records the nodes this element visits. */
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

/** Records the nodes it visits in `onAttach`. */
private class VisitingOnAttach : SwingModifier.NodeElement<Component, VisitingOnAttach.Node>() {
    val created = ArrayList<Node>()

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): Node = Node().also { created += it }

    override fun update(node: Node) = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)

    class Node : LabelNode() {
        val attachVisits = ArrayList<SwingModifier.Node>()

        override fun onAttach() {
            super.onAttach()
            visitDeclaredNodes { attachVisits += it }
        }
    }
}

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

/** An element whose node fails to attach. */
private class FailingToAttach : SwingModifier.NodeElement<Component, LabelNode>() {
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
