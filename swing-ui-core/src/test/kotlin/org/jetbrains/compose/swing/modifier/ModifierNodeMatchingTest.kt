// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.NodeAttachScope
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.attachedChild
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.awt.Component
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ModifierNodeMatchingTest {
    @ParameterizedTest
    @CsvSource(
        "abc, cabc, -012",
        "abc, abcb, 012-",
        "abc, abac, 01-2",
        "abc, '', ''",
        "abc, ac, 02",
        "abbbc, cbbbc, -1234",
        "abbbc, abbba, 0123-",
        "abbbc, abcbc, 01-34",
        "c, bc, -0",
        "ac, abc, 0-1",
        "bc, abc, -01",
        "bc, c, 1",
        "ab, a, 0",
        "aa, a, 0",
    )
    fun aStructuralChangeVisitsTheNewElementsInOrder(
        initial: String,
        updated: String,
        matchedNodes: String,
    ) = runComposeSwingTest {
        var elements by mutableStateOf(initial)
        setContent {
            val modifier =
                elements.fold(SwingModifier as SwingModifier) { modifier, label ->
                    val element =
                        when (label) {
                            'a' -> Additive("a")
                            'b' -> SubAdditive("b")
                            else -> OtherAdditive("c")
                        }
                    modifier then element
                }
            SwingNode(factory = { ListeningPanel() }, modifier = modifier)
        }
        val panel = onNodeOfType<ListeningPanel>()
        panel.assertProperty(listOf(initial)) { received.map { it.joinToString("") } }
        val originalNodes = panel.fetch().declaredNodes

        elements = updated
        awaitIdle()
        panel.assertProperty(listOf(initial, updated)) { received.map { it.joinToString("") } }
        panel.assertProperty(matchedNodes) {
            declaredNodes.joinToString("") { node ->
                originalNodes.indexOfFirst { it === node }.takeIf { it >= 0 }?.toString() ?: "-"
            }
        }

        elements = initial
        awaitIdle()
        panel.assertProperty(listOf(initial, updated, initial)) { received.map { it.joinToString("") } }
    }

    @Test
    fun aModifierElementKeepsItsNodeWhenItsTargetKeyChanges() = runComposeSwingTest {
        var output by mutableStateOf(Output.Name)
        var value by mutableStateOf("initial")
        setContent {
            SwingNode(factory = { TargetLabel() }, modifier = SwingModifier.then(TargetedOutput(output, value)))
        }
        val label = onNodeOfType<TargetLabel>()
        label.assertProperty("initial") { name }

        value = "updated"
        awaitIdle()
        label.assertProperty("updated") { name }
        label.assertProperty(listOf("attach Name")) { events }

        output = Output.ToolTip
        awaitIdle()
        label.assertProperty("updated") { name }
        label.assertProperty(null) { toolTipText }
        label.assertProperty(listOf("attach Name")) { events }
    }

    @Test
    fun aStyledPropertyNodeKeepsItsIdentityWhenItsDescriptorChanges() = runComposeSwingTest {
        val styledName =
            stylePropertyOf(
                ComponentPropertyDescriptor<ListeningPanel, String?>(
                    name = "name",
                    read = { it.name },
                    write = { panel, value -> panel.name = value },
                ),
            )
        val styledTooltip = stylePropertyOf(ComponentProperties.toolTipText)
        var styleName by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = {
                    ListeningPanel().apply {
                        name = "original name"
                        toolTipText = "original tooltip"
                    }
                },
                modifier =
                    SwingModifier.styleable {
                        if (styleName) styledName.provide("styled name") else styledTooltip.provide("styled tooltip")
                    },
            )
        }
        val panel = onNodeOfType<ListeningPanel>()
        panel.assertProperty("styled name") { name }
        panel.assertProperty("original tooltip") { toolTipText }
        val before = panel.fetch().declaredNodes.single { it is PropertyModifierNode }

        styleName = false
        awaitIdle()

        panel.assertProperty("original name") { name }
        panel.assertProperty("styled tooltip") { toolTipText }
        val propertyNodes = buildList { before.visitDeclaredNodes { if (it is PropertyModifierNode) add(it) } }
        assertSame(before, propertyNodes.singleOrNull(), "the styled property retains its node")
    }

    @Test
    fun aSlotTakingAnotherKindOfElementHandsOverItsNewNode() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a")).then(Layout("l")))

        child.applyModifierDiff(SwingModifier.then(OtherAdditive("b")).then(Layout("l")))

        assertEquals(listOf(listOf("a", "l"), listOf("b", "l")), child.component.received)
        owner.dispose()
    }

    @Test
    fun aSlotTakingAnElementOfASubclassHandsOverANewNode() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val additive = Additive("a")
        child.applyModifierDiff(SwingModifier.then(additive).then(Layout("l")))
        val node = additive.created.single()

        child.applyModifierDiff(SwingModifier.then(SubAdditive("b")).then(Layout("l")))

        assertEquals(listOf(listOf("a", "l"), listOf("b", "l")), child.component.received)
        assertEquals(1, node.detachVisits.size, "the node built for the other class detaches")
        owner.dispose()
    }

    @Test
    fun anUpdateKeepingTheShapeUpdatesOnlyTheChangedNodeAndRemembersWhatItDeclared() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val visits = mutableListOf<List<String>>()
        val first = Additive("a", visits = visits)
        child.applyModifierDiff(SwingModifier.then(first).then(Additive("b", visits = visits)))
        val node = first.created.single()
        val installed = visits.size

        val changed = Additive("c", visits = visits)
        child.applyModifierDiff(SwingModifier.then(changed).then(Additive("b", visits = visits)))

        assertEquals(installed + 1, visits.size, "only the changed declaration updates")
        assertEquals("c", node.label)
        assertTrue(changed.created.isEmpty(), "the node stays")

        child.applyModifierDiff(
            SwingModifier.then(Additive("c", visits = visits)).then(Additive("b", visits = visits)),
        )

        assertEquals(installed + 1, visits.size, "the next update compares with the declaration the last one applied")
        owner.dispose()
    }

    @Test
    fun aDuplicateOfAnElementThatNeedsNoNodeIsNotDeclared() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())

        child.applyModifierDiff(SwingModifier.then(WithoutNode("a")).then(WithoutNode("a")))

        assertEquals(SwingModifier, child.modifier)
        owner.dispose()
    }
}

