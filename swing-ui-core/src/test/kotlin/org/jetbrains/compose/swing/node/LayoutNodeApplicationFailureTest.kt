// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.parentProtocolOf
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.applyDeclaredModifier
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.modifier.visitDeclaredNodes
import org.jetbrains.compose.swing.runSwingTest
import java.awt.Container
import javax.swing.JButton
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LayoutNodeApplicationFailureTest {
    @Test
    fun aReplacementThatFailsToCreateLeavesOnlyTheMatchedLayoutNodeAttached() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val chain = mutableListOf<SwingModifier.Node>()
        val sightings = mutableListOf<String>()
        val events = mutableListOf<String>()
        val standing = ChainLayoutNodeElement("a", chain, sightings)
        val arriving = RecordingLayoutNodeElement("x", events)
        child.declare(listOf(standing, ChainLayoutNodeElement("b", chain, sightings)))
        sightings.clear()

        assertFailsWith<IllegalStateException> {
            child.declare(listOf(standing, arriving, FailingLayoutNodeElement))
        }

        assertEquals(listOf("onDetach b: 2 of 2"), sightings, "only the unmatched node detaches")
        assertEquals(listOf("create(x)"), events)
        val kept = child.layoutNodes().single()
        assertSame(chain[0], kept)
        assertTrue(kept.isAttached)
        assertFalse(chain[1].isAttached)
        events.clear()

        child.declare(listOf(standing, arriving))

        assertEquals(listOf("create(x)", "onAttach", "update(x)"), events)
        val (matched, replacement) = child.layoutNodes()
        assertSame(kept, matched)
        assertTrue(replacement is RecordingLayoutNode && replacement.isAttached)
        sightings.clear()
        events.clear()

        child.onRelease()

        assertEquals(listOf("onDetach a: 1 of 2"), sightings)
        assertEquals(listOf("onDetach"), events)
        assertFalse(replacement.isAttached)
        assertFalse(kept.isAttached)
        owner.dispose()
    }

    @Test
    fun aDeclarationWhoseApplicationThrewIsAppliedWhenDeclaredAgain() = runSwingTest {
        val owner = TestCompositionOwner()
        val layout = RecordingMeasurementLayout()
        val child = attachedChild(owner, JButton("child"), layout)
        val events = mutableListOf<String>()
        val standing = RecordingLayoutNodeElement("a", events)
        child.declare(listOf(standing))
        val original = child.layoutNodes().single()
        val declared = listOf(standing, FailingOnceLayoutNodeElement(events))
        events.clear()
        assertFailsWith<IllegalStateException> {
            child.declare(declared)
        }
        assertEquals(emptyList(), events)

        child.declare(declared)

        assertEquals(listOf("create(retried)", "onAttach", "update(retried)"), events)
        val nodes = child.layoutNodes()
        assertEquals(2, nodes.size)
        assertSame(original, nodes[0])
        assertEquals(nodes, layout.elementsOf(child.component), "the parent reads the node the retry created")
        owner.dispose()
    }

    @Test
    fun redeclaringAfterACreateFailureReusesTheMatchedLayoutNodeAndRecreatesTheDepartedOne() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val events = mutableListOf<String>()
        val standing = listOf(RecordingLayoutNodeElement("a", events), RecordingLayoutNodeElement("b", events))
        child.declare(standing)
        val (kept, departed) = child.layoutNodes()
        events.clear()
        assertFailsWith<IllegalStateException> {
            child.declare(listOf(RecordingLayoutNodeElement("changed", events), FailingLayoutNodeElement))
        }
        assertEquals(listOf("onDetach"), events, "the failed pass detaches the departure without updating the match")
        assertEquals(listOf(kept), child.layoutNodes())
        assertFalse(departed.isAttached)
        events.clear()

        child.declare(standing)

        assertEquals(listOf("create(b)", "onAttach", "update(b)"), events)
        val (matched, recreated) = child.layoutNodes()
        assertSame(kept, matched)
        assertTrue(recreated.isAttached)
        events.clear()

        child.onRelease()

        assertEquals(listOf("onDetach", "onDetach"), events)
        assertFalse(matched.isAttached)
        assertFalse(recreated.isAttached)
        assertFalse(departed.isAttached)
        owner.dispose()
    }

    @Test
    fun aFailedCreateLeavesTheParentReadingNeitherDepartedLayoutNode() = runSwingTest {
        val owner = TestCompositionOwner()
        val layout = RecordingMeasurementLayout()
        val child = attachedChild(owner, JButton("child"), layout)
        val events = mutableListOf<String>()
        child.declare(listOf(RecordingLayoutNodeElement("a", events), RecordingLayoutNodeElement("b", events)))
        val (first, second) = child.layoutNodes()
        events.clear()

        assertFailsWith<IllegalStateException> { child.declare(listOf(FailingLayoutNodeElement)) }

        assertFalse(second.isAttached, "the slot past the declaration detaches before the failure")
        assertFalse(first.isAttached, "the unmatched node also detaches before its replacement fails to create")
        assertEquals(emptyList(), layout.elementsOf(child.component))

        child.onRelease()

        assertEquals(listOf("onDetach", "onDetach"), events)
        owner.dispose()
    }

    @Test
    fun aWholeChainWhoseLayoutNodeFailsToAttachReleasesOnlyTheNodesThatAttached() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val chain = mutableListOf<SwingModifier.Node>()
        val sightings = mutableListOf<String>()
        val events = mutableListOf<String>()

        assertFailsWith<IllegalStateException> {
            child.declare(
                listOf(
                    ChainLayoutNodeElement("first", chain, sightings),
                    RecordingLayoutNodeElement("failing", events) { error("onAttach fails") },
                    ChainLayoutNodeElement("last", chain, sightings),
                ),
            )
        }

        assertEquals(listOf("onAttach first: 2 of 2"), sightings)
        assertEquals(listOf(chain[0]), child.layoutNodes(), "only the node whose onAttach ran is recorded")
        assertFalse(
            chain[1].isAttached,
            "a node marked attached while the chain was walked, but whose onAttach never got a turn, is unwound",
        )
        sightings.clear()
        events.clear()

        child.onRelease()

        assertEquals(
            listOf("onDetach first: 1 of 2"),
            sightings,
            "release detaches the node that attached, once; the node that never attached was already unwound",
        )
        assertEquals(emptyList(), events, "the node whose onAttach threw does not detach")
        assertFalse(chain[0].isAttached)
        owner.dispose()
    }

    @Test
    fun aWholeChainWhoseLayoutNodeFailsToUpdateReleasesItOnce() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val events = mutableListOf<String>()
        val declared = listOf(RecordingLayoutNodeElement("a", events), FailingUpdateLayoutNodeElement(events))

        assertFailsWith<IllegalStateException> {
            child.declare(declared)
        }
        val nodes = child.layoutNodes()
        assertEquals(2, nodes.size, "a node whose onAttach ran is recorded though its update threw")
        events.clear()

        child.onRelease()

        assertEquals(listOf("onDetach", "onDetach"), events, "release detaches each node that attached, once")
        assertTrue(nodes.none { it.isAttached })
        owner.dispose()
    }

    @Test
    fun aLayoutNodeEnteringAStandingChainThatFailsToUpdateIsReleasedOnce() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val events = mutableListOf<String>()
        val standing = RecordingLayoutNodeElement("a", events)
        child.declare(listOf(standing))

        assertFailsWith<IllegalStateException> {
            child.declare(listOf(standing, FailingUpdateLayoutNodeElement(events)))
        }
        val nodes = child.layoutNodes()
        assertEquals(2, nodes.size, "a node whose onAttach ran is recorded though its update threw")
        events.clear()

        child.onRelease()

        assertEquals(listOf("onDetach", "onDetach"), events, "release detaches each node that attached, once")
        assertTrue(nodes.none { it.isAttached })
        owner.dispose()
    }

    @Test
    fun aReplacementLayoutNodeThatFailsToUpdateTakesItsSlotAndIsReleasedOnce() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val events = mutableListOf<String>()
        child.declare(listOf(RecordingLayoutNodeElement("a", events)))
        val replaced = child.layoutNodes().single()
        events.clear()

        assertFailsWith<IllegalStateException> {
            child.declare(listOf(FailingUpdateLayoutNodeElement(events)))
        }
        assertEquals(listOf("onDetach", "create(failing)", "onAttach"), events, "the replaced node detaches first")
        assertFalse(replaced.isAttached)
        val replacement = child.layoutNodes().single()
        events.clear()

        child.onRelease()

        assertEquals(listOf("onDetach"), events, "release detaches the replacement, once")
        assertFalse(replacement.isAttached)
        owner.dispose()
    }

    @Test
    fun aWholeChainLayoutNodeWhoseUpdateThrewIsUpdatedAgainWhenDeclaredAgain() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val events = mutableListOf<String>()
        val declared = listOf(RecordingLayoutNodeElement("a", events), FailingUpdateOnceLayoutNodeElement(events))
        assertFailsWith<IllegalStateException> {
            child.declare(declared)
        }
        val nodes = child.layoutNodes()
        events.clear()

        child.declare(declared)

        assertEquals(
            listOf("update(retried)"),
            events,
            "only the node whose update threw is updated again",
        )
        assertEquals(nodes, child.layoutNodes())
        events.clear()

        child.onRelease()

        assertEquals(listOf("onDetach", "onDetach"), events, "release detaches each node once")
        owner.dispose()
    }

    @Test
    fun aLayoutNodeEnteringAStandingChainWhoseUpdateThrewIsUpdatedAgainWhenDeclaredAgain() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val events = mutableListOf<String>()
        val standing = RecordingLayoutNodeElement("a", events)
        child.declare(listOf(standing))
        val declared = listOf(standing, FailingUpdateOnceLayoutNodeElement(events))
        assertFailsWith<IllegalStateException> {
            child.declare(declared)
        }
        val nodes = child.layoutNodes()
        events.clear()

        child.declare(declared)

        assertEquals(
            listOf("update(retried)"),
            events,
            "only the node whose update threw is updated again",
        )
        assertEquals(nodes, child.layoutNodes())
        events.clear()

        child.onRelease()

        assertEquals(listOf("onDetach", "onDetach"), events, "release detaches each node once")
        owner.dispose()
    }

    @Test
    fun aLayoutNodeWhoseUpdateThrewTakesBackTheModifierDeclaredBeforeIt() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val events = mutableListOf<String>()
        val standing = SwingModifier.then(ValueLayoutNodeElement("a", events))
        child.applyDeclaredModifier(standing)
        assertFailsWith<IllegalStateException> {
            child.applyDeclaredModifier(SwingModifier.then(ValueLayoutNodeElement("failing", events)))
        }
        val nodes = child.layoutNodes()
        events.clear()

        child.applyDeclaredModifier(standing)

        assertEquals(
            listOf("update(a)"),
            events,
            "the node whose update threw is updated with the modifier declared again",
        )
        assertEquals(nodes, child.layoutNodes())
        events.clear()

        child.onRelease()

        assertEquals(listOf("onDetach"), events, "release detaches the node once")
        owner.dispose()
    }

    @Test
    fun aLayoutNodeUpdatedByAnElementDeclaringAnotherInheritableIsRefused() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        child.applyDeclaredModifier(SwingModifier.then(InheritableByInstanceElement(inheritable = false)))
        val node = child.layoutNodes().single()

        assertFailsWith<IllegalStateException> {
            child.applyDeclaredModifier(SwingModifier.then(InheritableByInstanceElement(inheritable = true)))
        }

        assertEquals(listOf(node), child.layoutNodes())
        assertTrue(node.isAttached)
        owner.dispose()
    }

    @Test
    fun anInheritableLayoutNodeUpdatedByAnAdditiveElementIsRefused() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        child.applyDeclaredModifier(SwingModifier.then(AdditiveByInstanceElement(additive = false)))
        val node = child.layoutNodes().single()

        assertFailsWith<IllegalArgumentException> {
            child.applyDeclaredModifier(SwingModifier.then(AdditiveByInstanceElement(additive = true)))
        }

        assertEquals(listOf(node), child.layoutNodes())
        assertTrue(node.isAttached)
        owner.dispose()
    }

    @Test
    fun inheritableParentDataItsParentRefusesIsRefusedBeforeALayoutNodeIsWritten() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JButton("child"))
        val events = mutableListOf<String>()
        child.declare(listOf(RecordingLayoutNodeElement("a", events)))
        events.clear()

        assertFailsWith<IllegalStateException> {
            child.declare(listOf(RecordingLayoutNodeElement("b", events), RefusedInheritableParentData))
        }

        assertEquals(emptyList(), events, "the refusal comes before the modifier writes a layout node")
        owner.dispose()
    }
}

