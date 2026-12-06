// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import io.mockk.every
import io.mockk.mockk
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.menu.MenuItem
import org.jetbrains.compose.swing.composeMenu
import org.jetbrains.compose.swing.layout.MeasurementLayoutManager
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onParent
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.Rectangle
import java.lang.ref.WeakReference
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val LocalDynamic = compositionLocalOf { "default" }

private val LocalStatic = staticCompositionLocalOf { "default" }

/** Restores the name it found. */
private class NameFromLocalNode(
    val local: CompositionLocal<String>,
) : SwingModifier.ComponentNode<Component>(),
    CompositionLocalConsumerModifierNode {
    private var original: String? = null

    override fun onAttach() {
        original = component.name
    }

    override fun onDetach() {
        component.name = original
    }
}

private class NameFromLocalElement(
    private val local: CompositionLocal<String>,
    override val additive: Boolean = false,
    private val onUpdate: (String) -> Unit = {},
    private val onCreate: (NameFromLocalNode) -> Unit = {},
) : SwingModifier.NodeElement<Component, NameFromLocalNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("local" to local, "additive" to additive)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): NameFromLocalNode = NameFromLocalNode(local).also(onCreate)

    override fun update(node: NameFromLocalNode) {
        val name = node.currentValueOf(node.local)
        node.component.name = name
        onUpdate(name)
    }

    override fun equals(other: Any?): Boolean =
        other is NameFromLocalElement && local === other.local && additive == other.additive

    override fun hashCode(): Int = 31 * System.identityHashCode(local) + additive.hashCode()
}

private fun SwingModifier.nameFrom(local: CompositionLocal<String>): SwingModifier =
    this then NameFromLocalElement(local)

private class FixedNameNode : SwingModifier.ComponentNode<Component>() {
    private var original: String? = null

    override fun onAttach() {
        original = component.name
    }

    override fun onDetach() {
        component.name = original
    }
}

/** Writes the same property as [NameFromLocalElement] under another key, reading no local. */
private data class FixedNameElement(
    private val value: String,
) : SwingModifier.NodeElement<Component, FixedNameNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("value" to value)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): FixedNameNode = FixedNameNode()

    override fun update(node: FixedNameNode) {
        node.component.name = value
    }
}

private fun SwingModifier.fixedName(name: String): SwingModifier = this then FixedNameElement(name)

class CompositionLocalConsumerModifierNodeTest {
    @Test
    fun currentValueOfResolvesTheLocalInScopeWhereTheNodeWasDeclared() = runComposeSwingTest {
        setContent {
            CompositionLocalProvider(LocalDynamic provides "hello") {
                Label("", modifier = SwingModifier.nameFrom(LocalDynamic))
            }
        }
        onNodeOfType<JLabel>().assert(SwingMatcher.hasName("hello"))
    }

