// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.RecordingLayout
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.parentProtocolOf
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.DeclaredNodesListener
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.invalidateProperties
import org.jetbrains.compose.swing.modifier.layout.LayoutConstraintElement
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.style.Inset
import org.jetbrains.compose.swing.style.InsetLayout
import org.jetbrains.compose.swing.style.InsetNode
import org.jetbrains.compose.swing.style.PlainProbe
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.BorderLayout
import java.awt.Color
import java.awt.FlowLayout
import java.beans.PropertyChangeListener
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DelegatingNodeTest {
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aNestedDelegateIsResetAndReattachedWhenItsDelegatorIsParked(removeOnDetach: Boolean) = runComposeSwingTest {
        val events = mutableListOf<String>()
        val leaf = LifecycleNode("leaf", events)
        val inner =
            Host(
                attached = { add(leaf) },
                detached = { if (removeOnDetach) remove(leaf) },
            )
        val outer = Host().apply { add(inner) }
        val sightings = mutableListOf<List<SwingModifier.Node>>()
        val later = LifecycleNode("later", events) { sightings += declarations() }
        var active by mutableStateOf(true)
        setContent {
            ReusableContentHost(active) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then NodeElement(outer) then NodeElement(later),
                )
            }
        }
        assertEquals(listOf(outer, inner, leaf, later), sightings.single())
        assertEquals(listOf("leaf attach", "later attach"), events)

        active = false
        awaitIdle()
        assertEquals(
            listOf("leaf attach", "later attach", "later reset", "leaf reset", "later detach", "leaf detach"),
            events,
        )
        assertFalse(leaf.isAttached)

        active = true
        awaitIdle()
        assertEquals(listOf(outer, inner, leaf, later), sightings.last())
        assertEquals(listOf("leaf attach", "later attach"), events.takeLast(2))
    }

    @Test
    fun ordinaryAndDelegatedNodesArePassedOverInOrderAfterDynamicEdits() = runComposeSwingTest {
        val host = Host()
        val first = LifecycleNode("first", mutableListOf())
        val middle = LifecycleNode("middle", mutableListOf())
        val last = LifecycleNode("last", mutableListOf())
        host.add(first)
        host.add(middle)
        host.add(last)
        val later = LifecycleNode("later", mutableListOf())
        setContent {
            SwingNode(
                factory = { ListeningLabel() },
                modifier =
                    SwingModifier then NodeElement(host) then NodeElement(later),
            )
        }
        val label = onNodeOfType<ListeningLabel>()
        label.assertProperty(listOf(listOf(host, first, middle, last, later))) { handoffs }

        assertSame(first, host.add(first))
        host.remove(middle)
        awaitIdle()
        label.assertProperty(listOf(host, first, last, later)) { handoffs.last() }
        label.assertProperty(2) { handoffs.size }
        assertFalse(middle.isAttached)
        assertTrue(first.isAttached && last.isAttached)

        host.remove(first)
        host.remove(last)
        assertEquals(listOf(host, later), host.declarations())
    }

    @Test
    fun attachedDelegatesContributeInPlaceAndTheirRemovalRevealsTheEarlierValue() = runComposeSwingTest {
        val early = NameNode("first")
        val nested = NameNode("nested")
        val late = NameNode("later")
        val first = Host().apply { add(early) }
        val branch = Host().apply { add(nested) }
        val second = Host().apply { add(branch) }
        var includeLast by mutableStateOf(true)
        setContent {
            val modifier = SwingModifier then NodeElement(first) then NodeElement(second)
            SwingNode(
                factory = { JLabel().apply { toolTipText = "original" } },
                modifier = if (includeLast) modifier.property(ComponentProperties.toolTipText, "outer") else modifier,
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("outer") { toolTipText }
        val component = label.fetch()
        component.foreground = Color.MAGENTA
        first.add(late)
        early.value = "updated"
        early.invalidateProperties()
        label.assertProperty("outer") { toolTipText }
        label.assertProperty(Color.MAGENTA) { foreground }

        includeLast = false
        awaitIdle()
        label.assertProperty("nested") { toolTipText }
        second.remove(branch)
        label.assertProperty("later") { toolTipText }
        first.remove(late)
        label.assertProperty("updated") { toolTipText }
        first.remove(early)
        label.assertProperty("original") { toolTipText }
        label.assertProperty(Color.MAGENTA) { foreground }
    }

    @Test
    fun aStyleSuppliedDelegatorAppliesItsNestedTooltip() = runComposeSwingTest {
        var showTooltip by mutableStateOf(false)
        val tooltip = stylePropertyOf<String> { value -> NodeElement(Host().apply { add(NameNode(value)) }) }
        setContent {
            SwingNode(
                factory = { JLabel().apply { toolTipText = "original" } },
                modifier = SwingModifier.styleable { if (showTooltip) tooltip.provide("styled") },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("original") { toolTipText }

        showTooltip = true
        awaitIdle()

        label.assertProperty("styled") { toolTipText }
    }

    @Test
    fun attachedDelegatesAndOrdinaryListenersReadTheLatestCallbackOnce() = runComposeSwingTest {
        val calls = mutableListOf<String>()
        val delegated = ListenerNode { calls += "delegate 0" }
        val direct = ListenerNode { calls += "direct 0" }
        val host = Host().apply { add(delegated) }
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host) then NodeElement(direct))
        }
        val component = onNodeOfType<JLabel>().fetch()
        component.name = "first"
        delegated.callback = { calls += "delegate 1" }
        direct.callback = { calls += "direct 1" }
        component.name = "second"
        host.remove(delegated)
        component.name = "third"

        assertEquals(listOf("delegate 0", "direct 0", "delegate 1", "direct 1", "direct 1"), calls)
        assertEquals(1, delegated.detaches)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aDelegateAddedToALaterNodeAttachesOnce(reinstall: Boolean) = runComposeSwingTest {
        val calls = mutableListOf<String>()
        val listener = ListenerNode { calls += "name changed" }
        val later = Host()
        if (reinstall) later.add(listener)
        val earlier =
            Host(attached = {
                if (reinstall) later.remove(listener)
                later.add(listener)
                component.name = "during attach"
            })
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then NodeElement(earlier) then NodeElement(later),
            )
        }
        assertEquals(listOf("name changed"), calls)
        val component = later.component
        component.name = "after attach"
        later.remove(listener)
        component.name = "after detach"

        assertEquals(listOf("name changed", "name changed"), calls)
        assertEquals(1, listener.detaches)
        component.name = null
    }

    @Test
    fun aFailedAttachCleansUpDelegatesAddedToALaterNode() = runSwingTest {
        val failure = IllegalStateException("earlier attach")
        val calls = mutableListOf<String>()
        val listener = ListenerNode { calls += "name changed" }
        val events = mutableListOf<String>()
        val later = Host().apply { add(LifecycleNode("preinstalled", events)) }
        val branch = Host().apply { add(listener) }
        var target: JLabel? = null
        val earlier =
            Host(attached = {
                target = component
                later.add(branch)
                component.name = "during attach"
                throw failure
            })
        val parent = Recomposer(Dispatchers.Swing)
        try {
            val thrown =
                assertFailsWith<IllegalStateException> {
                    JPanel().setContent(parent = parent) {
                        SwingNode(
                            factory = { JLabel() },
                            modifier = SwingModifier then NodeElement(earlier) then NodeElement(later),
                        )
                    }
                }
            assertSame(failure, thrown)
        } finally {
            parent.cancel()
        }
        checkNotNull(target).name = "after failure"

        assertEquals(listOf("name changed"), calls)
        assertEquals(1, listener.detaches)
        assertTrue(events.isEmpty())
        assertFalse(listener.isAttached || branch.isAttached || later.isAttached)
    }

    @Test
    fun dynamicallyAddedLayoutDelegatesReachTheParentAlongsideOrdinaryLayout() = runComposeSwingTest {
        val first = InsetNode(2)
        val last = InsetNode(3)
        val layout = InsetLayout()
        val host = Host().apply { add(first) }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host) then Inset(8))
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(listOf(2, 8)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }

        val data = ParentDataNode()
        host.add(last)
        host.add(data)
        label.assertProperty("delegated data") { layout.parentDataOf(this) }
        label.assertProperty(listOf(3, 8)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }
        host.remove(last)
        label.assertProperty(listOf(2, 8)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }
        assertFalse(last.isAttached)
        host.remove(data)
        label.assertProperty(null) { layout.parentDataOf(this) }
        host.remove(first)
        label.assertProperty(listOf(8)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }
    }

    @Test
    fun layoutDelegatesOfStyleNodesReachTheMeasuringParent() = runComposeSwingTest {
        val layout = InsetLayout()
        val property = stylePropertyOf<Int> { amount -> NodeElement(Host().apply { add(InsetNode(amount)) }) }
        var present by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { ListeningLabel() },
                    modifier = SwingModifier.styleable(PlainProbe) { if (present) property.provide(4) },
                )
            }
        }
        val label = onNodeOfType<ListeningLabel>()
        label.assertProperty(emptyList()) { layout.elementsOf(this) }

        present = true
        awaitIdle()
        label.assertProperty(4) {
            handoffs
                .last()
                .filterIsInstance<InsetNode>()
                .single()
                .amount
        }
        label.assertProperty(true) {
            val inset = handoffs.last().filterIsInstance<InsetNode>().single()
            layout.elementsOf(this).singleOrNull() === inset
        }

        present = false
        awaitIdle()
        label.assertProperty(emptyList()) { layout.elementsOf(this) }
    }

    @Test
    fun aDelegatorUpdatedInPlaceThatTogglesALayoutDelegateReachesTheParent() = runComposeSwingTest {
        val layout = InsetLayout()
        val host = Host()
        val data = InsetNode(5)
        var present by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier = SwingModifier then TogglingElement(host, data, present) then Inset(8),
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(listOf(8)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }

        present = true
        awaitIdle()
        label.assertProperty(listOf(5, 8)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }

        present = false
        awaitIdle()
        label.assertProperty(listOf(8)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }
    }

    @Test
    fun aStockParentRejectsALiveLayoutDelegate() = runComposeSwingTest {
        val host = Host()
        val protocol = parentProtocolOf<JPanel>("panel")
        val layout = NodeMark("live", parentProtocol = protocol).create()
        val stock = RecordingLayout(FlowLayout())
        setContent {
            SwingNode(factory = { JPanel(stock) }) {
                SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host))
            }
        }

        val refusal = assertFailsWith<IllegalStateException> { host.add(layout) }

        assertTrue("never interprets parent-layout declarations" in refusal.message.orEmpty())
        onNodeOfType<JLabel>().assertProperty(true) { stock.registrations.all { it.constraints == null } }
    }

    @Test
    fun aMovedDelegateContributesUnderTheDestination() = runComposeSwingTest {
        val first = InsetLayout()
        val second = InsetLayout()
        val inset = InsetNode(4)
        val peer = KeyedHost("provider").apply { add(inset) }
        val later = KeyedHost("reader")
        var moved by mutableStateOf(false)
        val content =
            movableContentOf {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then NodeElement(peer) then NodeElement(later),
                )
            }
        setContent {
            SwingNode(factory = { JPanel(first) }) { if (!moved) content() }
            SwingNode(factory = { JPanel(second) }) { if (moved) content() }
        }
        val label = onNodeOfType<JLabel>()
        val original = label.fetch()
        assertSame(inset, first.elementsOf(original).single())

        inset.amount = 7
        moved = true
        awaitIdle()

        assertSame(original, label.fetch())
        assertSame(second, original.parent.layout)
        assertSame(inset, second.elementsOf(original).single())
        label.assertProperty(7) { (second.elementsOf(this).single() as InsetNode).amount }
        assertSame(peer, later.findNearestAncestor("provider"))
    }

    @Test
    fun aDelegateAddedInOnAttachIsVisibleToALaterNodesOnAttach() = runComposeSwingTest {
        var lateAttaches = 0
        val late =
            object : Host(attached = { lateAttaches++ }), TraversableNode {
                override val traverseKey: String get() = "late"
            }
        val sibling = Host()
        var seen: TraversableNode? = null
        val reader = LifecycleNode("reader", mutableListOf()) { seen = findNearestAncestor("late") }
        val outer = Host()
        val first =
            Host(
                attached = {
                    sibling.add(late)
                    outer.add(reader)
                },
            )
        outer.add(first)
        outer.add(sibling)
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(outer))
        }

        assertSame(late, seen)
        assertEquals(1, lateAttaches)
    }

    @Test
    fun preinstalledDelegatesAttachNewestFirstBeforeTheirDelegator() = runComposeSwingTest {
        val events = mutableListOf<String>()
        val host = Host(attached = { events += "host attach" })
        host.add(LifecycleNode("a", events))
        host.add(LifecycleNode("b", events))
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host))
        }

        assertEquals(listOf("b attach", "a attach", "host attach"), events)
    }

    @Test
    fun nestedPreinstalledDelegatesAttachNewestFirstAtEveryLevel() = runComposeSwingTest {
        val events = mutableListOf<String>()
        val inner = Host(attached = { events += "inner attach" })
        inner.add(LifecycleNode("i1", events))
        inner.add(LifecycleNode("i2", events))
        val outer = Host(attached = { events += "outer attach" })
        outer.add(LifecycleNode("a", events))
        outer.add(inner)
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(outer))
        }

        assertEquals(listOf("i2 attach", "i1 attach", "inner attach", "a attach", "outer attach"), events)
    }

    @Test
    fun aKeptDelegateRemovedInOnAttachAfterAMoveAttachesFirstAndThenDetaches() = runComposeSwingTest {
        val events = mutableListOf<String>()
        val kept = LifecycleNode("kept", events)
        var attaches = 0
        val host =
            Host(
                attached = {
                    attaches++
                    if (attaches > 1) remove(kept)
                },
            ).apply { add(kept) }
        var moved by mutableStateOf(false)
        val content =
            movableContentOf {
                SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host))
            }
        setContent {
            val context = rememberCompositionContext()
            NestedContentHost(parent = context) {
                SwingNode(factory = { JPanel() }) { if (!moved) content() }
            }
            SwingNode(factory = { JPanel() }) { if (moved) content() }
        }
        assertEquals(listOf("kept attach"), events)

        moved = true
        awaitIdle()

        assertEquals(2, attaches)
        assertEquals(listOf("kept attach", "kept detach", "kept attach", "kept detach"), events)
        assertFalse(kept.isAttached)
        assertEquals(listOf(host), host.declarations())
    }

    @Test
    fun nearestAncestorVisitsNestedDelegatesAndStopsBeforeTheCaller() = runComposeSwingTest {
        val outer = KeyedHost("root")
        val previous = KeyedHost("match")
        val leaf = KeyedHost("match")
        val branch = KeyedHost("branch").apply { add(leaf) }
        val after = KeyedHost("match")
        outer.add(previous)
        outer.add(branch)
        outer.add(after)
        val reader = KeyedHost("reader")
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(outer)) {
                SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(reader))
            }
        }
        assertSame(previous, leaf.findNearestAncestor("match"))
        assertSame(branch, leaf.findNearestAncestor("branch"))
        assertSame(outer, leaf.findNearestAncestor("root"))
        assertNull(leaf.findNearestAncestor("missing"))
        val seen = mutableListOf<TraversableNode>()
        reader.traverseAncestors("match") { seen.add(it) }
        assertEquals(listOf<TraversableNode>(after, leaf, previous), seen)

        branch.remove(leaf)
        seen.clear()
        reader.traverseAncestors("match") { seen.add(it) }
        assertEquals(listOf<TraversableNode>(after, previous), seen)
    }

    @Test
    fun delegatedContributionsFollowTheirLocalMap() = runComposeSwingTest {
        val local = staticCompositionLocalOf { "initial" }
        var title by mutableStateOf("first")
        val node =
            object : SwingModifier.ComponentNode<JLabel>(), PropertyModifierNode, CompositionLocalConsumerModifierNode {
                override fun ComponentPropertyScope.applyProperties() {
                    set(ComponentProperties.toolTipText, currentValueOf(local))
                }
            }
        val host = Host().apply { add(node) }
        setContent {
            CompositionLocalProvider(local provides title) {
                SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host))
            }
        }
        onNodeOfType<JLabel>().assertProperty("first") { toolTipText }
        title = "second"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("second") { toolTipText }
    }

    @Test
    fun delegatedStockConstraintFollowsItsLocalMap() = runComposeSwingTest {
        val layout = BorderLayout()
        val local = staticCompositionLocalOf { BorderLayout.WEST }
        var region by mutableStateOf(BorderLayout.WEST)
        val protocol = parentProtocolOf<JPanel>("border parent") { it.layout === layout }
        val data = mockk<ParentDataModifier>(relaxed = true)
        every { data.parentProtocol } returns protocol
        val node = object : ParentLayoutNode(), ParentDataModifier by data, CompositionLocalConsumerModifierNode {}
        every { data.modifyParentData(null) } answers { node.currentValueOf(local) }
        val host = Host().apply { add(node) }
        val modifier = SwingModifier then NodeElement(host)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                CompositionLocalProvider(local provides region) {
                    SwingNode(factory = { JLabel() }, modifier = modifier)
                }
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(BorderLayout.WEST) { layout.getConstraints(this) }

        region = BorderLayout.EAST
        awaitIdle()

        label.assertProperty(BorderLayout.EAST) { layout.getConstraints(this) }
        label.assertProperty(null) { layout.getLayoutComponent(BorderLayout.WEST) }
    }

    @Test
    fun anAttachedDelegateThatThrowsCleansUpOnceAndSuppressesItsCleanupFailure() = runComposeSwingTest {
        val host = Host()
        val attachFailure = IllegalStateException("delegate attach")
        val detachFailure = IllegalArgumentException("delegate cleanup")
        val events = mutableListOf<String>()
        val first = LifecycleNode("first", events)
        val failing =
            Host(
                attached = {
                    events += "failing attach"
                    throw attachFailure
                },
                detached = {
                    events += "failing detach"
                    throw detachFailure
                },
            )
        val unstarted = LifecycleNode("unstarted", events)
        val nested =
            Host().apply {
                add(first)
                add(failing)
                add(unstarted)
            }
        setContent { SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host)) }

        assertSame(attachFailure, assertFailsWith<IllegalStateException> { host.add(nested) })
        assertEquals(listOf(detachFailure), attachFailure.suppressed.toList())
        assertEquals(listOf("unstarted attach", "failing attach", "unstarted detach", "failing detach"), events)
        assertFalse(first.isAttached || failing.isAttached || unstarted.isAttached || nested.isAttached)
        assertEquals(listOf<SwingModifier.Node>(host), host.declarations())
    }

    @Test
    fun aDelegateRemovedByALaterDetachCallbackDetachesOnceAndTheRemainingOnesStillDetach() = runComposeSwingTest {
        val events = mutableListOf<String>()
        val host = Host()
        val a = LifecycleNode("a", events)
        val b = LifecycleNode("b", events)
        val c = LifecycleNode("c", events, detached = { host.remove(b) })
        host.add(a)
        host.add(b)
        host.add(c)
        var shown by mutableStateOf(true)
        setContent {
            if (shown) SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host))
        }
        events.clear()

        shown = false
        awaitIdle()

        assertEquals(listOf("c detach", "b detach", "a detach"), events)
        assertFalse(a.isAttached || b.isAttached || c.isAttached)
    }

    @Test
    fun aDelegateRemovedByAnEarlierAttachCallbackNeverAttachesAndTheRemainingOnesStillAttach() = runComposeSwingTest {
        val events = mutableListOf<String>()
        val host = Host()
        val a = LifecycleNode("a", events)
        val b = LifecycleNode("b", events)
        val c = LifecycleNode("c", events, attached = { host.remove(b) })
        host.add(a)
        host.add(b)
        host.add(c)

        setContent { SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host)) }

        assertEquals(listOf("c attach", "a attach"), events)
        assertFalse(b.isAttached)
        assertTrue(a.isAttached && c.isAttached)
    }

    @Test
    fun delegatesRemovedByTheirOwnAndEarlierDetachCallbacksDetachOnceAndTheRemainingOnesStillDetach() =
        runComposeSwingTest {
            val events = mutableListOf<String>()
            val host = Host()
            val a = LifecycleNode("a", events)
            val b = LifecycleNode("b", events)
            val c = LifecycleNode("c", events, detached = { host.remove(b) })
            val d =
                LifecycleNode(
                    "d",
                    events,
                    detached = {
                        host.remove(this)
                        host.remove(c)
                    },
                )
            host.add(a)
            host.add(b)
            host.add(c)
            host.add(d)
            var shown by mutableStateOf(true)
            setContent {
                if (shown) SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(host))
            }
            events.clear()

            shown = false
            awaitIdle()

            assertEquals(listOf("d detach", "c detach", "b detach", "a detach"), events)
            assertFalse(a.isAttached || b.isAttached || c.isAttached || d.isAttached)
        }

    @Test
    fun aNodeCannotBelongToTwoOwnersOrDelegateToAnAncestor() = runComposeSwingTest {
        val host = Host()
        val nested = Host()
        val ordinary = Host()
        host.add(nested)
        setContent { SwingNode(factory = { JLabel() }, modifier = SwingModifier then NodeElement(ordinary)) }

        assertFailsWith<IllegalStateException> { nested.add(host) }
        assertFailsWith<IllegalStateException> { Host().add(nested) }
        assertFailsWith<IllegalStateException> { host.add(ordinary) }
        assertFailsWith<IllegalStateException> { host.remove(ordinary) }
    }
}