/** Applies a modifier declaring [elements], in order. */
private fun SwingNodeHolder<*>.declare(elements: List<SwingModifier.Element>) =
    applyModifierDiff(elements.fold(SwingModifier as SwingModifier) { modifier, element -> modifier then element })

/** The layout nodes the holder's modifier records, in declaration order. */
private fun SwingNodeHolder<*>.layoutNodes(): List<ParentLayoutNode> =
    buildList { visitDeclaredNodes { if (it is ParentLayoutNode) add(it) } }

/** Inheritable parent data for a parent no component stands under. */
private data object RefusedInheritableParentData : ParentDataModifier {
    override val parentProtocol: ParentProtocol<*> = parentProtocolOf<Container>("refusing parent") { false }

    override val inheritable: Boolean get() = true

    override fun modifyParentData(parentData: Any?): Any? = parentData
}

/** A layout node element declaring [inheritable], which its node declares `false` whatever this says. */
private data class InheritableByInstanceElement(
    override val inheritable: Boolean,
) : ParentLayoutNodeElement<RecordingLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("inheritable" to inheritable)

    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override fun create(): RecordingLayoutNode = RecordingLayoutNode(mutableListOf()) {}

    override fun update(node: RecordingLayoutNode) = Unit
}

/** An inheritable layout node element declaring [additive]; one declaring the other value updates its node in place. */
private data class AdditiveByInstanceElement(
    override val additive: Boolean,
) : ParentLayoutNodeElement<InheritableLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("additive" to additive)

    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override val inheritable: Boolean get() = true

    override fun create(): InheritableLayoutNode = InheritableLayoutNode()

    override fun update(node: InheritableLayoutNode) = Unit
}

