// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.layout.ParentDataModifier
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.SlotAttachment
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.layout.RawParentProtocol
import org.jetbrains.compose.swing.modifier.layout.slot
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.awt.Container
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ModifierPartitionTest {
    @Test
    fun parentLayoutElementsAreEmptyWithoutDeclarationsAndResolveSameKeyLastWins() {
        val partition = ModifierPartition()
        SwingModifier.testTag("tag").foldIn(partition) { current, element ->
            current.take(element)
            current
        }
        assertTrue(partition.parentLayoutElements.isEmpty())

        val first = TestParentLayoutElement("first")
        val second = TestParentLayoutElement("second")
        val modifier = SwingModifier then first then second
        modifier.foldIn(partition) { current, element ->
            current.take(element)
            current
        }

        assertEquals(listOf(second), partition.parentLayoutElements)
    }

    @Test
    fun additiveParentLayoutElementsAreRetainedInDeclarationOrder() {
        val partition = ModifierPartition()
        val first = AdditiveParentLayoutElement("first")
        val second = AdditiveParentLayoutElement("second")

        (SwingModifier then first then second).foldIn(
            partition,
        ) { current, element -> current.also { it.take(element) } }

        assertEquals(listOf(first, second), partition.parentLayoutElements)
    }

    @Test
    fun anElementCannotBeBothANodeAndAParentLayoutDeclaration() {
        val partition = ModifierPartition()
        assertFailsWith<IllegalArgumentException> { partition.take(AmbiguousElement) }
        assertEquals(emptyList(), partition.parentLayoutElements)
    }

    @Test
    fun parentDataResolvesLastWinsAndAdditiveDeclarationsBeforeFolding() {
        val partition = ModifierPartition()
        val modifier =
            SwingModifier then
                AppendParentData("first", key = "shared") then
                AppendParentData("fourth", key = "subscription", additive = true) then
                AppendParentData("second", key = "shared") then
                AppendParentData("third", key = "other") then
                AppendParentData("fifth", key = "subscription", additive = true)

        modifier.foldIn(partition) { current, element -> current.also { it.take(element) } }

        assertEquals(listOf("fourth", "second", "third", "fifth"), partition.parentData)
    }

    @Test
    fun parentDataFromDifferentFamiliesIsRefusedRegardlessOfOrder() {
        listOf(
            SwingModifier then AppendParentData("first", parentProtocol = FirstProtocol) then
                AppendParentData("second", parentProtocol = SecondProtocol),
            SwingModifier then AppendParentData("second", parentProtocol = SecondProtocol) then
                AppendParentData("first", parentProtocol = FirstProtocol),
        ).forEach { modifier ->
            val partition = ModifierPartition()
            modifier.foldIn(partition) { current, element -> current.also { it.take(element) } }
            assertFailsWith<IllegalArgumentException> { partition.parentData }
        }
    }

    @Test
    fun equalButDistinctParentProtocolsAreDifferentFamilies() {
        val partition = ModifierPartition()
        (
            SwingModifier then
                AppendParentData("first", parentProtocol = EqualParentProtocol("same")) then
                AppendParentData("second", parentProtocol = EqualParentProtocol("same"))
        ).foldIn(partition) { current, element ->
            current.also { it.take(element) }
        }

        assertFailsWith<IllegalArgumentException> { partition.parentData }
    }

    @Test
    fun slotsAndLayoutDeclarationsShareKeyedResolution() {
        val attachment = SlotAttachment<Container> { _, _, _ -> {} }
        val partition = ModifierPartition()
        (
            SwingModifier
                .slot(RawParentProtocol, "first", attachment)
                .slot(RawParentProtocol, "second", attachment)
                .then(TestParentLayoutElement("layout"))
        ).foldIn(partition) { current, element ->
            current.also { it.take(element) }
        }

        assertEquals("second", partition.slot?.regionName)
        assertEquals(listOf(partition.slot, TestParentLayoutElement("layout")), partition.parentDeclarations)
    }

    @Test
    fun nodeElementsShareDeclarationOrderAndExcludeParentData() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val updates = mutableListOf<String>()
        val layout = TestLayoutNodeElement("layout", updates)
        val modifier =
            RecordingComponentElement("first", updates) then
                ParentDataLayoutNodeElement(updates) then
                layout then
                RecordingComponentElement("keyed", updates, additive = false) then
                RecordingComponentElement("second", updates)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                SwingNode(factory = ::JLabel, modifier = modifier)
            }
        }

        val child = onNodeOfType<JLabel>().fetch()
        assertEquals("parent data", manager.parentDataOf(child))
        assertEquals(listOf<ParentLayoutElement>(layout.node), manager.elementsOf(child))
        assertEquals(listOf("first", "layout", "keyed", "second"), updates)
    }

    @Test
    fun aKeyedNodeBackedLayoutElementDeclaredAgainTakesOnlyItsLastPlace() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val updates = mutableListOf<String>()
        val additive = TestLayoutNodeElement("additive", updates)
        val first = KeyedLayoutNodeElement("first", updates)
        val other = TestParentLayoutElement("other")
        val last = KeyedLayoutNodeElement("last", updates)
        val modifier =
            additive then
                first then
                RecordingComponentElement("between", updates) then
                other then
                last
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                SwingNode(factory = ::JLabel, modifier = modifier)
            }
        }

        val child = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf<ParentLayoutElement>(additive.node, other, last.node), manager.elementsOf(child))
        assertEquals(listOf("additive", "between", "last"), updates)
    }
}