private open class Host(
    private val attached: Host.() -> Unit = {},
    private val detached: Host.() -> Unit = {},
) : DelegatingNode<JLabel>() {
    fun <N : SwingModifier.Node> add(node: N): N = delegate(node)

    fun remove(node: SwingModifier.Node) = undelegate(node)

    override fun onAttach() = attached(this)

    override fun onDetach() = detached(this)
}

private class KeyedHost(
    override val traverseKey: String,
) : Host(),
    TraversableNode

private class LifecycleNode(
    private val label: String,
    private val events: MutableList<String>,
    private val detached: LifecycleNode.() -> Unit = {},
    private val attached: LifecycleNode.() -> Unit = {},
) : SwingModifier.ComponentNode<JLabel>() {
    override fun onAttach() {
        events += "$label attach"
        attached(this)
    }

    override fun onReset() {
        events += "$label reset"
    }

    override fun onDetach() {
        events += "$label detach"
        detached(this)
    }
}

private class NameNode(
    var value: String,
) : SwingModifier.ComponentNode<JLabel>(),
    PropertyModifierNode {
    override fun ComponentPropertyScope.applyProperties() {
        set(ComponentProperties.toolTipText, value)
    }
}

private class ListenerNode(
    var callback: () -> Unit,
) : SwingModifier.ComponentNode<JLabel>() {
    private val listener = PropertyChangeListener { callback() }
    var detaches = 0
        private set

    override fun onAttach() {
        component.addPropertyChangeListener("name", listener)
    }

    override fun onDetach() {
        component.removePropertyChangeListener("name", listener)
        detaches++
    }
}

