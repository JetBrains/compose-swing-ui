// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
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

    @Test
    fun aThrowingObserverDoesNotStopAutomaticSnapshotNotifications() = runComposeSwingTest {
        val watched = mutableStateOf("before")
        val replacement = mutableStateOf("replacement")
        val failure = IllegalStateException("observer failed")
        lateinit var node: RenderingNode
        setContent {
            Label("", modifier = SwingModifier then RenderingElement { node = it })
            Label("Composed ${watched.value}")
        }
        node.render = {
            val value = watched.value
            if (value == "throw") throw failure
            "Observed $value"
        }
        node.refresh()
        onNodeWithText("Observed before").assertExists()

        watched.value = "throw"
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitEventsDelivered() })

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
        val watched = mutableIntStateOf(0)
        val heard = mutableListOf<String>()
        lateinit var first: RenderingNode
        lateinit var second: RenderingNode
        setContent {
            Label("", modifier = SwingModifier then RenderingElement { first = it })
            Label("", modifier = SwingModifier then RenderingElement { second = it })
        }
        val owner = first.requireOwner()
        lateinit var detached: RenderingNode
        lateinit var onFirst: (RenderingNode) -> Unit
        lateinit var onSecond: (RenderingNode) -> Unit
        onFirst = {
            heard += "first"
            detached = second
            owner.snapshotObserver.clear(second)
        }
        onSecond = {
            heard += "second"
            detached = first
            owner.snapshotObserver.clear(first)
        }
        first.observeReads(onFirst) { watched.intValue }
        second.observeReads(onSecond) { watched.intValue }

        watched.intValue = 1
        awaitIdle()

        assertEquals(1, heard.size)
        heard.clear()
        owner.snapshotObserver.clear(first)
        owner.snapshotObserver.clear(second)
        detached.observeReads(onChanged = { heard += "reattached" }) { watched.intValue }
        watched.intValue = 2
        awaitIdle()

        assertEquals(listOf("reattached"), heard)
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

    companion object {
        @JvmStatic
        fun observations(): List<Arguments> = listOf(
            Arguments.of(Named.of("as the first observation", false)),
            Arguments.of(Named.of("after another observation", true)),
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
    ObserverModifierNode {
    lateinit var render: () -> String

    fun refresh() = observeReads { component.text = render() }

    override fun onObservedReadsChanged() = refresh()
}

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