private data class RecordingComponentElement(
    override val name: String,
    private val updates: MutableList<String>,
    override val additive: Boolean = true,
) : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>) {
        updates += name
    }
}

private open class TestLayoutNodeElement(
    private val label: String,
    private val updates: MutableList<String>,
) : ParentLayoutNodeElement<TestLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label)

    val node = TestLayoutNode()

    override val parentProtocol: ParentProtocol<*> get() = TestParentProtocol

    override val additive: Boolean get() = true

    override fun create(): TestLayoutNode = node

    override fun update(node: TestLayoutNode) {
        updates += label
    }

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

/** A node-backed layout declaration keyed by its class, so a later one replaces it. */
private class KeyedLayoutNodeElement(
    label: String,
    updates: MutableList<String>,
) : TestLayoutNodeElement(label, updates) {
    override val declaredValues: Map<String, Any?> get() = mapOf("keyed" to true)

    override val additive: Boolean get() = false
}

/** A node-backed layout declaration that is also parent data, which leaves the layout elements. */
private class ParentDataLayoutNodeElement(
    updates: MutableList<String>,
) : TestLayoutNodeElement("parent data", updates),
    ParentDataModifier {
    override val declaredValues: Map<String, Any?> get() = mapOf("parentData" to true)

    override fun modifyParentData(parentData: Any?): Any = "parent data"
}

private class TestLayoutNode : ParentLayoutNode() {
    override val parentProtocol: ParentProtocol<*> get() = TestParentProtocol
}

private data class TestParentLayoutElement(
    override val name: String,
) : ParentLayoutElement {
    override val parentProtocol: ParentProtocol<*> get() = TestParentProtocol
}

private data class AdditiveParentLayoutElement(
    override val name: String,
) : ParentLayoutElement {
    override val parentProtocol: ParentProtocol<*> get() = TestParentProtocol

    override val additive: Boolean get() = true
}

private data object AmbiguousElement :
    SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>(),
    ParentLayoutElement {
    override val targetType: Class<Component> get() = Component::class.java

    override val key: Any get() = javaClass

    override val additive: Boolean get() = false

    override val inheritable: Boolean get() = false

    override val parentProtocol: ParentProtocol<*> get() = TestParentProtocol

    override fun create(): SwingModifier.ComponentNode<Component> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<Component>): Unit = Unit
}

private data class AppendParentData(
    val value: String,
    override val key: Any = value,
    override val additive: Boolean = false,
    override val parentProtocol: ParentProtocol<*> = FirstProtocol,
) : ParentDataModifier {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "value" to value,
            "key" to key,
            "additive" to additive,
            "parentProtocol" to parentProtocol,
        )

    override fun modifyParentData(parentData: Any?): Any =
        (parentData as? List<*>)?.filterIsInstance<String>().orEmpty() + value
}

private data object FirstProtocol : ParentProtocol<Container> {
    override val hostType: Class<Container> get() = Container::class.java

    override val description: String get() = "first test parent data"

    override fun accepts(parent: Container): Boolean = true
}

private data object SecondProtocol : ParentProtocol<Container> {
    override val hostType: Class<Container> get() = Container::class.java

    override val description: String get() = "second test parent data"

    override fun accepts(parent: Container): Boolean = true
}

private data object TestParentProtocol : ParentProtocol<Container> {
    override val hostType: Class<Container> get() = Container::class.java

    override val description: String get() = "test parent"

    override fun accepts(parent: Container): Boolean = true
}

private data class EqualParentProtocol(
    override val description: String,
) : ParentProtocol<Container> {
    override val hostType: Class<Container> get() = Container::class.java

    override fun accepts(parent: Container): Boolean = true
}
