// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.style.FirstDescriptor
import org.jetbrains.compose.swing.style.PROBE_OWN_VALUE
import org.jetbrains.compose.swing.style.SecondDescriptor
import org.jetbrains.compose.swing.style.StyleProbe
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Component
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class OwnerSnapshotObserverTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("observations")
    fun aNestedObservationRecordsReadsOnlyForTheInnerNode(observedBefore: Boolean) = runComposeSwingTest {
        val earlierState = mutableStateOf("earlier")
        val watched = mutableStateOf("before")
        val changed = mutableListOf<String>()
        lateinit var outer: RenderingNode
        lateinit var earlier: RenderingNode
        lateinit var inner: RenderingNode
        setContent {
            Label("", modifier = SwingModifier then RenderingElement { outer = it })
            Label("", modifier = SwingModifier then RenderingElement { earlier = it })
            Label("", modifier = SwingModifier then RenderingElement { inner = it })
        }
        outer.observeReads(onChanged = { changed += "outer" }) {
            if (observedBefore) {
                earlier.observeReads(onChanged = { changed += "earlier" }) { earlierState.value }
            }
            inner.observeReads(onChanged = { changed += "inner" }) { watched.value }
        }

        watched.value = "after"
        awaitIdle()

        assertEquals(listOf("inner"), changed)
    }

    @Test
    fun aChangeAppliedDuringTheFirstObservedBlockUpdatesTheRenderedValue() = runComposeSwingTest {
        val watched = mutableIntStateOf(0)
        var firstRead = true
        lateinit var node: RenderingNode
        setContent {
            Label(
                "",
                modifier =
                    SwingModifier then
                        RenderingElement { created ->
                            node = created
                        },
            )
        }
        node.render = {
            val value = watched.intValue
            if (firstRead) {
                firstRead = false
                CompletableFuture
                    .runAsync {
                        Snapshot.withMutableSnapshot { watched.intValue = 1 }
                    }.get(10, TimeUnit.SECONDS)
            }
            value.toString()
        }
        node.refresh()
        awaitIdle()

        onNodeWithText("1").assertExists()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nodePasses")
    fun aStateCreatedInANodePassReportsItsFirstWrite(inAPropertyResolve: Boolean) = runComposeSwingTest {
        val trigger = mutableIntStateOf(0)
        var created: MutableIntState? = null
        val read = {
            if (trigger.intValue > 0 && created == null) created = mutableIntStateOf(0)
            "created ${created?.intValue}"
        }
        lateinit var node: RenderingNode
        setContent {
            Label(
                "",
                modifier =
                    if (inAPropertyResolve) {
                        SwingModifier then StateContributionElement(LabelText, read)
                    } else {
                        SwingModifier then RenderingElement { node = it }
                    },
            )
        }
        if (!inAPropertyResolve) {
            node.render = read
            node.refresh()
        }
        trigger.intValue = 1
        awaitIdle()
        onNodeWithText("created 0").assertExists()

        checkNotNull(created).intValue = 5
        awaitIdle()

        onNodeWithText("created 5").assertExists()
    }

    @Test
    fun aThrowingObserverDoesNotStopOtherSnapshotNotifications() = runComposeSwingTest {
        val watched = mutableStateOf("before")
        val replacement = mutableStateOf("replacement")
        val failure = IllegalStateException("observer failed")
        lateinit var node: RenderingNode
        lateinit var sibling: RenderingNode
        setContent {
            Label("", modifier = SwingModifier then RenderingElement { node = it })
            Label("", modifier = SwingModifier then RenderingElement { sibling = it })
            Label("Composed ${watched.value}")
        }
        node.render = {
            val value = watched.value
            if (value == "throw") throw failure
            "Observed $value"
        }
        node.refresh()
        sibling.render = { "Sibling ${watched.value}" }
        sibling.refresh()
        onNodeWithText("Observed before").assertExists()

        watched.value = "throw"
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitEventsDelivered() })

        onNodeWithText("Sibling throw").assertExists()

        node.render = { "Observed ${replacement.value}" }
        node.refresh()
        onNodeWithText("Observed replacement").assertExists()

        replacement.value = "after"
        awaitIdle()
        onNodeWithText("Observed after").assertExists()

        node.render = { "Unexpected refresh" }
        watched.value = "after"
        awaitIdle()
        onNodeWithText("Observed after").assertExists()
        onNodeWithText("Composed after").assertExists()
    }

    @Test
    fun aNodeDetachedWhileAnotherIsNotifiedStopsHearingChangesAndCanObserveAgain() = runComposeSwingTest {
        val owner = TestCompositionOwner()
        val watched = mutableIntStateOf(0)
        val invoked = mutableListOf<String>()
        val heard = mutableListOf<String>()
        val firstHolder = CreatedNodeHolder(JLabel()).attachedTo(owner)
        val secondHolder = CreatedNodeHolder(JLabel()).attachedTo(owner)
        lateinit var first: RenderingNode
        lateinit var second: RenderingNode
        try {
            firstHolder.applyModifierDiff(SwingModifier then RenderingElement { first = it })
            secondHolder.applyModifierDiff(SwingModifier then RenderingElement { second = it })
            val onFirst: (RenderingNode) -> Unit = {
                invoked += "first"
                if (it.isAttached) {
                    heard += "first"
                    secondHolder.attachedTo(null)
                }
            }
            val onSecond: (RenderingNode) -> Unit = {
                invoked += "second"
                if (it.isAttached) {
                    heard += "second"
                    firstHolder.attachedTo(null)
                }
            }
            first.observeReads(onFirst) { watched.intValue }
            second.observeReads(onSecond) { watched.intValue }

            watched.intValue = 1
            awaitIdle()

            assertEquals(1, heard.size)
            val survivorName = heard.single()
            val survivor = if (survivorName == "first") first else second
            invoked.clear()
            watched.intValue = 2
            awaitIdle()

            assertEquals(listOf(survivorName), invoked, "only the node still attached hears a later change")

            invoked.clear()
            survivor.observeReads(onChanged = { invoked += "observing again" }) { watched.intValue }
            watched.intValue = 3
            awaitIdle()

            assertEquals(setOf(survivorName, "observing again"), invoked.toSet())
        } finally {
            firstHolder.attachedTo(null)
            secondHolder.attachedTo(null)
            owner.dispose()
        }
    }

    @Test
    fun aDelegateRemovedAndAddedAgainDuringDeliveryStopsHearingItsOldReads() = runComposeSwingTest {
        val owner = TestCompositionOwner()
        val trigger = mutableIntStateOf(0)
        val oldRead = mutableIntStateOf(0)
        val heard = mutableListOf<String>()
        val holder = CreatedNodeHolder(JLabel()).attachedTo(owner)
        lateinit var host: SwappingHostNode
        try {
            holder.applyModifierDiff(SwingModifier then SwappingHostElement { host = it })
            val delegate = host.addDelegate()
            delegate.observeReads(onChanged = { heard += "delegate" }) { oldRead.intValue }
            host.observeReads(onChanged = { host.replaceDelegate(delegate) }) { trigger.intValue }

            trigger.intValue = 1
            awaitIdle()
            assertEquals(true, delegate.isAttached)

            oldRead.intValue = 1
            awaitIdle()

            assertEquals(emptyList(), heard, "the old attachment's reads are dropped")
        } finally {
            holder.attachedTo(null)
            owner.dispose()
        }
    }

    @Test
    fun aDelegateRemovedAddedAndObservingAgainDuringDeliveryHearsOnlyItsNewReads() = runComposeSwingTest {
        val owner = TestCompositionOwner()
        val trigger = mutableIntStateOf(0)
        val oldRead = mutableIntStateOf(0)
        val newRead = mutableIntStateOf(0)
        val heard = mutableListOf<String>()
        val holder = CreatedNodeHolder(JLabel()).attachedTo(owner)
        lateinit var host: SwappingHostNode
        try {
            holder.applyModifierDiff(SwingModifier then SwappingHostElement { host = it })
            val delegate = host.addDelegate()
            delegate.observeReads(onChanged = { heard += "old" }) { oldRead.intValue }
            host.observeReads(
                onChanged = {
                    host.replaceDelegate(delegate)
                    delegate.observeReads(onChanged = { heard += "new" }) { newRead.intValue }
                },
            ) { trigger.intValue }

            trigger.intValue = 1
            awaitIdle()
            oldRead.intValue = 1
            awaitIdle()
            assertEquals(emptyList(), heard, "the old attachment's reads are dropped")

            newRead.intValue = 1
            awaitIdle()
            assertEquals(listOf("new"), heard, "the new attachment's reads are kept")
        } finally {
            holder.attachedTo(null)
            owner.dispose()
        }
    }

    @Test
    fun anIndependentStateInvalidationResolvesOnlyItsConsumersComponent() = runComposeSwingTest {
        val owner = TestCompositionOwner()
        val firstState = mutableStateOf<String?>("first 0")
        val secondState = mutableStateOf<String?>("second 0")
        val firstComponent = StyleProbe("first")
        val secondComponent = StyleProbe("second")
        val first = CreatedNodeHolder(firstComponent).attachedTo(owner)
        val second = CreatedNodeHolder(secondComponent).attachedTo(owner)
        var firstRuns = 0
        var secondRuns = 0
        try {
            first.applyModifierDiff(
                SwingModifier then
                    StateContributionElement(FirstDescriptor) {
                        firstRuns++
                        firstState.value
                    },
            )
            second.applyModifierDiff(
                SwingModifier then
                    StateContributionElement(SecondDescriptor) {
                        secondRuns++
                        secondState.value
                    },
            )
            firstState.value = "first 1"
            Snapshot.sendApplyNotifications()

            assertEquals("first 1", firstComponent.first)
            assertEquals("second 0", secondComponent.second)
            assertEquals(listOf("first=first 0", "first=first 1"), firstComponent.writes)
            assertEquals(listOf("second=second 0"), secondComponent.writes)
            assertEquals(2, firstRuns)
            assertEquals(1, secondRuns)
        } finally {
            first.attachedTo(null)
            second.attachedTo(null)
            owner.dispose()
        }
    }

    @Test
    fun changesDuringAModifierUpdateWriteOnlyTheFinalValueWhenTheUpdateEnds() = runComposeSwingTest {
        val owner = TestCompositionOwner()
        val state = mutableStateOf<String?>("value 0")
        val component = StyleProbe("target")
        val holder = CreatedNodeHolder(component).attachedTo(owner)
        var runs = 0
        val writesDuringUpdate = mutableListOf<String>()
        val contribution =
            StateContributionElement(FirstDescriptor) {
                runs++
                state.value
            }
        try {
            holder.applyModifierDiff(SwingModifier then contribution then UpdateTriggerElement(0) {})
            holder.applyModifierDiff(
                SwingModifier then
                    contribution then
                    UpdateTriggerElement(1) {
                        state.value = "value 1"
                        Snapshot.sendApplyNotifications()
                        state.value = "value 2"
                        Snapshot.sendApplyNotifications()
                        writesDuringUpdate += component.writes
                    },
            )

            assertEquals(listOf("first=value 0"), writesDuringUpdate)
            assertEquals("value 2", component.first)
            assertEquals(listOf("first=value 0", "first=value 2"), component.writes)
            assertEquals(2, runs)
        } finally {
            holder.attachedTo(null)
            owner.dispose()
        }
    }

    @Test
    fun aDetachedContributionStopsHearingItsStateAndWritesNothingMore() = runComposeSwingTest {
        val owner = TestCompositionOwner()
        val state = mutableStateOf<String?>("value 0")
        val component = StyleProbe("target")
        val holder = CreatedNodeHolder(component).attachedTo(owner)
        var runs = 0
        try {
            holder.applyModifierDiff(
                SwingModifier then
                    StateContributionElement(FirstDescriptor) {
                        runs++
                        state.value
                    },
            )
            holder.attachedTo(null)
            val writesAfterDetach = component.writes.toList()

            state.value = "value 1"
            Snapshot.sendApplyNotifications()

            assertEquals(listOf("first=value 0", "first=$PROBE_OWN_VALUE"), writesAfterDetach)
            assertEquals(1, runs)
            assertEquals(writesAfterDetach, component.writes)
        } finally {
            holder.attachedTo(null)
            owner.dispose()
        }
    }

    @Test
    fun aNestedSnapshotDeliveryResolvesEachNodeOnceWithItsOwnValue() = runComposeSwingTest {
        val owner = TestCompositionOwner()
        val firstState = mutableStateOf<String?>("first 0")
        val secondState = mutableStateOf<String?>("second 0")
        val firstComponent = StyleProbe("first")
        val secondComponent = StyleProbe("second")
        val first = CreatedNodeHolder(firstComponent).attachedTo(owner)
        val second = CreatedNodeHolder(secondComponent).attachedTo(owner)
        var firstRuns = 0
        var secondRuns = 0
        val firstProperty =
            ComponentPropertyDescriptor<StyleProbe, String?>(
                name = "first",
                read = { it.first },
                write = { component, value ->
                    component.first = value
                    if (value == "first 1") {
                        secondState.value = "second 1"
                        Snapshot.sendApplyNotifications()
                    }
                },
            )
        try {
            first.applyModifierDiff(
                SwingModifier then
                    StateContributionElement(firstProperty) {
                        firstRuns++
                        firstState.value
                    },
            )
            second.applyModifierDiff(
                SwingModifier then
                    StateContributionElement(SecondDescriptor) {
                        secondRuns++
                        secondState.value
                    },
            )
            firstState.value = "first 1"
            Snapshot.sendApplyNotifications()

            assertEquals("first 1", firstComponent.first)
            assertEquals("second 1", secondComponent.second)
            assertEquals(listOf("first=first 0", "first=first 1"), firstComponent.writes)
            assertEquals(listOf("second=second 0", "second=second 1"), secondComponent.writes)
            assertEquals(2, firstRuns)
            assertEquals(2, secondRuns)
        } finally {
            first.attachedTo(null)
            second.attachedTo(null)
            owner.dispose()
        }
    }

    @ParameterizedTest
    @MethodSource("localReplacementKinds")
    fun anObservedLocalReportsAnEqualReplacementInstance(static: Boolean) = runComposeSwingTest {
        val initial = listOf("value")
        val replacement = listOf("value")
        val local =
            if (static) {
                staticCompositionLocalOf { initial }
            } else {
                compositionLocalOf(referentialEqualityPolicy()) {
                    initial
                }
            }
        val unrelated = staticCompositionLocalOf { 0 }
        val selected = mutableStateOf(false)
        val other = mutableIntStateOf(0)
        val first = local providesComputed { initial }
        val second = local providesComputed { replacement }
        val values = ArrayList<List<String>>()
        lateinit var node: RenderingNode
        setContent {
            val provided =
                if (static) {
                    if (selected.value) second else first
                } else {
                    local provides if (selected.value) replacement else initial
                }
            CompositionLocalProvider(provided, unrelated provides other.intValue) {
                Label("", modifier = SwingModifier then RenderingElement { node = it })
            }
        }
        node.render = {
            values += node.currentValueOf(local)
            "Observed"
        }
        node.refresh()
        assertSame(initial, values.single())

        other.intValue = 1
        awaitIdle()
        assertEquals(1, values.size)

        selected.value = true
        awaitIdle()
        assertEquals(2, values.size)
        assertSame(replacement, values.last())
    }

    @Test
    fun removingTheModifierEndsNotificationsForItsAttachment() = runComposeSwingTest {
        val installed = mutableStateOf(true)
        val watched = mutableStateOf("first")
        lateinit var node: RenderingNode
        val element = RenderingElement { node = it }
        setContent {
            Label("", modifier = if (installed.value) SwingModifier then element else SwingModifier)
        }
        node.render = { watched.value }
        node.refresh()
        val label = onAllNodesOfType<JLabel>().filterToOne(SwingMatcher.hasText("first"))
        label.assertProperty("first") { text }

        installed.value = false
        awaitIdle()
        watched.value = "next"
        awaitIdle()
        label.assertProperty("first") { text }
    }

    @Test
    fun anUnattachedNodeCannotObserveReads() = runComposeSwingTest {
        val node = RenderingNode()
        assertFailsWith<IllegalStateException> { node.observeReads { error("Unattached read") } }
    }

    companion object {
        @JvmStatic
        fun localReplacementKinds(): List<Boolean> = listOf(false, true)

        @JvmStatic
        fun observations(): List<Arguments> = listOf(
            Arguments.of(Named.of("as the first observation", false)),
            Arguments.of(Named.of("after another observation", true)),
        )

        @JvmStatic
        fun nodePasses(): List<Arguments> = listOf(
            Arguments.of(Named.of("in a read-change callback", false)),
            Arguments.of(Named.of("in a property resolve", true)),
        )
    }
}

