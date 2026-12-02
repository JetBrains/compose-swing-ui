// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.BindingElement
import org.jetbrains.compose.swing.modifier.DeclaredNodesListener
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.awt.Font
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A style's delegates are matched by the class of the element they were created from. */
class StyleKeyedDelegatesTest {
    @Test
    fun removingTheMiddleOfThreeElementDeclarationsDetachesOnlyTheMiddle() = runComposeSwingTest {
        var withMiddle by mutableStateOf(true)
        val log = ArrayList<String>()
        val first = stylePropertyOf<String> { FirstElement(it, log) }
        val middle = stylePropertyOf<String> { MiddleElement(it, log) }
        val last = stylePropertyOf<String> { LastElement(it, log) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        first.provide("a")
                        if (withMiddle) middle.provide("b")
                        last.provide("c")
                    },
            )
        }
        awaitIdle()
        assertEquals(listOf("attach:first", "attach:middle", "attach:last"), log.lifecycle())
        log.clear()

        withMiddle = false
        awaitIdle()

        assertEquals(listOf("detach:middle"), log.lifecycle())
    }

    @Test
    fun aRemovedFirstElementOfTwoOfOneClassKeepsTheFirstNodeForTheSecondElement() = runComposeSwingTest {
        var withFirst by mutableStateOf(true)
        val log = ArrayList<String>()
        val attachA = { value: String, _: JLabel -> log += "bind:a=$value" }
        val detachA = { value: String, _: JLabel -> log += "unbind:a=$value" }
        val attachB = { value: String, _: JLabel -> log += "bind:b=$value" }
        val detachB = { value: String, _: JLabel -> log += "unbind:b=$value" }
        val bindA = stylePropertyOf<String> { BindingElement(JLabel::class.java, "a", it, attachA, detachA) }
        val bindB = stylePropertyOf<String> { BindingElement(JLabel::class.java, "b", it, attachB, detachB) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        if (withFirst) bindA.provide("1")
                        bindB.provide("2")
                    },
            )
        }
        awaitIdle()
        assertEquals(listOf("bind:a=1", "bind:b=2"), log)
        log.clear()

        withFirst = false
        awaitIdle()

        assertEquals(listOf("unbind:b=2", "unbind:a=1", "bind:b=2"), log)
    }

    @Test
    fun anElementInsertedBeforeTwoElementsOfOneClassKeepsBothBoundToTheirOwnValues() = runComposeSwingTest {
        var withFirst by mutableStateOf(false)
        val log = ArrayList<String>()
        val first = stylePropertyOf<String> { FirstElement(it, ArrayList()) }
        val attachA = { value: String, _: JLabel -> log += "bind:a=$value" }
        val detachA = { value: String, _: JLabel -> log += "unbind:a=$value" }
        val attachB = { value: String, _: JLabel -> log += "bind:b=$value" }
        val detachB = { value: String, _: JLabel -> log += "unbind:b=$value" }
        val bindA = stylePropertyOf<String> { BindingElement(JLabel::class.java, "a", it, attachA, detachA) }
        val bindB = stylePropertyOf<String> { BindingElement(JLabel::class.java, "b", it, attachB, detachB) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        if (withFirst) first.provide("f")
                        bindA.provide("1")
                        bindB.provide("2")
                    },
            )
        }
        awaitIdle()
        assertEquals(listOf("bind:a=1", "bind:b=2"), log)
        log.clear()

        withFirst = true
        awaitIdle()

        assertEquals(listOf("unbind:b=2", "unbind:a=1", "bind:a=1", "bind:b=2"), log)
    }

    @Test
    fun anElementInsertedBeforeTwoInheritedLocalsKeepsBothLocals() = runComposeSwingTest {
        var withCustom by mutableStateOf(false)
        val bold = Font(Font.SANS_SERIF, Font.BOLD, 17)
        val custom = stylePropertyOf<String> { CustomElement(it, ArrayList()) }
        setContent {
            Panel(
                style = {
                    foreground(Color.RED)
                    font(bold)
                },
            ) {
                SwingNode(
                    factory = { JLabel() },
                    modifier = SwingModifier.styleable(PlainProbe) { if (withCustom) custom.provide("c") },
                )
            }
        }
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED) { foreground }.assertProperty(bold) { font }

        withCustom = true
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(Color.RED) { foreground }.assertProperty(bold) { font }
    }

    @Test
    fun aChangedElementOfTheSameClassUpdatesItsNodeInPlace() = runComposeSwingTest {
        var value by mutableStateOf("a")
        val log = ArrayList<String>()
        val property = stylePropertyOf<String> { TagElement(it, log) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier.styleable(PlainProbe) { property.provide(value) },
            )
        }
        awaitIdle()
        assertEquals(listOf("attach:tag", "update:tag=a"), log)
        log.clear()

        value = "b"
        awaitIdle()

        assertEquals(listOf("update:tag=b"), log)
    }

    @Test
    fun aChangedElementWhoseNodeAutoInvalidatesHandsTheDeclaredNodesOverAgain() = runComposeSwingTest {
        var value by mutableStateOf("a")
        val property = stylePropertyOf<String> { TagElement(it, ArrayList()) }
        setContent {
            SwingNode(
                factory = { HandoffLabel() },
                modifier = SwingModifier.styleable(PlainProbe) { property.provide(value) },
            )
        }
        awaitIdle()
        val label = onNodeOfType<HandoffLabel>().fetch<HandoffLabel>()
        val handoffs = label.handoffs

        value = "b"
        awaitIdle()

        assertEquals(handoffs + 1, label.handoffs, "the paint cache of the listener is told the node changed")
    }

    @Test
    fun anUnchangedElementIsNotWrittenAgain() = runComposeSwingTest {
        var other by mutableStateOf(0)
        val log = ArrayList<String>()
        val property = stylePropertyOf<String> { TagElement(it, log) }
        val unrelated = stylePropertyOf<String> { OtherElement(it, ArrayList()) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        property.provide("a")
                        unrelated.provide(other.toString())
                    },
            )
        }
        awaitIdle()
        log.clear()

        other = 1
        awaitIdle()

        assertEquals(emptyList(), log)
    }

    @Test
    fun anElementOfAnotherTargetTypeIsRefusedLikeAModifierElement() = runComposeSwingTest {
        var restyle by mutableStateOf(false)
        val buttonOnly = stylePropertyOf<Unit> { ButtonOnlyElement }
        setContent {
            SwingNode(
                factory = { JLabel("styled") },
                modifier = SwingModifier.styleable(PlainProbe) { if (restyle) buttonOnly.provide(Unit) },
            )
        }
        awaitIdle()

        val failure =
            assertFailsWith<IllegalStateException> {
                Snapshot.withMutableSnapshot { restyle = true }
                awaitIdle()
            }

        assertEquals(
            "Modifier element buttonOnly requires a javax.swing.JButton target, but the component is a " +
                "javax.swing.JLabel",
            failure.message,
        )
    }

    @Test
    fun aChangedLayoutElementUpdatesItsNodeAndTheParentReadsItAgain() = runComposeSwingTest {
        var amount by mutableStateOf(1)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = SwingModifier.styleable(PlainProbe) { InsetProperty.provide(amount) },
                )
            }
        }
        val label = onNodeWithText("styled").fetch<JLabel>()
        val declared = layout.elementsOf(label).filterIsInstance<InsetNode>().single()
        assertEquals(1, declared.amount)
        val declarations = layout.declarations.size

        amount = 3
        awaitIdle()

        val read = layout.elementsOf(label).filterIsInstance<InsetNode>().single()
        assertEquals(3, read.amount)
        assertSame(declared, read, "a same-key layout element keeps its node")
        assertTrue(read.isAttached, "the kept node stays attached")
        assertEquals(declarations + 1, layout.declarations.size, "the parent is told once")
    }

    private fun List<String>.lifecycle() = filterNot { it.startsWith("update:") }
}

