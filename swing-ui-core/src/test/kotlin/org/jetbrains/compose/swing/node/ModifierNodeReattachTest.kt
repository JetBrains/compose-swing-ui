// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A node attached to another composition attaches its modifier nodes again as its first pass attached them. */
class ModifierNodeReattachTest {
    @Test
    fun aMovedNodeReattachesInLifecycleOrderAndVisitsInDeclaredOrder() = runComposeSwingTest {
        val declaredOrder = listOf("property", "delegate", "visitor", "layout")
        val events = mutableListOf<String>()
        val sightings = mutableListOf<List<String>>()
        val visiting = VisitingNode(sightings)
        val modifier =
            SwingModifier
                .then(EventElement("property", events, delegated = true))
                .then(VisitingElement(visiting))
                .then(RecordingLayoutNodeElement("layout", events))
        val nested =
            composeInNestedComposition {
                SwingNode(factory = { JPanel(RecordingMeasurementLayout()) }) {
                    SwingNode(factory = { JPanel() }, modifier = modifier)
                }
            }
        assertEquals(
            listOf(
                "create(layout)",
                "onAttach delegate",
                "onAttach property",
                "update property",
                "onAttach",
                "update(layout)",
            ),
            events,
            "attachment callbacks follow declaration order",
        )
        assertEquals(listOf(declaredOrder), sightings, "the initial attachment visits all nodes")
        events.clear()
        sightings.clear()

        nested.moveContentOut()
        awaitIdle()
        nested.dispose()

        assertEquals(
            listOf(
                "onDetach",
                "onDetach property",
                "onDetach delegate",
                "onAttach delegate",
                "onAttach property",
                "update property",
                "onAttach",
                "update(layout)",
            ),
            events,
            "the move detaches in reverse order and reattaches in declaration order",
        )
        assertEquals(listOf(declaredOrder), sightings, "reattachment visits all nodes")
        assertEquals(
            declaredOrder,
            buildList { visiting.visitDeclaredNodes { add(it.label) } },
            "after the move the public visit still follows declaration order",
        )
    }

    @Test
    fun modifierNodesInsertedInTheMiddleAttachOnTheParentBeforeItsChild() = runComposeSwingTest {
        val events = mutableListOf<String>()
        val sightings = mutableListOf<List<String>>()
        val parentAnchor = VisitingElement(VisitingNode(sightings))
        val childAnchor = VisitingElement(VisitingNode(sightings))
        val parentTail = VisitingNode(sightings)
        val childTail = VisitingNode(sightings)
        var expanded by mutableStateOf(false)
        setContent {
            var parent = SwingModifier.then(EventElement("a", events)).then(parentAnchor)
            var child = SwingModifier.then(EventElement("e", events)).then(childAnchor)
            if (expanded) {
                parent = parent.then(EventElement("b", events)).then(EventElement("c", events))
                child = child.then(EventElement("f", events)).then(EventElement("g", events))
            }
            SwingNode(factory = { JPanel() }, modifier = parent.then(VisitingElement(parentTail))) {
                SwingNode(factory = { JPanel() }, modifier = child.then(VisitingElement(childTail)))
            }
        }
        assertEquals(listOf("onAttach a", "update a", "onAttach e", "update e"), events)
        val initialVisit = listOf("property", "visitor", "visitor")
        assertEquals(listOf(initialVisit, initialVisit, initialVisit, initialVisit), sightings)
        events.clear()
        sightings.clear()

        expanded = true
        awaitIdle()

        assertEquals(
            listOf(
                "onAttach b",
                "update b",
                "onAttach c",
                "update c",
                "onAttach f",
                "update f",
                "onAttach g",
                "update g",
            ),
            events,
        )
        assertEquals(emptyList(), sightings)
        assertTrue(parentTail.isAttached)
        assertTrue(childTail.isAttached)
    }