private class InheritableLayoutNode : ParentLayoutNode() {
    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override val inheritable: Boolean get() = true
}

/** A layout node element updating its node with [value], failing to update it with `"failing"`. */
private class ValueLayoutNodeElement(
    private val value: String,
    private val events: MutableList<String>,
) : ParentLayoutNodeElement<RecordingLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("value" to value, "events" to events)

    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override fun create(): RecordingLayoutNode {
        events += "create($value)"
        return RecordingLayoutNode(events) {}
    }

    override fun update(node: RecordingLayoutNode) {
        events += "update($value)"
        check(value != "failing") { "update() fails" }
    }

    override fun equals(other: Any?): Boolean = other is ValueLayoutNodeElement && other.value == value

    override fun hashCode(): Int = value.hashCode()
}

/** A layout node element whose node attaches and fails to be updated the first time only. */
private class FailingUpdateOnceLayoutNodeElement(
    private val events: MutableList<String>,
) : ParentLayoutNodeElement<RecordingLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("events" to events)

    private var failed = false

    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override fun create(): RecordingLayoutNode {
        events += "create(failing once)"
        return RecordingLayoutNode(events) {}
    }

    override fun update(node: RecordingLayoutNode) {
        if (!failed) {
            failed = true
            error("update() fails")
        }
        events += "update(retried)"
    }

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

/** A layout node element whose node cannot be created. */
private object FailingLayoutNodeElement : ParentLayoutNodeElement<RecordingLayoutNode>() {
    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override fun create(): RecordingLayoutNode = error("create() fails")

    override fun update(node: RecordingLayoutNode) = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

/** A layout node element whose node fails to be created the first time only. */
private class FailingOnceLayoutNodeElement(
    private val events: MutableList<String>,
) : ParentLayoutNodeElement<RecordingLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("events" to events)

    private var failed = false

    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override fun create(): RecordingLayoutNode {
        if (!failed) {
            failed = true
            error("create() fails")
        }
        events += "create(retried)"
        return RecordingLayoutNode(events) {}
    }

    override fun update(node: RecordingLayoutNode) {
        events += "update(retried)"
    }

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

/** A layout node element whose node attaches and then fails to be updated. */
private class FailingUpdateLayoutNodeElement(
    private val events: MutableList<String>,
) : ParentLayoutNodeElement<RecordingLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("events" to events)

    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override fun create(): RecordingLayoutNode {
        events += "create(failing)"
        return RecordingLayoutNode(events) {}
    }

    override fun update(node: RecordingLayoutNode): Unit = error("update() fails")

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}
