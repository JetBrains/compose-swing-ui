// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.awt.FlowLayout
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AttachFailureAfterMoveReportsOriginalTest {
    @Test
    fun aDelegatorRefusingTheDestinationAfterAMoveReportsItsOwnFailure() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        val modifier = SwingModifier.styleable { foreground(Color.RED) }.then(RefusingDelegator())
        val moved = movableContentOf { SwingNode(factory = { JLabel() }, modifier = modifier) }
        setContent {
            val context = rememberCompositionContext()
            NestedContentHost(layout = RecordingMeasurementLayout(FlowLayout()), parent = context) {
                if (!inOuter) moved()
            }
            SwingNode(factory = { JPanel(RecordingMeasurementLayout(FlowLayout())) }) {
                if (inOuter) moved()
            }
        }
        awaitIdle()

        inOuter = true
        val thrown = assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals("destination refused", thrown.message, "the caller sees the delegator's own failure")
    }
}

private data class RefusingDelegator(
    val id: Int = 0,
) : SwingModifier.NodeElement<JLabel, RefusingDelegatorNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "refusingDelegator"

    override fun create(): RefusingDelegatorNode = RefusingDelegatorNode()

    override fun update(node: RefusingDelegatorNode) = node.declare()
}

private data class RefusingChild(
    val id: Int = 0,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "refusingChild"
    override val additive: Boolean get() = true

    override fun create(): SwingModifier.ComponentNode<JLabel> = object : SwingModifier.ComponentNode<JLabel>() {}

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}

private class RefusingDelegatorNode : DelegatingNode<JLabel>() {
    private var declared = false
    private var attaches = 0

    fun declare() {
        if (declared) return
        declared = true
        delegate(RefusingChild())
    }

    override fun onAttach() {
        attaches++
        check(attaches <= 1) { "destination refused" }
    }
}