private class ParentDataNode :
    ParentLayoutNode(),
    ParentDataModifier by LayoutConstraintElement("delegated data")

private data class NodeElement(
    private val node: SwingModifier.ComponentNode<JLabel>,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): SwingModifier.ComponentNode<JLabel> = node

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit

    override val declaredValues: Map<String, Any?> get() = mapOf("node" to node)
}

private data class TogglingElement(
    private val host: Host,
    private val delegate: SwingModifier.Node,
    private val present: Boolean,
) : SwingModifier.NodeElement<JLabel, Host>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): Host = host

    override fun update(node: Host) {
        if (present) {
            node.add(delegate)
        } else if (delegate.parent != null) {
            node.remove(delegate)
        }
    }

    override val declaredValues: Map<String, Any?> get() = mapOf("present" to present)
}

private class ListeningLabel :
    JLabel(),
    DeclaredNodesListener {
    val handoffs = mutableListOf<List<SwingModifier.Node>>()

    override fun onDeclaredNodesChanged(
        componentNode: SwingComponentNode<*>,
        nodes: List<SwingModifier.Node>,
    ) {
        handoffs.add(nodes)
    }
}

private fun SwingModifier.Node.declarations(): List<SwingModifier.Node> = buildList { visitDeclaredNodes { add(it) } }
