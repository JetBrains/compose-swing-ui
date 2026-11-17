// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.beans.PropertyChangeEvent
import javax.swing.JLabel
import javax.swing.SwingConstants
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * What a component library author controls through the public node API: the bean properties a declaration observes
 * through `rewriteOn`, and which of their changes replay it through `ComponentNode.shouldRewrite`.
 */
class ComponentNodeRewriteTest {
    @Test
    fun aNodeDecidesByPayloadWhichObservedChangesReplayItsDeclaration() = runComposeSwingTest {
        val recorder = RewriteRecorder()
        setContent { Label("target", modifier = SwingModifier.then(FilteringElement("declared", recorder))) }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf("declared"), recorder.writes, "attaching writes the declaration once")

        label.name = "any"
        assertEquals(listOf("name"), recorder.predicateCalls, "the unconditional name is offered to the node")
        assertEquals(listOf("declared", "declared"), recorder.writes, "the accepted change replays the declaration")

        label.text = "ignored"
        assertEquals(listOf("name", "text"), recorder.predicateCalls, "the filtered name is offered to the node")
        assertEquals(2, recorder.writes.size, "a rejected change leaves the component as it stands")

        label.text = ACCEPTED_TEXT
        assertEquals(listOf("name", "text", "text"), recorder.predicateCalls)
        assertEquals(3, recorder.writes.size, "a change the payload accepts replays the declaration")

        label.horizontalAlignment = SwingConstants.RIGHT
        assertEquals(3, recorder.predicateCalls.size, "an unobserved name never reaches the node")
        assertEquals(3, recorder.writes.size, "an unobserved name never replays the declaration")
    }

    @Test
    fun aReplacedElementReplaysItsNewValueAndARemovedOneNoLonger() = runComposeSwingTest {
        val recorder = RewriteRecorder()
        var value by mutableStateOf<String?>("first")
        setContent {
            Label(
                "target",
                modifier = value?.let { SwingModifier.then(FilteringElement(it, recorder)) } ?: SwingModifier,
            )
        }
        val label = onNodeOfType<JLabel>().fetch()

        value = "second"
        awaitIdle()
        assertEquals(listOf("first", "second"), recorder.writes, "the replacement updates the retained node")

        label.name = "any"
        assertEquals(listOf("first", "second", "second"), recorder.writes, "the replacement's value is replayed")

        value = null
        awaitIdle()
        val calls = recorder.predicateCalls.size
        val writes = recorder.writes.size

        label.name = "again"
        assertEquals(calls, recorder.predicateCalls.size, "a removed declaration is not asked")
        assertEquals(writes, recorder.writes.size, "a removed declaration does not write")
    }

    @Test
    fun aThrowingShouldRewriteIsReportedAndTheCompositionGoesOn() = runComposeSwingTest {
        val recorder = RewriteRecorder()
        var value by mutableStateOf("first")
        setContent { Label("target", modifier = SwingModifier.then(FilteringElement(value, recorder))) }
        val label = onNodeOfType<JLabel>().fetch()

        label.text = FAILING_TEXT
        val failure = assertFailsWith<IllegalStateException> { awaitIdle() }
        assertEquals(FAILING_TEXT, failure.message)
        assertEquals(listOf("first"), recorder.writes, "a failed predicate skips the replay")

        value = "second"
        awaitIdle()
        assertEquals("second", label.toolTipText, "a later state change still reaches the component")
    }
}

private const val ACCEPTED_TEXT = "accepted"
private const val FAILING_TEXT = "failing"

private class RewriteRecorder {
    val predicateCalls = ArrayList<String>()
    val writes = ArrayList<String>()
}

private val DeclaredToolTip =
    ComponentPropertyDescriptor<JLabel, String?>(
        name = "toolTipText",
        read = { it.toolTipText },
        write = { label, value -> label.toolTipText = value },
    )

/** Writes its value to the tooltip, observing `name` unconditionally and `text` only for [ACCEPTED_TEXT]. */
private class FilteringElement(
    private val value: String,
    private val recorder: RewriteRecorder,
) : SwingModifier.NodeElement<JLabel, FilteringElement.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("value" to value)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(DeclaredToolTip)

    override val rewriteOn: List<String> get() = listOf("name", "text")

    override fun create(): Node = Node(recorder)

    override fun update(node: Node) {
        recorder.writes.add(value)
        node.component.toolTipText = value
    }

    override fun equals(other: Any?): Boolean = other is FilteringElement && other.value == value

    override fun hashCode(): Int = value.hashCode()

    class Node(
        private val recorder: RewriteRecorder,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun shouldRewrite(event: PropertyChangeEvent): Boolean {
            recorder.predicateCalls.add(event.propertyName)
            check(event.newValue != FAILING_TEXT) { FAILING_TEXT }
            return event.propertyName == "name" || event.newValue == ACCEPTED_TEXT
        }
    }
}
