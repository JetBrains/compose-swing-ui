// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.node.CreatedNodeHolder
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.attachedTo
import javax.swing.JButton
import javax.swing.JComponent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A pass whose elements equal the last one's still updates every record a failed update left behind. */
internal class ModifierRetryTest {
    @Test
    fun aNodeUpdateThatThrowsPartWayIsRetriedOnEveryRetainedRecordByTheNextPassOfEqualElements() {
        val log = ArrayList<String>()
        val failures = RetryFailures()
        val holder = CreatedNodeHolder(JButton("Save")).attachedTo(TestCompositionOwner())

        fun declared(value: String) = SwingModifier
            .then(RetryElement("first", value, log, failures))
            .then(RetryElement("second", value, log, failures))
        holder.applyModifierDiff(declared("a"))
        log.clear()

        failures.failing = "second"
        assertFailsWith<IllegalStateException> { holder.applyModifierDiff(declared("b")) }
        assertEquals(listOf("first", "second"), log)
        log.clear()

        failures.failing = null
        holder.applyModifierDiff(declared("b"))

        assertEquals(listOf("first", "second"), log, "every retained record is updated again")
    }

    @Test
    fun aFirstUpdateThatThrowsLeavesTheEqualRetryUpdatingEveryNode() {
        val log = ArrayList<String>()
        val failures = RetryFailures()
        val button = JButton("Save")
        val holder = CreatedNodeHolder(button).attachedTo(TestCompositionOwner())

        fun declared(value: String) = SwingModifier
            .then(RetryElement("first", value, log, failures))
            .then(RetryElement("second", value, log, failures))
        holder.applyModifierDiff(declared("a"))

        failures.failing = "first"
        assertFailsWith<IllegalStateException> { holder.applyModifierDiff(declared("b")) }
        failures.failing = null
        holder.applyModifierDiff(declared("b"))

        assertEquals("b", button.getClientProperty("first"))
        assertEquals("b", button.getClientProperty("second"))
    }

    @Test
    fun aFreshComponentWhoseFirstUpdateThrowsAfterAttachUpdatesOnTheEqualRetry() {
        val log = ArrayList<String>()
        val failures = RetryFailures()
        val button = JButton("Save")
        val holder = CreatedNodeHolder(button).attachedTo(TestCompositionOwner())

        failures.failing = "only"
        assertFailsWith<IllegalStateException> {
            holder.applyModifierDiff(SwingModifier.then(RetryElement("only", "a", log, failures)))
        }
        assertEquals(listOf("attach", "only"), log)
        log.clear()
        failures.failing = null
        holder.applyModifierDiff(SwingModifier.then(RetryElement("only", "a", log, failures)))

        assertEquals(listOf("only"), log)
        assertEquals("a", button.getClientProperty("only"))
    }
}

private class RetryFailures {
    var failing: String? = null
}

private data class RetryElement(
    override val name: String,
    private val value: String,
    private val log: MutableList<String>,
    private val failures: RetryFailures,
) : SwingModifier.NodeElement<JComponent, RetryElement.Node>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java

    override fun create(): Node = Node(log)

    override fun update(node: Node) {
        log += name
        if (failures.failing == name) error("update fails")
    }

    class Node(
        private val log: MutableList<String>,
    ) : SwingModifier.ComponentNode<JComponent>() {
        override fun onAttach() {
            log += "attach"
        }
    }
}
