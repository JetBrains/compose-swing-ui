// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.event.MouseAdapter
import java.awt.event.MouseListener
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AdditiveElementOrderTest {
    @Test
    fun theLaterNameDeclarationWinsOnAttachAndOnUpdates() = runComposeSwingTest {
        var earlier by mutableStateOf("A1")
        var additive by mutableStateOf("W1")
        setContent {
            val throughAdditive = SwingModifier.property(NameDeclarationA, earlier).additiveName(additive)
            Label("A W B", modifier = throughAdditive.property(NameDeclarationB, "B1"))
            Label("A W", modifier = throughAdditive)
        }
        val withLater = onNodeWithText("A W B")
        val withoutLater = onNodeWithText("A W")
        withLater.assertProperty("B1") { name }
        withoutLater.assertProperty("W1") { name }

        earlier = "A2"
        awaitIdle()
        withLater.assertProperty("B1") { name }
        withoutLater.assertProperty("W1") { name }

        additive = "W2"
        awaitIdle()
        withLater.assertProperty("B1") { name }
        withoutLater.assertProperty("W2") { name }
    }

    @Test
    fun aMixedChainRunsAttachmentAndUpdatesInOrderAndDetachesInReverse() = runComposeSwingTest {
        val calls = mutableListOf<String>()
        val modifier =
            RecordingElement("first", additive = true, calls = calls) then
                RecordingElement("middle", additive = false, calls = calls) then
                RecordingElement("last", additive = true, calls = calls)
        var show by mutableStateOf(true)
        var installModifier by mutableStateOf(true)
        setContent {
            if (show) Label("lifecycle", modifier = if (installModifier) modifier else SwingModifier)
        }

        assertEquals(
            listOf("attach first", "update first", "attach middle", "update middle", "attach last", "update last"),
            calls,
        )

        calls.clear()
        installModifier = false
        awaitIdle()
        assertEquals(listOf("detach last", "detach middle", "detach first"), calls)

        installModifier = true
        awaitIdle()
        calls.clear()
        show = false
        awaitIdle()

        assertEquals(listOf("detach last", "detach middle", "detach first"), calls)
    }

    @Test
    fun anUpdateThatThrowsLeavesEarlierDeclarationsApplied() = runComposeSwingTest {
        var fail by mutableStateOf(false)
        setContent {
            val prefix = SwingModifier.additiveName(if (fail) "after" else "before")
            val suffix =
                if (fail) {
                    FailingUpdateElement then SwingModifier.property(NameDeclarationB, "later")
                } else {
                    SwingModifier
                }
            Label("partial update", modifier = prefix then suffix)
        }
        val label = onNodeWithText("partial update")
        label.assertProperty("before") { name }

        fail = true
        val failure = assertFailsWith<IllegalStateException> { awaitIdle() }
        assertEquals("modifier update failed", failure.message)

        label.assertProperty("after") { name }
    }

    @Test
    fun changingAnEarlierPropertyKeepsAnEqualListenerRegisteredOnce() = runComposeSwingTest {
        val listener = object : MouseAdapter() {}
        var declaredName by mutableStateOf("before")
        setContent {
            SwingNode(
                factory = { RegistrationLabel(listener) },
                modifier = SwingModifier.property(NameDeclarationA, declaredName).mouseListener(listener),
            )
        }
        val label = onNodeOfType<RegistrationLabel>()
        label.assertProperty(1) { listenerRegistrations.size }

        declaredName = "after"
        awaitIdle()

        label.assertProperty("after") { name }
        label.assertProperty(1) { listenerRegistrations.size }
        label.assertProperty(1) { mouseListeners.count { it === listener } }
    }

    @Test
    fun removingAnEarlierAdditiveClassKeepsTheListenersOccurrence() = runComposeSwingTest {
        val listener = object : MouseAdapter() {}
        val calls = mutableListOf<String>()
        var includeEarlier by mutableStateOf(true)
        setContent {
            val earlier =
                if (includeEarlier) RecordingElement("prefix", additive = true, calls = calls) else SwingModifier
            SwingNode(
                factory = { RegistrationLabel(listener) },
                modifier = earlier.mouseListener(listener),
            )
        }
        val label = onNodeOfType<RegistrationLabel>()
        label.assertProperty(1) { listenerRegistrations.size }

        includeEarlier = false
        awaitIdle()

        assertEquals(listOf("attach prefix", "update prefix", "detach prefix"), calls)
        label.assertProperty(1) { listenerRegistrations.size }
        label.assertProperty(1) { mouseListeners.count { it === listener } }
    }
}

private data class RecordingElement(
    override val key: String,
    override val additive: Boolean,
    private val calls: MutableList<String>,
) : SwingModifier.NodeElement<JLabel, RecordingElement.Node>() {
    override val name: String get() = key

    override val declaredValues get() = mapOf("additive" to additive)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node(key, calls)

    override fun update(node: Node) {
        calls += "update $key"
    }

    class Node(
        private val id: String,
        private val calls: MutableList<String>,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() {
            calls += "attach $id"
        }

        override fun onDetach() {
            calls += "detach $id"
        }
    }
}

private data object FailingUpdateElement : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val name: String get() = "failingUpdate"

    override val declaredValues get() = emptyMap<String, Nothing>()

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        error("modifier update failed")
    }
}

private class RegistrationLabel(
    private val tracked: MouseListener,
) : JLabel("listener") {
    val listenerRegistrations = mutableListOf<MouseListener>()

    override fun addMouseListener(listener: MouseListener?) {
        super.addMouseListener(listener)
        if (listener === tracked) listenerRegistrations += tracked
    }
}

internal val NameDeclarationA = labelNameDescriptor("nameA")

internal val NameDeclarationB = labelNameDescriptor("nameB")

private val OverwrittenName = labelNameDescriptor("name")

private fun labelNameDescriptor(key: String) = ComponentPropertyDescriptor<JLabel, String?>(
    name = key,
    read = { it.name },
    write = { label, value -> label.name = value },
)

internal fun SwingModifier.additiveName(value: String): SwingModifier = this then AdditiveNameElement(value)

private data class AdditiveNameElement(
    private val value: String,
) : SwingModifier.NodeElement<JLabel, AdditiveNameElement.Node>() {
    override val name: String get() = "additiveName"

    override val declaredValues get() = mapOf("name" to value)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val additive: Boolean get() = true

    override val heldProperties: Set<String>
        get() = setOf(OverwrittenName.name, NameDeclarationA.name, NameDeclarationB.name)

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(OverwrittenName)

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.name = value
    }

    class Node : SwingModifier.ComponentNode<JLabel>()
}