/** A single-valued element that needs no node. */
private data class WithoutNode(
    private val label: String,
) : SwingModifier.NodeElement<Component, LabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label)

    override val targetType: Class<Component> get() = Component::class.java

    override val allowsRedeclaration: Boolean get() = false

    override fun NodeAttachScope.needsNode(): Boolean = false

    override fun create(): LabelNode = LabelNode()

    override fun update(node: LabelNode) = Unit
}

private enum class Output {
    Name,
    ToolTip,
}

private class TargetLabel : JLabel() {
    val events = mutableListOf<String>()
}

private data class TargetedOutput(
    val output: Output,
    val value: String,
) : SwingModifier.NodeElement<TargetLabel, TargetedOutput.Node>() {
    override val targetType: Class<TargetLabel> get() = TargetLabel::class.java

    override val declaredValues: Map<String, String> get() = mapOf("output" to output.name, "value" to value)

    override fun create(): Node = Node(output)

    override fun update(node: Node) = node.write(value)

    class Node(
        private val output: Output,
    ) : SwingModifier.ComponentNode<TargetLabel>() {
        fun write(value: String?) {
            when (output) {
                Output.Name -> component.name = value
                Output.ToolTip -> component.toolTipText = value
            }
        }

        override fun onAttach() {
            component.events += "attach $output"
        }

        override fun onDetach() {
            write(null)
            component.events += "detach $output"
        }
    }
}

/** An [Additive] of its own class, whose node a slot holding an [Additive] cannot host. */
private class SubAdditive(
    label: String,
) : Additive(label)

/** Replaces an [Additive] node when declared at its position. */
private class OtherAdditive(
    private val label: String,
) : SwingModifier.NodeElement<Component, LabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): LabelNode = LabelNode()

    override fun update(node: LabelNode) {
        node.label = label
    }

    override fun equals(other: Any?): Boolean = other is OtherAdditive && other.label == label

    override fun hashCode(): Int = label.hashCode()
}
