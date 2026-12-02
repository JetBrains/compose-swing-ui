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

/** An update whose elements equal the last one's reuses the records, those a failed update reached included. */
internal class ModifierRetryTest {
    @Test
    fun aNodeUpdateThatThrowsPartWayLeavesTheNextUpdateOfEqualElementsReusingEveryRecord() {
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

        assertEquals(emptyList(), log, "equal elements are reused, the record whose update threw included")

        holder.applyModifierDiff(declared("c"))

        assertEquals(listOf("first", "second"), log, "the next changed declaration updates every record")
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

    override fun create(): Node = Node()

    override fun update(node: Node) {
        log += name
        if (failures.failing == name) error("update fails")
    }

    class Node : SwingModifier.ComponentNode<JComponent>()
}