    @Test
    fun aChangedLocalDynamicRunsUpdateAgain() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        setContent {
            CompositionLocalProvider(LocalDynamic provides value) {
                Label("", modifier = SwingModifier.nameFrom(LocalDynamic))
            }
        }
        value = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assert(SwingMatcher.hasName("changed"))
    }

    @Test
    fun aChangedLocalStaticRunsUpdateAgain() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                Label("", modifier = SwingModifier.nameFrom(LocalStatic))
            }
        }
        value = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assert(SwingMatcher.hasName("changed"))
    }

    @Test
    fun aChangedLocalStaticIsReadByTheParentLayingOutALayoutNode() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        var node: StaticReadingLayoutNode? = null
        var seen: String? = null
        var parent: Container? = null
        val relayout: (StaticReadingLayoutNode) -> Unit = { parent?.revalidate() }
        val layout = mockk<MeasurementLayoutManager>(relaxed = true)
        every { layout.declareComponentLayout(any(), any(), any()) } answers {
            node = thirdArg<List<ParentLayoutElement>>().filterIsInstance<StaticReadingLayoutNode>().singleOrNull()
        }
        // Measures under observeReads, as a parent reading a layout node does.
        every { layout.layoutContainer(any()) } answers {
            parent = firstArg()
            node?.let { read -> read.observeReads(relayout) { seen = read.currentValueOf(LocalStatic) } }
        }
        every { layout.preferredLayoutSize(any()) } answers { Dimension() }
        every { layout.minimumLayoutSize(any()) } answers { Dimension() }
        every { layout.maximumLayoutSize(any()) } answers { Dimension(Int.MAX_VALUE, Int.MAX_VALUE) }
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                SwingNode(factory = { JPanel(layout) }, content = {
                    Label("", modifier = SwingModifier then StaticReadingLayoutElement)
                })
            }
        }
        assertEquals("hello", seen)
        value = "changed"
        awaitIdle()
        assertEquals("changed", seen, "the parent lays the child out again with the new value")
    }

    @ParameterizedTest(name = "observed read first, or null for no reads: {0}")
    @NullSource
    @ValueSource(booleans = [false, true])
    fun aChangedLocalStaticRepaintsTheParentLayingOutALayoutNode(observedFirst: Boolean?) = runComposeSwingTest {
        var value by mutableStateOf("hello")
        var node: StaticReadingLayoutNode? = null
        val repaints = mutableListOf<Rectangle>()
        val layout = mockk<MeasurementLayoutManager>(relaxed = true)
        every { layout.declareComponentLayout(any(), any(), any()) } answers {
            node = thirdArg<List<ParentLayoutElement>>().filterIsInstance<StaticReadingLayoutNode>().singleOrNull()
        }
        every { layout.preferredLayoutSize(any()) } answers { Dimension(120, 40) }
        every { layout.minimumLayoutSize(any()) } answers { Dimension() }
        every { layout.maximumLayoutSize(any()) } answers { Dimension(Int.MAX_VALUE, Int.MAX_VALUE) }
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                SwingNode(
                    factory = {
                        object : JPanel(layout) {
                            override fun repaint(
                                tm: Long,
                                x: Int,
                                y: Int,
                                width: Int,
                                height: Int,
                            ) {
                                repaints += Rectangle(x, y, width, height)
                                super.repaint(tm, x, y, width, height)
                            }
                        }
                    },
                    content = {
                        Label("", modifier = SwingModifier then StaticReadingLayoutElement)
                    },
                )
            }
        }
        onNodeOfType<JLabel>()
            .onParent()
            .assertIsOfType<JPanel>()
            .assertProperty(true, "the parent has an area to repaint") { width > 0 && height > 0 }
        if (observedFirst != null) {
            val layoutNode = assertNotNull(node)

            fun readUnderObservation() {
                layoutNode.observeReads({}) { assertEquals("hello", layoutNode.currentValueOf(LocalStatic)) }
            }
            if (observedFirst) readUnderObservation()
            assertEquals("hello", layoutNode.currentValueOf(LocalStatic))
            if (!observedFirst) readUnderObservation()
        }
        repaints.clear()

        value = "changed"
        awaitIdle()

        onNodeOfType<JLabel>().onParent().assertIsOfType<JPanel>().assertProperty(
            true,
            "the parent of a layout node that reads locals is repainted when the locals change",
        ) { repaints.contains(Rectangle(0, 0, width, height)) }
    }

    @Test
    fun aChangedLocalStaticIsWrittenOverTheUpdateBlockWrittenInTheSamePass() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                SwingNode(
                    factory = { JLabel() },
                    modifier = SwingModifier.nameFrom(LocalStatic),
                    update = { set(value) { name = "update $it" } },
                )
            }
        }
        value = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("changed", "the modifier writes after the update block") { name }
    }

    @Test
    fun aChangedLocalStaticLeavesALaterPropertyElementStanding() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                Label("", modifier = SwingModifier.nameFrom(LocalStatic).fixedName("later"))
            }
        }
        value = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("later", "the later declaration stands") { name }
    }

    @Test
    fun aChangedLocalDynamicLeavesALaterPropertyElementStanding() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        setContent {
            CompositionLocalProvider(LocalDynamic provides value) {
                Label("", modifier = SwingModifier.nameFrom(LocalDynamic).fixedName("later"))
            }
        }
        value = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("later", "the later declaration stands") { name }
    }

    @Test
    fun aChangedLocalStaticKeepsTheLaterKeyedPropertyOverAnAdditiveWriter() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        val updates = mutableListOf<String>()
        val additive = NameFromLocalElement(LocalStatic, additive = true, onUpdate = { updates += it })
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                Label("", modifier = additive.fixedName("property"))
            }
        }
        onNodeOfType<JLabel>().assertProperty("property") { name }
        updates.clear()
        value = "changed"
        awaitIdle()
        assertEquals(listOf("changed"), updates)
        onNodeOfType<JLabel>().assertProperty("property", "the later declaration keeps precedence") { name }
    }

    @Test
    fun aChangedLocalRunsUpdateAgainInAMenuComposition() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        val menu =
            composeMenu {
                CompositionLocalProvider(LocalDynamic provides value) {
                    MenuItem("", onClick = {}, modifier = SwingModifier.nameFrom(LocalDynamic))
                }
            }
        val item = menu.getComponent(0)
        assertEquals("hello", item.name)
        value = "changed"
        awaitIdle()
        assertEquals("changed", item.name)
    }

    @Test
    fun aDetachedNodeNoLongerFollowsTheLocal() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        var consuming by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalDynamic provides value) {
                Label("", modifier = if (consuming) SwingModifier.nameFrom(LocalDynamic) else SwingModifier)
            }
        }
        consuming = false
        awaitIdle()
        val label = onNodeOfType<JLabel>().fetch()
        assertNull(label.name)
        value = "changed"
        awaitIdle()
        assertNull(label.name)
    }

    @Test
    fun aDetachedNodeIsNotHeldByTheComposition() = runComposeSwingTest {
        var created: WeakReference<NameFromLocalNode>? = null
        val element = NameFromLocalElement(LocalDynamic) { created = WeakReference(it) }
        var consuming by mutableStateOf(true)
        setContent {
            // A provided dynamic local is snapshot state, so the node's read of it registers a scope.
            CompositionLocalProvider(LocalDynamic provides "hello") {
                Label("", modifier = if (consuming) element else SwingModifier)
            }
        }
        val createdReference = assertNotNull(created, "the consuming modifier must create a node")
        assertEquals(true, createdReference.get()?.isAttached, "the consuming node must attach before withdrawal")
        onNodeOfType<JLabel>().assert(SwingMatcher.hasName("hello"))
        consuming = false
        awaitIdle()
        assertTrue(isCollected(createdReference), "a detached node must not stay reachable from the composition")
    }

    @Test
    fun currentValueOfAndComponentFailOnANodeThatIsNotAttached() {
        val node = NameFromLocalNode(LocalDynamic)
        assertFalse(node.isAttached)
        assertFailsWith<IllegalStateException> { node.currentValueOf(LocalDynamic) }
        assertFailsWith<IllegalStateException> { node.component }
    }
}

private class StaticReadingLayoutNode :
    ParentLayoutNode(),
    CompositionLocalConsumerModifierNode {
    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol
}

private object StaticReadingLayoutElement : ParentLayoutNodeElement<StaticReadingLayoutNode>() {
    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override fun create(): StaticReadingLayoutNode = StaticReadingLayoutNode()

    override fun update(node: StaticReadingLayoutNode): Unit = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}