private class RenderingElement(
    private val created: (RenderingNode) -> Unit,
) : SwingModifier.NodeElement<JLabel, RenderingNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): RenderingNode = RenderingNode().also(created)

    override fun update(node: RenderingNode) = Unit

    override fun equals(other: Any?): Boolean = other is RenderingElement

    override fun hashCode(): Int = RenderingElement::class.hashCode()
}

private class RenderingNode :
    SwingModifier.ComponentNode<JLabel>(),
    ObserverModifierNode,
    CompositionLocalConsumerModifierNode {
    lateinit var render: () -> String

    fun refresh() = observeReads { component.text = render() }

    override fun onObservedReadsChanged() = refresh()
}

private val LabelText =
    ComponentPropertyDescriptor<JLabel, String?>("text", { it.text }, { label, value -> label.text = value })

private class StateContributionElement(
    private val property: ComponentPropertyDescriptor<*, String?>,
    private val read: () -> String?,
) : SwingModifier.NodeElement<Component, StateContributionNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, String> get() = mapOf("property" to property.name)

    override fun create(): StateContributionNode = StateContributionNode(property, read)

    override fun update(node: StateContributionNode) = Unit

    override fun equals(other: Any?): Boolean =
        other is StateContributionElement && property === other.property && read === other.read

    override fun hashCode(): Int = 31 * System.identityHashCode(property) + System.identityHashCode(read)
}

