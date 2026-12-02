// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.jetbrains.compose.swing.node.CreatedNodeHolder
import org.jetbrains.compose.swing.node.ObserverModifierNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.attachedTo
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.runSwingTest
import javax.swing.JButton
import javax.swing.JComponent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame

/**
 * A component node whose element fails to update it once its `onAttach` has run comes apart once, is reused by an
 * equal declaration, and is updated by the next declaration that differs.
 */
class ModifierNodeUpdateFailureTest {
    @Test
    fun aChainAttachedWholeWhosePropertyNodeFailsToUpdateComesApartOnce() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())

        assertFailsWith<IllegalStateException> {
            holder.applyModifierDiff(
                SwingModifier.then(LifecycleElement("first", events)).then(LifecycleElement("failing", events)),
            )
        }
        events.clear()

        holder.resetModifierState()

        assertEquals(listOf("onDetach failing", "onDetach first"), events.sorted())
    }

    @Test
    fun aChainAttachedWholeWhoseSubscriptionNodeFailsToUpdateComesApartOnce() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())

        assertFailsWith<IllegalStateException> {
            holder.applyModifierDiff(
                SwingModifier
                    .then(LifecycleElement("first", events))
                    .then(LifecycleElement("failing", events)),
            )
        }
        events.clear()

        holder.resetModifierState()

        assertEquals(listOf("onDetach failing", "onDetach first"), events.sorted())
    }

    @Test
    fun aPropertyNodeEnteringAStandingChainThatFailsToUpdateComesApartOnce() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())
        holder.applyModifierDiff(SwingModifier.then(LifecycleElement("first", events)))
        events.clear()

        assertFailsWith<IllegalStateException> {
            holder.applyModifierDiff(
                SwingModifier.then(LifecycleElement("first", events)).then(LifecycleElement("failing", events)),
            )
        }
        assertEquals(listOf("onAttach failing"), events)
        events.clear()

        holder.resetModifierState()

        assertEquals(listOf("onDetach failing", "onDetach first"), events.sorted())
    }

    @Test
    fun aReplacementSubscriptionNodeThatFailsToUpdateTakesItsSlotAndComesApartOnce() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())
        holder.applyModifierDiff(SwingModifier.then(OtherSubscriptionElement(events)))
        events.clear()

        assertFailsWith<IllegalStateException> {
            holder.applyModifierDiff(SwingModifier.then(LifecycleElement("failing", events)))
        }
        assertEquals(listOf("onDetach other", "onAttach failing"), events, "the replaced node comes apart")
        events.clear()

        holder.resetModifierState()

        assertEquals(listOf("onDetach failing"), events, "the replacement comes apart once")
    }

    @Test
    fun aSubscriptionNodeWhoseUpdateThrewIsReusedWhenDeclaredAgainAndUpdatedByTheNextChangedDeclaration() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())
        val element = FailingOnceElement("once", events)
        assertFailsWith<IllegalStateException> { holder.applyModifierDiff(SwingModifier.then(element)) }

        holder.applyModifierDiff(SwingModifier.then(element))

        assertEquals(listOf("onAttach once"), events, "an equal declaration reuses the node whose update threw")

        val next = FailingOnceElement("once", events, failsFirstUpdate = false)
        holder.applyModifierDiff(SwingModifier.then(next))

        assertEquals(listOf("onAttach once", "update once"), events, "the next changed declaration updates it")
        assertSame(element.created.single(), next.updated.single())
        events.clear()

        holder.resetModifierState()

        assertEquals(listOf("onDetach once"), events)
    }

    @Test
    fun anAdditiveNodeWhoseInPlaceUpdateThrewIsReusedWhenDeclaredAgainAndUpdatedByTheNextChangedDeclaration() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())
        val first = FailingOnceElement("once", events)
        assertFailsWith<IllegalStateException> { holder.applyModifierDiff(SwingModifier.then(first)) }
        holder.applyModifierDiff(SwingModifier.then(first))
        events.clear()

        val second = FailingOnceElement("once", events)
        assertFailsWith<IllegalStateException> { holder.applyModifierDiff(SwingModifier.then(second)) }

        holder.applyModifierDiff(SwingModifier.then(second))

        assertEquals(emptyList(), events, "an equal declaration reuses the node whose in-place update threw")

        val third = FailingOnceElement("once", events, failsFirstUpdate = false)
        holder.applyModifierDiff(SwingModifier.then(third))

        assertEquals(listOf("update once"), events, "the next changed declaration updates it")
        assertSame(
            first.created.single(),
            third.updated.single(),
            "the node created on the first, failed apply is the one updated by the next changed declaration",
        )
        events.clear()

        holder.resetModifierState()

        assertEquals(listOf("onDetach once"), events, "resetModifierState detaches the node that was created")
    }

    @Test
    fun aRetainedNodeWhoseSiblingUpdateThrewIsReusedWhenDeclaredAgainWithEqualElements() {
        val updates = ArrayList<String>()
        val failing = UpdateSwitch()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())
        holder.applyModifierDiff(
            SwingModifier.then(SteadyElement("steady", updates)).then(ValuedElement("first", updates, failing)),
        )
        updates.clear()
        failing.armed = true
        assertFailsWith<IllegalStateException> {
            holder.applyModifierDiff(
                SwingModifier.then(SteadyElement("steady", updates)).then(ValuedElement("second", updates, failing)),
            )
        }
        failing.armed = false
        updates.clear()

        holder.applyModifierDiff(
            SwingModifier.then(SteadyElement("steady", updates)).then(ValuedElement("second", updates, failing)),
        )

        assertEquals(
            emptyList(),
            updates,
            "every retained node is reused, as its element equals the one it was last given",
        )

        holder.applyModifierDiff(
            SwingModifier.then(SteadyElement("steady", updates)).then(ValuedElement("third", updates, failing)),
        )

        assertEquals(listOf("third"), updates, "the next changed declaration updates the node whose element differs")
    }

    @Test
    fun aKeyedReplacementWhoseUpdateThrewIsReusedWhenDeclaredAgainAndUpdatedByTheNextChangedDeclaration() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())
        holder.applyModifierDiff(SwingModifier.then(LifecycleElement("key", events)))
        val element = FailingOnceElement("key", events)
        assertFailsWith<IllegalStateException> { holder.applyModifierDiff(SwingModifier.then(element)) }
        events.clear()

        holder.applyModifierDiff(SwingModifier.then(element))

        assertEquals(emptyList(), events, "an equal declaration reuses the node whose update threw")

        val next = FailingOnceElement("key", events, failsFirstUpdate = false)
        holder.applyModifierDiff(SwingModifier.then(next))

        assertEquals(listOf("update key"), events, "the next changed declaration updates it")
        assertSame(element.created.single(), next.updated.single())
        events.clear()

        holder.resetModifierState()

        assertEquals(listOf("onDetach key"), events)
    }

    @Test
    fun aPropertyNodeWhoseUpdateThrewTakesBackTheModifierDeclaredBeforeIt() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())
        val declaredBefore = SwingModifier.then(SlotValueElement("a", events))
        holder.applyModifierDiff(declaredBefore)
        val failing = SwingModifier.then(SlotValueElement("failing", events))
        assertFailsWith<IllegalStateException> { holder.applyModifierDiff(failing) }
        events.clear()

        holder.applyModifierDiff(failing)

        assertEquals(emptyList(), events, "an equal declaration reuses the node whose update threw")

        holder.applyModifierDiff(declaredBefore)

        assertEquals(
            listOf("update a"),
            events,
            "the node whose update threw is updated with the modifier declared before it",
        )
        events.clear()

        holder.resetModifierState()

        assertEquals(listOf("onDetach slot"), events)
    }

    @Test
    fun aFailedContributionCanResolveAfterTheNextValidDeclaration() = runSwingTest {
        val button = JButton("Save")
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(button).attachedTo(owner)
        val phase = mutableIntStateOf(0)
        val failure = IllegalStateException("Contribution failed")
        try {
            holder.applyModifierDiff(
                SwingModifier then
                    TooltipContribution {
                        if (phase.intValue != 0) throw failure
                        "first"
                    },
            )
            assertEquals("first", button.toolTipText)

            phase.intValue = 1
            val thread = Thread.currentThread()
            val previous = thread.uncaughtExceptionHandler
            var reported: Throwable? = null
            thread.setUncaughtExceptionHandler { _, thrown -> reported = thrown }
            try {
                Snapshot.sendApplyNotifications()
            } finally {
                thread.setUncaughtExceptionHandler(previous)
            }
            assertSame(failure, reported)
            assertEquals("first", button.toolTipText)

            holder.applyModifierDiff(SwingModifier then TooltipContribution { "next" })
            assertEquals("next", button.toolTipText)
        } finally {
            holder.resetModifierState()
            owner.dispose()
        }
    }

    @Test
    fun aNodeWhoseOnAttachThrowsIsDetachedAndTheNodesMarkedAfterItAreUnwound() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())
        val watched = mutableIntStateOf(0)
        val first = LifecycleElement("first", events)
        val failing = FailingAttachElement(watched)
        val last = LifecycleElement("last", events)

        assertFailsWith<IllegalStateException> {
            holder.applyModifierDiff(SwingModifier.then(first).then(failing).then(last))
        }

        val failingNode = failing.created.single()
        assertFalse(
            failingNode.isAttached,
            "a node whose onAttach threw must be detached, not left attached with no slot holding it",
        )
        assertIs<ModifierNodeDetachedCancellationException>(
            failingNode.cancellation,
            "detaching the node must cancel what its coroutine scope started during the failed onAttach",
        )
        watched.intValue = 1
        Snapshot.sendApplyNotifications()
        assertFalse(failingNode.changed, "a node whose onAttach threw must not still hear a change to what it read")

        val lastNode = last.created.single()
        assertFalse(
            lastNode.isAttached,
            "a node marked attached while the chain was walked, but whose onAttach never got a turn, must be unwound",
        )
        assertEquals(
            listOf("onAttach first"),
            events,
            "the node standing before the failure ran; neither the failing node nor the one behind it runs onDetach",
        )
        events.clear()

        holder.resetModifierState()

        assertEquals(listOf("onDetach first"), events, "the node still standing before the failure detaches on reset")
    }

    @Test
    fun aNodeThatFailsToCreateUnwindsTheNodesMarkedBeforeItInTheSameChainWalk() {
        val events = ArrayList<String>()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())
        val first = LifecycleElement("first", events)

        assertFailsWith<IllegalStateException> {
            holder.applyModifierDiff(SwingModifier.then(first).then(FailingCreateElement))
        }

        val node = first.created.single()
        assertFalse(
            node.isAttached,
            "a node marked attached while a later element in the same chain walk failed to create must be unwound",
        )
        assertEquals(emptyList(), events, "a node whose onAttach never ran must not run onDetach either")
    }

    private data class TooltipContribution(
        private val value: () -> String,
    ) : SwingModifier.NodeElement<JComponent, TooltipContribution.Node>() {
        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): Node = Node(value)

        override fun update(node: Node) {
            node.value = value
        }

        class Node(
            var value: () -> String,
        ) : SwingModifier.ComponentNode<JComponent>(),
            PropertyModifierNode {
            override fun ComponentPropertyScope.applyProperties() {
                set(ComponentProperties.toolTipText, value())
            }
        }
    }

    /**
     * An element under [key] whose update fails the first time only unless [failsFirstUpdate] is `false`, recording
     * its node's lifecycle.
     */
    private class FailingOnceElement(
        val key: String,
        private val events: MutableList<String>,
        failsFirstUpdate: Boolean = true,
    ) : SwingModifier.NodeElement<JComponent, LifecycleNode>() {
        override val declaredValues: Map<String, Any?> get() =
            mapOf(
                "key" to key,
                "events" to events,
            )

        val created = ArrayList<LifecycleNode>()
        val updated = ArrayList<LifecycleNode>()
        private var failed = !failsFirstUpdate

        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): LifecycleNode = LifecycleNode(key, events).also { created += it }

        override fun update(node: LifecycleNode) {
            if (!failed) {
                failed = true
                error("update fails")
            }
            events += "update $key"
            updated += node
        }

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    /** Whether [ValuedElement]s fail to update their node. */
    private class UpdateSwitch {
        var armed = false
    }

    /** An element whose node records its updates in [updates] and whose equality ignores nothing it declares. */
    private class SteadyElement(
        val key: String,
        private val updates: MutableList<String>,
    ) : SwingModifier.NodeElement<JComponent, LifecycleNode>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("key" to key, "updates" to updates)

        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): LifecycleNode = LifecycleNode(key, ArrayList())

        override fun update(node: LifecycleNode) {
            updates += key
        }

        override fun equals(other: Any?): Boolean =
            other is SteadyElement && key == other.key && updates === other.updates

        override fun hashCode(): Int = 31 * key.hashCode() + System.identityHashCode(updates)
    }

    /** An element that records its [value] when its node is updated, failing while [failing] is armed. */
    private class ValuedElement(
        private val value: String,
        private val updates: MutableList<String>,
        private val failing: UpdateSwitch,
    ) : SwingModifier.NodeElement<JComponent, LifecycleNode>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("value" to value, "updates" to updates)

        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): LifecycleNode = LifecycleNode("valued", ArrayList())

        override fun update(node: LifecycleNode) {
            check(!failing.armed) { "update fails" }
            updates += value
        }

        override fun equals(other: Any?): Boolean =
            other is ValuedElement && value == other.value && updates === other.updates

        override fun hashCode(): Int = 31 * value.hashCode() + System.identityHashCode(updates)
    }

    /** A property element whose one slot's node is updated with [value], failing to update it with `"failing"`. */
    private class SlotValueElement(
        private val value: String,
        private val events: MutableList<String>,
    ) : SwingModifier.NodeElement<JComponent, LifecycleNode>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("value" to value, "events" to events)

        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): LifecycleNode = LifecycleNode("slot", events)

        override fun update(node: LifecycleNode) {
            events += "update $value"
            check(value != "failing") { "update fails" }
        }

        override fun equals(other: Any?): Boolean =
            other is SlotValueElement && value == other.value && events === other.events

        override fun hashCode(): Int = 31 * value.hashCode() + System.identityHashCode(events)
    }

    /**
     * An element keyed by [name] that records its node's lifecycle, and whose update fails when [name] is
     * `"failing"`.
     */
    private class LifecycleElement(
        override val name: String,
        private val events: MutableList<String>,
    ) : SwingModifier.NodeElement<JComponent, LifecycleNode>() {
        val created = ArrayList<LifecycleNode>()

        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): LifecycleNode = LifecycleNode(name, events).also { created += it }

        override fun update(node: LifecycleNode) {
            check(name != "failing") { "update fails" }
        }

        override fun equals(other: Any?): Boolean =
            other is LifecycleElement && name == other.name && events === other.events

        override fun hashCode(): Int = 31 * name.hashCode() + System.identityHashCode(events)
    }

    /** A subscription element of another kind than [LifecycleElement], recording its node's lifecycle. */
    private class OtherSubscriptionElement(
        private val events: MutableList<String>,
    ) : SwingModifier.NodeElement<JComponent, LifecycleNode>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("events" to events)

        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): LifecycleNode = LifecycleNode("other", events)

        override fun update(node: LifecycleNode) = Unit

        override fun equals(other: Any?): Boolean = other is OtherSubscriptionElement && events === other.events

        override fun hashCode(): Int = System.identityHashCode(events)
    }

    private class LifecycleNode(
        private val name: String,
        private val events: MutableList<String>,
    ) : SwingModifier.ComponentNode<JComponent>() {
        override fun onAttach() {
            events += "onAttach $name"
        }

        override fun onDetach() {
            events += "onDetach $name"
        }
    }

    /** An additive element whose node opens a coroutine scope and observes [watched] before failing to attach. */
    private class FailingAttachElement(
        private val watched: MutableIntState,
    ) : SwingModifier.NodeElement<JComponent, FailingAttachNode>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("watched" to watched)

        val created = ArrayList<FailingAttachNode>()

        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): FailingAttachNode = FailingAttachNode(watched).also { created += it }

        override fun update(node: FailingAttachNode) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    /**
     * A node whose `onAttach` launches a coroutine on its own scope and observes [watched], recording the
     * cancellation its scope receives and whether it is told of a later change, then fails to attach.
     */
    private class FailingAttachNode(
        private val watched: MutableIntState,
    ) : SwingModifier.ComponentNode<JComponent>(),
        ObserverModifierNode {
        var cancellation: Throwable? = null
        var changed = false

        override fun onAttach() {
            coroutineScope.launch {
                try {
                    awaitCancellation()
                } catch (cancelled: CancellationException) {
                    cancellation = cancelled
                    throw cancelled
                }
            }
            observeReads { watched.intValue }
            error("onAttach fails")
        }

        override fun onObservedReadsChanged() {
            changed = true
        }
    }

    /** A subscription element whose node cannot be created. */
    private object FailingCreateElement : SwingModifier.NodeElement<JComponent, LifecycleNode>() {
        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): LifecycleNode = error("create fails")

        override fun update(node: LifecycleNode) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }
}
