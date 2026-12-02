// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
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
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onParent
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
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

/** Reads the local only in lifecycle callbacks. */
private data class LifecycleLocalElement(
    private val local: CompositionLocal<String>,
) : SwingModifier.NodeElement<JLabel, LifecycleLocalElement.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("local" to local)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): Node = Node(local)

    override fun update(node: Node) {
        node.component.name = node.currentValueOf(local)
    }

    class Node(
        private val local: CompositionLocal<String>,
    ) : SwingModifier.ComponentNode<JLabel>(),
        CompositionLocalConsumerModifierNode {
        private var originalName: String? = null
        private var originalToolTip: String? = null

        override fun onAttach() {
            originalName = component.name
            originalToolTip = component.toolTipText
            component.toolTipText = currentValueOf(local)
        }

        override fun onDetach() {
            component.name = originalName
            component.toolTipText = originalToolTip
        }
    }
}

private val NameProperty =
    ComponentPropertyDescriptor<Component, String?>("name", { it.name }, { component, value -> component.name = value })

/** Contributes the name from [local] to [NameProperty], so a later contribution to it stands over it. */
private class PropertyNameFromLocalNode(
    private val local: CompositionLocal<String>,
) : SwingModifier.ComponentNode<Component>(),
    CompositionLocalConsumerModifierNode,
    PropertyModifierNode {
    override fun ComponentPropertyScope.applyProperties() {
        set(NameProperty, currentValueOf(local))
    }
}

private class PropertyNameFromLocalElement(
    private val local: CompositionLocal<String>,
    private val onCreate: (PropertyNameFromLocalNode) -> Unit = {},
) : SwingModifier.NodeElement<Component, PropertyNameFromLocalNode>() {
    override val name: String get() = "propertyName"

    override val declaredValues: Map<String, Any?> get() = mapOf("local" to local)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): PropertyNameFromLocalNode = PropertyNameFromLocalNode(local).also(onCreate)

    override fun update(node: PropertyNameFromLocalNode): Unit = Unit

    override fun equals(other: Any?): Boolean = other is PropertyNameFromLocalElement && local === other.local

    override fun hashCode(): Int = System.identityHashCode(local)
}

class CompositionLocalConsumerModifierNodeTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("localKinds")
    fun aChangedLocalUpdatesPropertiesAndLeavesLifecycleReadsKept(local: ProvidableCompositionLocal<String>) =
        runComposeSwingTest {
            var value by mutableStateOf("hello")
            val element = LifecycleLocalElement(local)
            setContent {
                CompositionLocalProvider(local provides value) {
                    Label("lifecycle", modifier = SwingModifier then element)
                    Label("property", modifier = SwingModifier then PropertyNameFromLocalElement(local))
                }
            }
            val propertyLabel = onAllNodesOfType<JLabel>().filterToOne(SwingMatcher.hasText("property"))
            val lifecycleLabel = onAllNodesOfType<JLabel>().filterToOne(SwingMatcher.hasText("lifecycle"))
            propertyLabel.assertProperty("hello") { name }
            lifecycleLabel.assertProperty("hello") { name }.assertProperty("hello") { toolTipText }

            value = "changed"
            awaitIdle()

            propertyLabel.assertProperty("changed") { name }
            lifecycleLabel.assertProperty("hello") { name }.assertProperty("hello") { toolTipText }
        }

    @Test
    fun aChangedLocalStaticRefreshesAnActiveConsumerWithoutUpdatingADetachedConsumer() = runComposeSwingTest {
        var value by mutableStateOf("initial")
        var needed by mutableStateOf(true)
        lateinit var detachedNode: DemandLocalElement.Node
        val onCreate: (DemandLocalElement.Node) -> Unit = { detachedNode = it }
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                Label(
                    "",
                    modifier = DemandLocalElement(needed, onCreate) then PropertyNameFromLocalElement(LocalStatic),
                )
            }
        }
        assertEquals(listOf("initial"), detachedNode.updates)

        needed = false
        awaitIdle()
        assertEquals(listOf("initial"), detachedNode.updates)
        assertFalse(detachedNode.isAttached)

        value = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assert(SwingMatcher.hasName("changed"))
        assertFalse(detachedNode.isAttached)
        assertEquals(listOf("initial"), detachedNode.updates)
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

    @Test
    fun aChangedLocalStaticRepaintsTheParentLayingOutALayoutNode() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        val repaints = mutableListOf<Rectangle>()
        val layout = mockk<MeasurementLayoutManager>(relaxed = true)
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
        repaints.clear()

        value = "changed"
        awaitIdle()

        onNodeOfType<JLabel>().onParent().assertIsOfType<JPanel>().assertProperty(
            true,
            "the parent of a layout node that reads locals is repainted when the locals change",
        ) { repaints.contains(Rectangle(0, 0, width, height)) }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("localKinds")
    fun aChangedLocalLeavesALaterPropertyContributionKept(local: ProvidableCompositionLocal<String>) =
        runComposeSwingTest {
            var value by mutableStateOf("hello")
            var declared by mutableStateOf(true)
            setContent {
                CompositionLocalProvider(local provides value) {
                    Label(
                        "",
                        modifier =
                            if (declared) {
                                SwingModifier
                                    .then(PropertyNameFromLocalElement(local))
                                    .property(NameProperty, "later")
                            } else {
                                SwingModifier
                            },
                    )
                }
            }
            value = "changed"
            awaitIdle()
            onNodeOfType<JLabel>().assertProperty("later", "the later contribution stands") { name }
            declared = false
            awaitIdle()
            onNodeOfType<JLabel>().assertProperty(null, "both contributions are released") { name }
        }

    @Test
    fun aChangedLocalUpdatesAPropertyInAMenuComposition() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        val menu =
            composeMenu {
                CompositionLocalProvider(LocalDynamic provides value) {
                    MenuItem(
                        "",
                        onClick = {},
                        modifier = SwingModifier.then(PropertyNameFromLocalElement(LocalDynamic)),
                    )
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
                Label(
                    "",
                    modifier =
                        if (consuming) {
                            SwingModifier.then(
                                PropertyNameFromLocalElement(LocalDynamic),
                            )
                        } else {
                            SwingModifier
                        },
                )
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
        var created: WeakReference<PropertyNameFromLocalNode>? = null
        val element = PropertyNameFromLocalElement(LocalDynamic) { created = WeakReference(it) }
        var consuming by mutableStateOf(true)
        setContent {
            // A provided dynamic local is snapshot state, so the node's read of it registers a scope.
            CompositionLocalProvider(LocalDynamic provides "hello") {
                Label("", modifier = if (consuming) element else SwingModifier)
            }
        }
        val createdReference = assertNotNull(created, "the consuming modifier must create a node")
        assertEquals(true, createdReference.get()?.isAttached, "the consuming node must attach before withdrawal")
        onNodeOfType<JLabel>().assertProperty("hello") { name }
        consuming = false
        awaitIdle()
        assertTrue(isCollected(createdReference), "a detached node must not stay reachable from the composition")
    }

    @Test
    fun currentValueOfAndComponentFailOnANodeThatIsNotAttached() {
        val node = PropertyNameFromLocalNode(LocalDynamic)
        assertFalse(node.isAttached)
        assertFailsWith<IllegalStateException> { node.currentValueOf(LocalDynamic) }
        assertFailsWith<IllegalStateException> { node.component }
    }

    companion object {
        @JvmStatic
        fun localKinds(): List<Arguments> = listOf(
            Arguments.of(Named.of("dynamic local", LocalDynamic)),
            Arguments.of(Named.of("static local", LocalStatic)),
        )
    }
}

private data class DemandLocalElement(
    val needed: Boolean,
    val onCreate: (Node) -> Unit,
) : SwingModifier.NodeElement<Component, DemandLocalElement.Node>() {
    override val declaredValues get() = mapOf("needed" to needed)

    override val targetType: Class<Component> get() = Component::class.java

    override fun NodeAttachScope.needsNode(): Boolean = needed

    override fun create(): Node = Node().also(onCreate)

    override fun update(node: Node) {
        node.updates += node.currentValueOf(LocalStatic)
    }

    class Node :
        SwingModifier.ComponentNode<Component>(),
        CompositionLocalConsumerModifierNode {
        val updates = mutableListOf<String>()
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