    @Test
    fun parkedMovableContentReattachesOnceUnderItsNewParent() = runComposeSwingTest {
        val events = mutableListOf<String>()
        var active by mutableStateOf(true)
        var inOriginalParent by mutableStateOf(true)
        val content =
            movableContentOf {
                ReusableContentHost(active) {
                    SwingNode(factory = { JButton() }, modifier = SwingModifier.then(EventElement("button", events)))
                }
            }
        setContent {
            SwingNode(factory = { JPanel() }) { if (inOriginalParent) content() }
            SwingNode(factory = { DestinationPanel() }) { if (!inOriginalParent) content() }
        }
        val original = onNodeOfType<JButton>().fetch()
        val destination = onNodeOfType<DestinationPanel>().fetch()
        assertEquals(listOf("onAttach button", "update button"), events)
        events.clear()

        active = false
        awaitIdle()
        assertNull(original.parent)
        assertEquals(listOf("onDetach button"), events)
        events.clear()

        inOriginalParent = false
        awaitIdle()
        assertEquals(emptyList(), events)

        active = true
        awaitIdle()
        assertSame(destination, onNodeOfType<JButton>().fetch().parent)
        assertEquals(listOf("onAttach button", "update button"), events)
    }

    private class DestinationPanel : JPanel()

    @Test
    fun removingTheMiddleOfThreeCompatibleElementsUpdatesTheSecondNodeAndDetachesTheThird() = runComposeSwingTest {
        val events = mutableListOf<String>()
        var middle by mutableStateOf(true)
        setContent {
            val first = SwingModifier.then(EventElement("a", events))
            SwingNode(
                factory = { JPanel() },
                modifier =
                    (
                        if (middle) {
                            first.then(
                                EventElement("b", events),
                            )
                        } else {
                            first
                        }
                    ).then(EventElement("c", events)),
            )
        }
        events.clear()

        middle = false
        awaitIdle()
        assertEquals(listOf("onDetach c", "update c"), events)

        events.clear()
        middle = true
        awaitIdle()
        assertEquals(listOf("update b", "onAttach c", "update c"), events)
    }

    /** Records when a node attaches, detaches or receives an element update. */
    private class EventElement(
        override val name: String,
        private val events: MutableList<String>,
        private val delegated: Boolean = false,
    ) : SwingModifier.NodeElement<JComponent, EventNode>() {
        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): EventNode = EventNode(name, events, delegated)

        override fun update(node: EventNode) {
            events += "update $name"
        }

        override fun equals(other: Any?): Boolean =
            other is EventElement && name == other.name && events === other.events && delegated == other.delegated

        override fun hashCode(): Int =
            31 * (31 * name.hashCode() + System.identityHashCode(events)) + delegated.hashCode()
    }

    private class EventNode(
        private val name: String,
        private val events: MutableList<String>,
        delegated: Boolean,
    ) : DelegatingNode<JComponent>() {
        private val contribution = if (delegated) EventDelegate(events) else null

        override fun onAttach() {
            contribution?.let { delegate(it) }
            events += "onAttach $name"
        }

        override fun onDetach() {
            events += "onDetach $name"
        }
    }

    private class EventDelegate(
        private val events: MutableList<String>,
    ) : SwingModifier.ComponentNode<JComponent>() {
        override fun onAttach() {
            events += "onAttach delegate"
        }

        override fun onDetach() {
            events += "onDetach delegate"
        }
    }

    /** An additive element whose node records, from each `onAttach`, the declared nodes it visits. */
    private class VisitingElement(
        private val node: VisitingNode,
    ) : SwingModifier.NodeElement<JComponent, VisitingNode>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("node" to node)

        override val targetType: Class<JComponent> get() = JComponent::class.java

        override fun create(): VisitingNode = node

        override fun update(node: VisitingNode) = Unit

        override fun equals(other: Any?): Boolean = other is VisitingElement && node === other.node

        override fun hashCode(): Int = System.identityHashCode(node)
    }

    private class VisitingNode(
        private val sightings: MutableList<List<String>>,
    ) : SwingModifier.ComponentNode<JComponent>() {
        override fun onAttach() {
            sightings.add(buildList { visitDeclaredNodes { add(it.label) } })
        }
    }

    private companion object {
        val SwingModifier.Node.label: String
            get() =
                when (this) {
                    is ParentLayoutNode -> "layout"
                    is VisitingNode -> "visitor"
                    is EventDelegate -> "delegate"
                    else -> "property"
                }
    }
}
