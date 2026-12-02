// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ImplicitElementTest {
    @Test
    fun oneNodeSurvivesUntilTheLastProviderLeavesAndTheNodeIsIdle() = runComposeSwingTest {
        val log = ImplicitLog()
        val key = ImplicitElementKey(ImplicitDeclaration("implicit", log, winds = true))
        var inner by mutableStateOf(true)
        var outer by mutableStateOf(true)
        setContent {
            SwingNode(factory = ::JPanel, modifier = if (outer) ImplicitProvider(key) else SwingModifier) {
                SwingNode(factory = ::JPanel, modifier = ImplicitProvider(key, active = inner)) {
                    SwingNode(factory = ::JLabel)
                }
            }
        }
        val node = log.labels.single()

        inner = false
        awaitIdle()
        assertSame(node, log.labels.single())
        assertTrue(node.isAttached)
        val updates = node.updates

        outer = false
        awaitIdle()
        assertEquals(updates + 1, node.updates)
        assertTrue(node.isAttached)

        node.finish()
        awaitIdle()
        assertFalse(node.isAttached)
        assertEquals(updates + 1, node.updates)
    }

    @Test
    fun replacingAProviderWithOneThatPublishesTheSameKeyKeepsTheImplicitChildAttached() = runComposeSwingTest {
        lateinit var declarer: ImplicitProviderDeclarationNode
        val providerEvents = mutableListOf<String>()
        val childEvents = mutableListOf<String>()
        val implicitKey = ImplicitElementKey(ImplicitChild(childEvents))
        val modifier = ImplicitProviderDeclaration { declarer = it }
        setContent {
            SwingNode(factory = ::JPanel, modifier = modifier) {
                SwingNode(factory = ::JButton)
            }
        }
        val button = onNodeOfType<JButton>().fetch()
        declarer.declare(Provider("A", implicitKey, providerEvents))
        awaitIdle()
        assertEquals(listOf("A attach"), providerEvents)
        assertEquals(listOf("attach"), childEvents)

        button.addActionListener { declarer.declare(Provider("B", implicitKey, providerEvents)) }
        button.doClick(0)
        awaitIdle()

        assertEquals(listOf("A attach", "A detach", "B attach"), providerEvents)
        assertEquals(listOf("attach"), childEvents)
    }

    @Test
    fun aDormantDeclarationMasksAnImplicitElementWithTheSameKey() = runComposeSwingTest {
        val log = ImplicitLog()
        val key = ImplicitElementKey(ImplicitDeclaration("implicit", log))
        var masks by mutableStateOf(true)
        setContent {
            SwingNode(factory = ::JPanel, modifier = ImplicitProvider(key)) {
                SwingNode(
                    factory = ::JLabel,
                    modifier = if (masks) ImplicitDeclaration("implicit", log, needed = false) else SwingModifier,
                )
            }
        }
        val label = onNodeOfType<JLabel>().assertExists()
        assertTrue(log.labels.isEmpty())

        masks = false
        awaitIdle()

        label.assertProperty("implicit") { name }
        assertEquals(1, log.labels.size)
    }

    @Test
    fun implicitElementsFollowTheDeclaredModifierAndTheNearestProviderWritesLast() = runComposeSwingTest {
        val log = ImplicitLog()
        val first = ImplicitElementKey(ImplicitDeclaration("first", log))
        val second = ImplicitElementKey(ImplicitDeclaration("second", log))
        var nearerFirst by mutableStateOf(true)
        setContent {
            SwingNode(factory = ::JPanel, modifier = ImplicitProvider(first)) {
                SwingNode(factory = ::JPanel, modifier = ImplicitProvider(second)) {
                    SwingNode(
                        factory = ::JPanel,
                        modifier = if (nearerFirst) ImplicitProvider(first) else SwingModifier,
                    ) {
                        VirtualSwingNode { SwingNode(factory = ::JLabel, modifier = SwingModifier.name("declared")) }
                    }
                }
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("first") { name }

        nearerFirst = false
        awaitIdle()

        label.assertProperty("second") { name }
        assertEquals(2, log.labels.size)
    }

    @Test
    fun reorderingRetainedProvidersUpdatesTheDescendantsImplicitName() = runComposeSwingTest {
        val consumers = mutableListOf<NearestProviderName.Node>()
        val implicitKey = ImplicitElementKey(NearestProviderName { consumers += it })
        val first = NameProvider("first", implicitKey)
        val second = NameProvider("second", implicitKey)
        var reversed by mutableStateOf(false)
        setContent {
            SwingNode(factory = ::JPanel, modifier = if (reversed) second then first else first then second) {
                SwingNode(factory = ::JLabel)
            }
        }
        awaitIdle()

        val label = onNodeOfType<JLabel>()
        label.assertProperty("second") { name }
        val consumer = consumers.single()
        val originalOrder = consumer.providers()
        assertEquals(listOf("second", "first"), originalOrder.map { it.value })

        reversed = true
        awaitIdle()

        assertEquals(originalOrder.reversed(), consumer.providers())
        label.assertProperty("first") { name }
    }

    @Test
    fun aFreshSubtreeTakesTheImplicitElementOnItsFirstPass() = runComposeSwingTest {
        val log = ImplicitLog()
        val key = ImplicitElementKey(ImplicitDeclaration("implicit", log))
        setContent {
            SwingNode(factory = ::JPanel, modifier = ImplicitProvider(key)) {
                VirtualSwingNode { SwingNode(factory = ::JLabel) }
            }
        }
        assertEquals(listOf(0), log.labelOccurrences)
        assertEquals(1, log.labels.single().updates)
        onNodeOfType<JLabel>().assertProperty("implicit") { name }
    }

    @Test
    fun aSweepUpdatesDescendantsBeforeTheirObserverCallbacks() = runComposeSwingTest {
        val log = ImplicitLog()
        val key = ImplicitElementKey(ImplicitDeclaration("implicit", log))
        val providerUpdates = mutableStateListOf<Unit>()
        var provide by mutableStateOf(false)
        val observed = mutableListOf<String?>()
        val provider = ImplicitProvider(key, afterUpdate = { providerUpdates += Unit })
        val observer = NameObserver(read = { providerUpdates.size }, report = { observed += it })
        setContent {
            SwingNode(
                factory = ::JPanel,
                modifier = if (provide) provider else SwingModifier,
            ) {
                SwingNode(factory = ::JLabel, modifier = observer)
            }
        }

        provide = true
        awaitIdle()

        assertEquals(listOf<String?>("implicit"), observed)
    }

    @Test
    fun movingIntoAndOutOfAProviderReconcilesTheSameComponent() = runComposeSwingTest {
        val log = ImplicitLog()
        val key = ImplicitElementKey(ImplicitDeclaration("implicit", log))
        var provided by mutableStateOf(false)
        val moved =
            movableContentOf {
                VirtualSwingNode { SwingNode(factory = { JLabel().apply { name = "original" } }) }
            }
        setContent {
            SwingNode(factory = ::JPanel) { if (!provided) moved() }
            SwingNode(factory = ::JPanel, modifier = ImplicitProvider(key)) { if (provided) moved() }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertTrue(log.labels.isEmpty())

        provided = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(true) { this === label }
        onNodeOfType<JLabel>().assertProperty("implicit") { name }

        provided = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(true) { this === label }
        onNodeOfType<JLabel>().assertProperty("original") { name }
        assertFalse(log.labels.single().isAttached)
    }

    @Test
    fun aMovedGroupLosesItsImplicitElementWhenTheLastProviderWithdrawsInTheSameBatch() = runComposeSwingTest {
        val log = ImplicitLog()
        val key = ImplicitElementKey(ImplicitDeclaration("implicit", log))
        var active by mutableStateOf(true)
        var first by mutableStateOf(true)
        val moved =
            movableContentOf {
                VirtualSwingNode { SwingNode(factory = { JLabel().apply { name = "original" } }) }
            }
        setContent {
            SwingNode(factory = ::JPanel, modifier = ImplicitProvider(key, active = active)) { if (first) moved() }
            SwingNode(factory = ::JPanel) { if (!first) moved() }
        }
        val label = onNodeOfType<JLabel>().fetch()
        onNodeOfType<JLabel>().assertProperty("implicit") { name }

        Snapshot.withMutableSnapshot {
            active = false
            first = false
        }
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(true) { this === label }
        onNodeOfType<JLabel>().assertProperty("original") { name }
        assertFalse(log.labels.single().isAttached)
    }

    @Test
    fun nestedMovedGroupsLoseTheirImplicitElementWhenTheLastProviderWithdrawsInTheSameBatch() = runComposeSwingTest {
        val log = ImplicitLog()
        val key = ImplicitElementKey(ImplicitDeclaration("implicit", log))
        var active by mutableStateOf(true)
        var first by mutableStateOf(true)
        val moved =
            movableContentOf {
                VirtualSwingNode {
                    VirtualSwingNode {
                        SwingNode(factory = { JLabel().apply { name = "original" } })
                    }
                }
            }
        setContent {
            SwingNode(factory = ::JPanel, modifier = ImplicitProvider(key, active = active)) { if (first) moved() }
            SwingNode(factory = ::JPanel) { if (!first) moved() }
        }
        val label = onNodeOfType<JLabel>().fetch()
        onNodeOfType<JLabel>().assertProperty("implicit") { name }

        Snapshot.withMutableSnapshot {
            active = false
            first = false
        }
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(true) { this === label }
        onNodeOfType<JLabel>().assertProperty("original") { name }
        assertFalse(log.labels.single().isAttached)
    }

    @Test
    fun aMovedGroupKeepsItsImplicitElementUnderAParentStillUnderAnotherProvider() = runComposeSwingTest {
        val log = ImplicitLog()
        val key = ImplicitElementKey(ImplicitDeclaration("implicit", log))
        var active by mutableStateOf(true)
        var first by mutableStateOf(true)
        val moved =
            movableContentOf {
                VirtualSwingNode { SwingNode(factory = { JLabel().apply { name = "original" } }) }
            }
        setContent {
            SwingNode(factory = ::JPanel, modifier = ImplicitProvider(key, active = active)) { if (first) moved() }
            SwingNode(factory = ::JPanel, modifier = ImplicitProvider(key)) { if (!first) moved() }
        }
        val label = onNodeOfType<JLabel>().fetch()
        onNodeOfType<JLabel>().assertProperty("implicit") { name }

        Snapshot.withMutableSnapshot {
            active = false
            first = false
        }
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(true) { this === label }
        onNodeOfType<JLabel>().assertProperty("implicit") { name }
        assertTrue(log.labels.single().isAttached)
    }

    private data class ImplicitProviderDeclaration(
        val onCreate: (ImplicitProviderDeclarationNode) -> Unit,
    ) : SwingModifier.NodeElement<JPanel, ImplicitProviderDeclarationNode>() {
        override val targetType: Class<JPanel> get() = JPanel::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): ImplicitProviderDeclarationNode = ImplicitProviderDeclarationNode().also(onCreate)

        override fun update(node: ImplicitProviderDeclarationNode) = Unit
    }

    private class ImplicitProviderDeclarationNode : DelegatingNode<JPanel>() {
        fun declare(provider: Provider) = declareElements(listOf(provider))
    }

    private class Provider(
        val id: String,
        val implicitKey: ImplicitElementKey,
        val events: MutableList<String>,
    ) : SwingModifier.NodeElement<JPanel, Provider.Node>() {
        override val targetType: Class<JPanel> get() = JPanel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val key: Any get() = id
        override val declaredValues: Map<String, Any?> get() = mapOf("id" to id, "implicitKey" to implicitKey)

        override fun create(): Node = Node(id, implicitKey, events)

        override fun update(node: Node) = Unit

        override fun equals(other: Any?): Boolean = this === other

        override fun hashCode(): Int = System.identityHashCode(this)

        class Node(
            private val id: String,
            private val implicitKey: ImplicitElementKey,
            private val events: MutableList<String>,
        ) : SwingModifier.ComponentNode<JPanel>() {
            override fun onAttach() {
                events += "$id attach"
                provideImplicitElement(implicitKey)
            }

            override fun onDetach() {
                events += "$id detach"
            }
        }
    }

    private class ImplicitChild(
        private val events: MutableList<String>,
    ) : SwingModifier.NodeElement<Component, ImplicitChild.Node>() {
        override val name: String get() = "recordImplicitChildLifecycle"
        override val targetType: Class<Component> get() = Component::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node(events)

        override fun update(node: Node) = Unit

        override fun equals(other: Any?): Boolean = this === other

        override fun hashCode(): Int = System.identityHashCode(this)

        class Node(
            private val events: MutableList<String>,
        ) : SwingModifier.ComponentNode<Component>() {
            override fun onAttach() {
                events += "attach"
            }

            override fun onDetach() {
                events += "detach"
            }
        }
    }

    private data class NameProvider(
        val value: String,
        val implicitKey: ImplicitElementKey,
    ) : SwingModifier.NodeElement<JPanel, NameProvider.Node>() {
        override val key: String get() = value
        override val targetType: Class<JPanel> get() = JPanel::class.java
        override val declaredValues: Map<String, Any?> get() = mapOf("value" to value, "implicitKey" to implicitKey)
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node(value, implicitKey)

        override fun update(node: Node) = Unit

        class Node(
            val value: String,
            private val implicitKey: ImplicitElementKey,
        ) : SwingModifier.ComponentNode<JPanel>(),
            TraversableNode {
            override val traverseKey: Any get() = NameProvider::class

            override fun onAttach() = provideImplicitElement(implicitKey)
        }
    }

    private data class NearestProviderName(
        val onCreate: (Node) -> Unit,
    ) : SwingModifier.NodeElement<Component, NearestProviderName.Node>() {
        override val targetType: Class<Component> get() = Component::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun needsNode(scope: NodeDemandScope): Boolean = scope.findNearestAncestor(NameProvider::class) != null

        override fun create(): Node = Node().also(onCreate)

        override fun update(node: Node) = node.writeName()

        class Node : SwingModifier.ComponentNode<Component>() {
            fun providers(): List<NameProvider.Node> = buildList {
                traverseAncestors(NameProvider::class) {
                    add(it as NameProvider.Node)
                    true
                }
            }

            fun writeName() {
                val provider = findNearestAncestor(NameProvider::class) as? NameProvider.Node
                declareProperties(listOf(ComponentProperty(ImplicitName, provider?.value)))
            }
        }
    }
}

private data class ImplicitProvider(
    val provided: ImplicitElementKey,
    val active: Boolean = true,
    val afterUpdate: () -> Unit = {},
) : SwingModifier.NodeElement<Component, ImplicitProvider.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("provided" to provided, "active" to active)

    override val targetType: Class<Component> get() = Component::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.publish(if (active) provided else null)
        afterUpdate()
    }

    class Node : SwingModifier.ComponentNode<Component>() {
        private var current: ImplicitElementKey? = null

        fun publish(key: ImplicitElementKey?) {
            current?.let {
                if (it !== key) {
                    withdrawImplicitElement(it)
                    withdrawImplicitElement(it)
                }
            }
            current = key
            if (key != null) {
                provideImplicitElement(key)
                provideImplicitElement(key)
            }
        }
    }
}