private class StateContributionNode(
    private val property: ComponentPropertyDescriptor<*, String?>,
    private val read: () -> String?,
) : SwingModifier.ComponentNode<Component>(),
    PropertyModifierNode {
    override fun ComponentPropertyScope.applyProperties() = set(property, read())
}

/** Runs [action] each time the modifier update reaches a new [generation]. */
private class UpdateTriggerElement(
    private val generation: Int,
    private val action: () -> Unit,
) : SwingModifier.NodeElement<Component, UpdateTriggerNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, Int> get() = mapOf("generation" to generation)

    override fun create(): UpdateTriggerNode = UpdateTriggerNode()

    override fun update(node: UpdateTriggerNode) = action()

    override fun equals(other: Any?): Boolean = other is UpdateTriggerElement && generation == other.generation

    override fun hashCode(): Int = generation
}

private class UpdateTriggerNode : SwingModifier.ComponentNode<Component>()

private class SwappingHostElement(
    private val created: (SwappingHostNode) -> Unit,
) : SwingModifier.NodeElement<JLabel, SwappingHostNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): SwappingHostNode = SwappingHostNode().also(created)

    override fun update(node: SwappingHostNode) = Unit

    override fun equals(other: Any?): Boolean = other is SwappingHostElement

    override fun hashCode(): Int = SwappingHostElement::class.hashCode()
}

private class SwappingHostNode : DelegatingNode<JLabel>() {
    fun addDelegate(): DelegateNode = delegate(DelegateNode())

    fun replaceDelegate(node: DelegateNode) {
        undelegate(node)
        delegate(node)
    }
}

private class DelegateNode : SwingModifier.ComponentNode<JLabel>()