private class HandoffLabel :
    JLabel(),
    DeclaredNodesListener {
    var handoffs = 0
        private set

    override fun onDeclaredNodesChanged(
        componentNode: SwingComponentNode<*>,
        nodes: List<SwingModifier.Node>,
    ) {
        handoffs++
    }
}

private data object ButtonOnlyElement :
    SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
    override val name: String get() = "buttonOnly"
    override val targetType: Class<JButton> get() = JButton::class.java

    override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit
}

private sealed class LoggedTaggedElement(
    private val tag: String,
    private val value: String,
    private val log: MutableList<String>,
) : SwingModifier.NodeElement<JLabel, LoggedTaggedElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): Node = Node(tag, log)

    override val declaredValues: Map<String, Any?> get() = mapOf("value" to value)

    override fun equals(other: Any?): Boolean =
        other is LoggedTaggedElement && javaClass == other.javaClass && value == other.value

    override fun hashCode(): Int = 31 * javaClass.hashCode() + value.hashCode()

    override fun update(node: Node) {
        log += "update:$tag=$value"
    }

    class Node(
        private val tag: String,
        private val log: MutableList<String>,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override val shouldAutoInvalidate: Boolean get() = true

        override fun onAttach() {
            log += "attach:$tag"
        }

        override fun onDetach() {
            log += "detach:$tag"
        }
    }
}

private class FirstElement(
    value: String,
    log: MutableList<String>,
) : LoggedTaggedElement("first", value, log)

private class MiddleElement(
    value: String,
    log: MutableList<String>,
) : LoggedTaggedElement("middle", value, log)

private class LastElement(
    value: String,
    log: MutableList<String>,
) : LoggedTaggedElement("last", value, log)

private class CustomElement(
    value: String,
    log: MutableList<String>,
) : LoggedTaggedElement("custom", value, log)

private class TagElement(
    value: String,
    log: MutableList<String>,
) : LoggedTaggedElement("tag", value, log)

private class OtherElement(
    value: String,
    log: MutableList<String>,
) : LoggedTaggedElement("other", value, log)