private class ImplicitLog {
    val labels = mutableListOf<ImplicitNode>()
    val labelOccurrences = mutableListOf<Int>()
}

private data class ImplicitDeclaration(
    val value: String,
    val log: ImplicitLog,
    val needed: Boolean = true,
    val winds: Boolean = false,
) : SwingModifier.NodeElement<Component, ImplicitNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("value" to value, "needed" to needed, "winds" to winds)

    override val targetType: Class<Component> get() = Component::class.java
    override val key: String get() = value
    override val heldProperties: Set<String> get() = emptySet()

    override fun needsNode(scope: NodeDemandScope): Boolean {
        if (scope.component is JLabel) log.labelOccurrences += scope.occurrence
        return needed
    }

    override fun create(): ImplicitNode = ImplicitNode(log, winds)

    override fun update(node: ImplicitNode) = node.write(value)
}

private class ImplicitNode(
    private val log: ImplicitLog,
    winds: Boolean,
) : SwingModifier.ComponentNode<Component>() {
    private var finished = !winds
    private val writes = mutableListOf<String>()
    override val isIdle: Boolean get() = finished
    val updates: Int get() = writes.size

    override fun onAttach() {
        if (component is JLabel) log.labels += this
    }

    fun write(value: String) {
        writes += value
        declareProperties(listOf(ComponentProperty(ImplicitName, value)))
    }

    fun finish() {
        finished = true
        idle()
    }
}

private val ImplicitName =
    ComponentPropertyDescriptor<Component, String?>("name", { it.name }) { component, value -> component.name = value }

private data class NameObserver(
    val read: () -> Int,
    val report: (String?) -> Unit,
) : SwingModifier.NodeElement<Component, NameObserver.Node>() {
    override val targetType: Class<Component> get() = Component::class.java
    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node(read, report)

    override fun update(node: Node) = Unit

    class Node(
        private val read: () -> Int,
        private val report: (String?) -> Unit,
    ) : SwingModifier.ComponentNode<Component>(),
        ObserverModifierNode {
        override fun onAttach() = observeReads { read() }

        override fun onObservedReadsChanged() {
            report(component.name)
        }
    }
}
