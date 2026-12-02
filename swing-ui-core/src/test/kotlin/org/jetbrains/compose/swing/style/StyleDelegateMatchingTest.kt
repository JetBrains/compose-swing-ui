// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

class StyleDelegateMatchingTest {
    @Test
    fun insertingBeforeKeptElementsDelegatesThemAgainAfterTheNewOneInDeclarationOrder() = runComposeSwingTest {
        var withFirst by mutableStateOf(false)
        val events = ArrayList<String>()
        val orders = ArrayList<List<String>>()
        val first = stylePropertyOf<String> { FirstTagged(it, events, orders) }
        val middle = stylePropertyOf<String> { MiddleTagged(it, events, orders) }
        val last = stylePropertyOf<String> { LastTagged(it, events, orders) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        if (withFirst) first.provide("a")
                        middle.provide("b")
                        last.provide("c")
                    },
            )
        }
        awaitIdle()
        events.clear()

        withFirst = true
        awaitIdle()

        assertEquals(
            listOf("detach:last", "detach:middle", "attach:first", "attach:middle", "attach:last"),
            events,
        )
        assertEquals(listOf("first", "middle", "last"), orders.last())
    }

    @Test
    fun aStyleThatStopsDeclaringACustomElementDetachesItAndKeepsTheDescriptorValue() = runComposeSwingTest {
        var withCustom by mutableStateOf(true)
        val events = ArrayList<String>()
        val orders = ArrayList<List<String>>()
        val custom = stylePropertyOf<String> { FirstTagged(it, events, orders) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        LabelToolTip.provide("tip")
                        if (withCustom) custom.provide("a")
                    },
            )
        }
        awaitIdle()
        assertEquals(listOf("attach:first"), events)

        withCustom = false
        awaitIdle()

        assertEquals(listOf("attach:first", "detach:first"), events)
        onNodeOfType<JLabel>().assertProperty("tip") { toolTipText }
    }
}

private sealed class TaggedElement(
    private val tag: String,
    private val value: String,
    private val events: MutableList<String>,
    private val orders: MutableList<List<String>>,
) : SwingModifier.NodeElement<JLabel, TaggedElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): Node = Node(tag, events)

    override val declaredValues: Map<String, Any?> get() = mapOf("value" to value)

    override fun equals(other: Any?): Boolean =
        other is TaggedElement && javaClass == other.javaClass && tag == other.tag && value == other.value

    override fun hashCode(): Int = 31 * tag.hashCode() + value.hashCode()

    override fun update(node: Node) {
        val order = ArrayList<String>()
        node.visitDeclaredNodes { if (it is Node) order += it.tag }
        orders += order
    }

    class Node(
        val tag: String,
        private val events: MutableList<String>,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() {
            events += "attach:$tag"
        }

        override fun onDetach() {
            events += "detach:$tag"
        }
    }
}

private class FirstTagged(
    value: String,
    events: MutableList<String>,
    orders: MutableList<List<String>>,
) : TaggedElement("first", value, events, orders)

private class MiddleTagged(
    value: String,
    events: MutableList<String>,
    orders: MutableList<List<String>>,
) : TaggedElement("middle", value, events, orders)

private class LastTagged(
    value: String,
    events: MutableList<String>,
    orders: MutableList<List<String>>,
) : TaggedElement("last", value, events, orders)
