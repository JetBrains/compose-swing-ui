// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReusableComposeNode
import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.CreatedNodeHolder
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.MeasuredAnywhere
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.node.SwingApplier
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.SwingNodeUpdater
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.beans.PropertyChangeListener
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DelegatingNodeTest {
    @Test
    fun aDelegateResetsBeforeItsDelegatorWhenTheComponentIsReused() = runComposeSwingTest {
        val resets = mutableListOf<String>()
        val modifier = SwingModifier then LabelDelegatorElement(Writer(resets = resets), resets = resets)
        var item by mutableIntStateOf(0)
        setContent {
            ReusableContent(item) {
                ReusableComposeNode<SwingNodeHolder<JLabel>, SwingApplier>(
                    factory = { CreatedNodeHolder(JLabel()) },
                    update = { SwingNodeUpdater(this).applyModifier(modifier) },
                )
            }
        }

        item++
        awaitIdle()

        assertEquals(listOf("delegate", "delegator"), resets)
    }

    @Test
    fun aDelegateUndelegatedInItsDelegatorsDetachIsDetachedOnce() = runComposeSwingTest {
        val onChildDetach = mockk<() -> Unit>(relaxed = true)
        val delegator = DetachUndelegator(DetachCallbackElement(onChildDetach))
        var present by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = if (present) SwingModifier then delegator else SwingModifier,
            )
        }

        present = false
        awaitIdle()

        verify(exactly = 1) { onChildDetach() }
    }

    @Test
    fun plainAndNodeLayoutDeclarationsReachTheParentTogether() = runComposeSwingTest {
        val recordingLayout = InsetLayout()
        var amount by mutableIntStateOf(3)
        setContent {
            SwingNode(factory = { JPanel(recordingLayout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then
                            LabelDelegatorElement(
                                layout = listOf(MeasuredAnywhere, Inset(amount)),
                            ),
                )
            }
        }
        val initialElements = recordingLayout.declarations.single().elements
        val node = initialElements.filterIsInstance<InsetNode>().single()
        onNodeOfType<JLabel>().assertProperty(initialElements) { recordingLayout.elementsOf(this) }
        assertEquals(listOf(MeasuredAnywhere, node), initialElements)
        assertEquals(3, node.amount)

        amount = 5
        awaitIdle()

        assertEquals(listOf(MeasuredAnywhere, node), recordingLayout.declarations[1].elements)
        assertEquals(2, recordingLayout.declarations.size)
        assertEquals(5, node.amount)
    }

    @Test
    fun changingADelegateHandsTheListenerItsEqualLaterReader() = runComposeSwingTest {
        val laterElement = AdditiveLabelElement()
        val laterNode = laterElement.node
        var name by mutableStateOf<String?>("first")
        setContent {
            SwingNode(
                factory = { ListeningLabel() },
                modifier = SwingModifier.then(LabelDelegatorElement(name?.let { Writer(it) })).then(laterElement),
            )
        }
        val label = onNodeOfType<ListeningLabel>()
        label.assertProperty("first") { this.name }
        label.assertProperty(true, "The first handoff includes the later node at index 1.") {
            handoffs.single()[1] === laterNode
        }

        name = "second"
        awaitIdle()

        label.assertProperty("second") { this.name }
        label.assertProperty(2) { handoffs.size }
        label.assertProperty(true, "The second handoff keeps the original writer and the later node.") {
            handoffs[1] == listOf(handoffs.first().first(), laterNode)
        }

        name = null
        awaitIdle()

        label.assertProperty(3) { handoffs.size }
        label.assertProperty(listOf(laterNode)) { handoffs[2] }
        label.assertProperty(null) { this.name }
    }

    @Test
    fun anEarlierPropertyChangeRewritesTheDelegateWithoutUpdatingTheDelegator() = runComposeSwingTest {
        val updates = mutableListOf<String>()
        val element = LabelDelegatorElement(Writer(), onUpdate = { updates += "delegator" })
        var value by mutableIntStateOf(1)
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier.property(NameDeclarationA, "earlier $value").then(element),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("delegate") { name }

        value++
        awaitIdle()

        label.assertProperty("delegate") { name }
        assertEquals(listOf("delegator"), updates)
    }

    @Test
    fun aPropertyOnlyUpdateDoesNotReaskAStandingDelegatesDemand() = runComposeSwingTest {
        var failDemand = false
        val child =
            DemandCheckedChild {
                check(!failDemand) { "The standing delegate's demand was re-asked" }
            }
        var foreground by mutableStateOf(Color.RED)
        setContent {
            SwingNode(factory = ::JLabel, modifier = PropertyWriterWithChild(foreground, child))
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.RED) { this.foreground }

        failDemand = true
        foreground = Color.BLUE
        awaitIdle()

        label.assertProperty(Color.BLUE) { this.foreground }
    }

    @Test
    fun aPropertyOnlyUpdateDoesNotReaskAnEqualReplacementDelegatesDemand() = runComposeSwingTest {
        var failDemand = false
        val child =
            DemandCheckedChild {
                check(!failDemand) { "The equal delegate's demand was re-asked" }
            }
        var foreground by mutableStateOf(Color.RED)
        setContent {
            SwingNode(factory = ::JLabel, modifier = LabelDeclarationElement(listOf(child.copy()), foreground))
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.RED) { this.foreground }

        failDemand = true
        foreground = Color.BLUE
        awaitIdle()

        label.assertProperty(Color.BLUE) { this.foreground }
    }

    @Test
    fun aChangedDeclarationDoesNotReaskAnUnchangedSiblingDelegatesDemand() = runComposeSwingTest {
        var failDemand = false
        val child =
            DemandCheckedChild {
                check(!failDemand) { "The unchanged delegate's demand was re-asked" }
            }
        var name by mutableStateOf("first")
        setContent {
            SwingNode(factory = ::JLabel, modifier = LabelDeclarationElement(listOf(child, NameWriter(name))))
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("first") { this.name }

        failDemand = true
        name = "second"
        awaitIdle()

        label.assertProperty("second") { this.name }
    }

    @Test
    fun aDelegateSkippedAfterAnEarlierAttachFailureKeepsItsNodeRequirement() = runComposeSwingTest {
        val declarer = LabelDeclarationNode()
        val modifier = LabelDeclarationElement(emptyList(), node = declarer)
        var text by mutableStateOf("first")
        setContent { SwingNode(factory = ::JLabel, modifier = modifier, update = { set(text) { this.text = it } }) }
        val label = onNodeOfType<JLabel>().assertExists()
        val listener = PropertyChangeListener { }
        var failDemand = false
        val child =
            DemandCheckedChild(listener) {
                check(!failDemand) { "The skipped delegate's demand was re-asked" }
            }

        val dormantListener = PropertyChangeListener { }
        val dormant =
            DemandCheckedChild(dormantListener, needed = false) {
                check(!failDemand) { "The dormant delegate's demand was re-asked" }
            }
        val failure = assertFailsWith<IllegalStateException> { declarer.declare(listOf(FailingAttach, child, dormant)) }
        assertEquals("The earlier delegate failed to attach", failure.message)
        label.assertProperty(false) { listener in propertyChangeListeners }

        failDemand = true
        declarer.declare(listOf(child, dormant))
        text = "second"
        awaitIdle()

        label.assertProperty(true) { listener in propertyChangeListeners }
        label.assertProperty(false) { dormantListener in propertyChangeListeners }
        label.assertTextEquals("second")
    }

    @Test
    fun aChangedDelegateDoesNotOverrideAnEqualLaterDelegate() = runComposeSwingTest {
        var first by mutableStateOf("a")
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then TwoWriterDelegator(first, NameWriter("b")),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("b") { name }

        first = "a2"
        awaitIdle()

        label.assertProperty("b") { name }
    }

    @Test
    fun aChangedDelegateDoesNotOverrideALaterDelegateOmittedFromTheUpdate() = runComposeSwingTest {
        var first by mutableStateOf("a")
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then TwoWriterDelegator(first, NameWriter("b"), updateSecond = false),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("b") { name }

        first = "a2"
        awaitIdle()

        label.assertProperty("b") { name }
    }

    @Test
    fun aChangedDelegateReplaysAnEqualNestedDelegatorWithoutUpdatingIt() = runComposeSwingTest {
        val updates = mutableListOf<String>()
        val second = OnceWriter("b") { updates += "nested" }
        var first by mutableStateOf("a")
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then TwoWriterDelegator(first, second),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("b") { name }

        first = "a2"
        awaitIdle()

        label.assertProperty("b") { name }
        assertEquals(listOf("nested"), updates)
    }

    @Test
    fun aLocalRefreshThatRemovesADelegateHandsTheListenerTheNodesThatRemain() = runComposeSwingTest {
        var delegated by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalRefreshDelegated provides delegated) {
                SwingNode(
                    factory = { LocalRefreshListeningLabel() },
                    modifier = SwingModifier then LocalRefreshDelegatorElement,
                )
            }
        }
        val label = onNodeOfType<LocalRefreshListeningLabel>()
        label.assertProperty(1) { handoffs.last().size }

        delegated = false
        awaitIdle()

        label.assertProperty(emptyList<SwingModifier.Node>()) { handoffs.last() }
    }

    @Test
    fun aLocalRefreshReachesAListenerDelegateBehindAnEarlierLocalWriter() = runComposeSwingTest {
        var tag by mutableStateOf("a")
        val seen = mutableListOf<String>()
        setContent {
            CompositionLocalProvider(LocalRefreshTag provides tag) {
                SwingNode(
                    factory = { JLabel() },
                    modifier = SwingModifier then LocalTagWriter then LocalTagListenerDelegator(seen),
                )
            }
        }
        assertEquals("a", seen.last())

        tag = "b"
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("b") { name }
        assertEquals("b", seen.last())
    }

    @Test
    fun anIncompatibleDeclaredElementDetachesTheDepartedDelegatesBeforeItThrows() = runComposeSwingTest {
        val listener = PropertyChangeListener {}
        var declared by mutableStateOf<List<SwingModifier.NodeElement<*, *>>>(listOf(ListenerElement(listener)))
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then LabelDeclarationElement(declared))
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertTrue(listener in label.propertyChangeListeners)

        declared = listOf(ButtonOnlyElement())
        assertFailsWith<IllegalStateException> { awaitIdle() }

        assertFalse(listener in label.propertyChangeListeners)
    }

    @Test
    fun twoDeclaredElementsOfOneKeyShareOneNodeHoldingTheLastValue() = runComposeSwingTest {
        val created = mutableListOf<ValueNode>()
        val declared = listOf(ValueElement("first", created), ValueElement("last", created))
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then LabelDeclarationElement(declared))
        }

        assertEquals(1, created.size)
        onNodeOfType<JLabel>().assertProperty("last") { name }
    }

    @Test
    fun aDeclaredElementThatNeedsNoNodeCreatesNone() = runComposeSwingTest {
        val created = mutableListOf<ValueNode>()
        setContent {
            val element = ValueElement("unneeded", created, needed = false)
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then LabelDeclarationElement(listOf(element)),
            )
        }

        assertEquals(0, created.size)
        onNodeOfType<JLabel>().assertProperty(null) { name }
    }

    private data class LabelDeclarationElement(
        val elements: List<SwingModifier.NodeElement<*, *>>,
        val foreground: Color? = null,
        private val node: LabelDeclarationNode? = null,
    ) : SwingModifier.NodeElement<JLabel, LabelDeclarationNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "declarer"

        override fun create(): LabelDeclarationNode = node ?: LabelDeclarationNode()

        override fun update(node: LabelDeclarationNode) {
            node.declare(elements)
            foreground?.let(node::writeForeground)
        }
    }

    private class LabelDeclarationNode : DelegatingNode<JLabel>() {
        fun declare(elements: List<SwingModifier.NodeElement<*, *>>) = declareElements(elements)

        fun writeForeground(color: Color) {
            declareProperties(listOf(ComponentProperty(ComponentProperties.foreground, color)))
        }
    }

    private data class ListenerElement(
        val listener: PropertyChangeListener,
    ) : SwingModifier.NodeElement<JLabel, ListenerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "listenerElement"

        override fun create(): ListenerNode = ListenerNode(listener)

        override fun update(node: ListenerNode) = Unit
    }

    private class ListenerNode(
        private val listener: PropertyChangeListener,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() = component.addPropertyChangeListener(listener)

        override fun onDetach() = component.removePropertyChangeListener(listener)
    }

    private data class ButtonOnlyElement(
        val tag: String = "button",
    ) : SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
        override val targetType: Class<JButton> get() = JButton::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "buttonOnly"

        override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit
    }

    private data class ValueElement(
        val value: String,
        val created: MutableList<ValueNode>,
        val needed: Boolean = true,
    ) : SwingModifier.NodeElement<JLabel, ValueNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "valueElement"

        override fun needsNode(scope: NodeDemandScope): Boolean = needed

        override fun create(): ValueNode = ValueNode().also { created.add(it) }

        override fun update(node: ValueNode) {
            node.component.name = value
        }
    }

    private class ValueNode : SwingModifier.ComponentNode<JLabel>() {
        private var original: String? = null

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }
    }

    private data class PropertyWriterWithChild(
        val foreground: Color,
        val child: DemandCheckedChild,
    ) : SwingModifier.NodeElement<JLabel, PropertyWriterWithChild.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val declaredValues: Map<String, Any?> get() = mapOf("foreground" to foreground, "child" to child)

        override fun create(): Node = Node(child)

        override fun update(node: Node) = node.write(foreground)

        class Node(
            private val child: DemandCheckedChild,
        ) : DelegatingNode<JLabel>() {
            override fun onAttach() = declareElements(listOf(child))

            fun write(foreground: Color) {
                declareProperties(listOf(ComponentProperty(ComponentProperties.foreground, foreground)))
            }
        }
    }

    private data class DemandCheckedChild(
        val listener: PropertyChangeListener? = null,
        val needed: Boolean = true,
        val checkDemand: () -> Unit,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val repeats: Boolean get() = true
        override val declaredValues: Map<String, Any?> get() =
            mapOf(
                "listener" to listener,
                "needed" to needed,
                "checkDemand" to checkDemand,
            )

        override fun needsNode(scope: NodeDemandScope): Boolean {
            checkDemand()
            return needed
        }

        override fun create(): SwingModifier.ComponentNode<JLabel> =
            listener?.let(::ListenerNode) ?: SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }

    private data object FailingAttach : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): SwingModifier.ComponentNode<JLabel> = object : SwingModifier.ComponentNode<JLabel>() {
            override fun onAttach(): Unit = error("The earlier delegate failed to attach")
        }

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }

    private class DetachCallbackElement(
        onDetach: () -> Unit,
    ) : SwingModifier.NodeElement<JLabel, DetachCallbackNode>() {
        private val node = DetachCallbackNode(onDetach)
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val additive: Boolean get() = true
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "child"

        override fun create(): DetachCallbackNode = node

        override fun update(node: DetachCallbackNode) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    private class DetachCallbackNode(
        private val detached: () -> Unit,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onDetach() = detached()
    }

    private data class DetachUndelegator(
        val child: DetachCallbackElement,
    ) : SwingModifier.NodeElement<JLabel, DetachUndelegatorNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "delegator"

        override fun create(): DetachUndelegatorNode = DetachUndelegatorNode(child)

        override fun update(node: DetachUndelegatorNode) = node.ensureDelegated()
    }

    private class DetachUndelegatorNode(
        private val child: DetachCallbackElement,
    ) : DelegatingNode<JLabel>() {
        private var delegated: SwingModifier.Node? = null

        fun ensureDelegated() {
            if (delegated == null) delegated = delegate(child)
        }

        override fun onDetach() {
            delegated?.let { undelegate(it) }
            delegated = null
        }
    }

    private data class TwoWriterDelegator<N : SwingModifier.ComponentNode<JLabel>>(
        val first: String,
        val second: SwingModifier.NodeElement<JLabel, N>,
        val updateSecond: Boolean = true,
    ) : SwingModifier.NodeElement<JLabel, TwoWriterDelegatorNode<N>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "delegator"

        override fun create(): TwoWriterDelegatorNode<N> = TwoWriterDelegatorNode()

        override fun update(node: TwoWriterDelegatorNode<N>) {
            node.write(first, second, updateSecond)
        }
    }

    private class TwoWriterDelegatorNode<N : SwingModifier.ComponentNode<JLabel>> : DelegatingNode<JLabel>() {
        private var firstNode: NameWriterNode? = null
        private var secondNode: N? = null

        fun write(
            first: String,
            second: SwingModifier.NodeElement<JLabel, N>,
            updateSecond: Boolean,
        ) {
            val earlier = firstNode
            val later = secondNode
            if (earlier == null || later == null) {
                firstNode = delegate(NameWriter(first))
                secondNode = delegate(second)
            } else {
                updateDelegate(earlier, NameWriter(first))
                if (updateSecond) updateDelegate(later, second)
            }
        }
    }

    private data class OnceWriter(
        val value: String,
        val onUpdate: () -> Unit,
    ) : SwingModifier.NodeElement<JLabel, OnceWriterNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "onceWriter"

        override fun create(): OnceWriterNode = OnceWriterNode()

        override fun update(node: OnceWriterNode) {
            onUpdate()
            node.install(value)
        }
    }

    private class OnceWriterNode : DelegatingNode<JLabel>() {
        private var writer: NameWriterNode? = null

        fun install(value: String) {
            if (writer == null) writer = delegate(NameWriter(value))
        }
    }

    private data class NameWriter(
        val value: String,
    ) : SwingModifier.NodeElement<JLabel, NameWriterNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "name"
        override val additive: Boolean get() = true

        override fun create(): NameWriterNode = NameWriterNode()

        override fun update(node: NameWriterNode) {
            node.component.name = value
        }
    }

    private class NameWriterNode : SwingModifier.ComponentNode<JLabel>() {
        private var original: String? = null

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }
    }

    private class LocalRefreshListeningLabel :
        JLabel(),
        DeclaredNodesListener {
        val handoffs = mutableListOf<List<SwingModifier.Node>>()

        override fun onDeclaredNodesChanged(
            componentNode: SwingComponentNode<*>,
            nodes: List<SwingModifier.Node>,
        ) {
            handoffs += nodes
        }
    }

    private data object LocalRefreshAdditiveElement :
        SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val additive: Boolean get() = true
        override val name: String get() = "additive"

        override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
    }

    private class LocalRefreshDelegatorNode :
        DelegatingNode<JLabel>(),
        CompositionLocalConsumerModifierNode {
        private var delegate: SwingModifier.Node? = null

        fun sync() {
            val wanted = currentValueOf(LocalRefreshDelegated)
            val current = delegate
            if (wanted && current == null) {
                delegate = delegate(LocalRefreshAdditiveElement)
            } else if (!wanted && current != null) {
                undelegate(current)
                delegate = null
            }
        }
    }

    private data object LocalRefreshDelegatorElement : SwingModifier.NodeElement<JLabel, LocalRefreshDelegatorNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "localDelegator"

        override fun create(): LocalRefreshDelegatorNode = LocalRefreshDelegatorNode()

        override fun update(node: LocalRefreshDelegatorNode) = node.sync()
    }

    private data object LocalTagWriter : SwingModifier.NodeElement<JLabel, LocalTagWriterNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = setOf("name")
        override val name: String get() = "localTagWriter"

        override fun create(): LocalTagWriterNode = LocalTagWriterNode()

        override fun update(node: LocalTagWriterNode) {
            node.component.name = node.currentValueOf(LocalRefreshTag)
        }
    }

    private class LocalTagWriterNode :
        SwingModifier.ComponentNode<JLabel>(),
        CompositionLocalConsumerModifierNode {
        private var original: String? = null

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }
    }

    private data class LocalTagListenerDelegator(
        val seen: MutableList<String>,
    ) : SwingModifier.NodeElement<JLabel, LocalTagListenerDelegatorNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "localTagListenerDelegator"

        override fun create(): LocalTagListenerDelegatorNode = LocalTagListenerDelegatorNode()

        override fun update(node: LocalTagListenerDelegatorNode) = node.install(seen)
    }

    private class LocalTagListenerDelegatorNode : DelegatingNode<JLabel>() {
        private var installed = false

        fun install(seen: MutableList<String>) {
            if (installed) return
            installed = true
            delegate(ToolTipWriter)
            delegate(LocalTagListener(seen))
        }
    }

    private data object ToolTipWriter : SwingModifier.NodeElement<JLabel, ToolTipWriterNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = setOf("toolTipText")
        override val additive: Boolean get() = true
        override val name: String get() = "toolTipWriter"

        override fun create(): ToolTipWriterNode = ToolTipWriterNode()

        override fun update(node: ToolTipWriterNode) {
            node.component.toolTipText = "tip"
        }
    }

    private class ToolTipWriterNode : SwingModifier.ComponentNode<JLabel>() {
        private var original: String? = null

        override fun onAttach() {
            original = component.toolTipText
        }

        override fun onDetach() {
            component.toolTipText = original
        }
    }

    private data class LocalTagListener(
        val seen: MutableList<String>,
    ) : SwingModifier.NodeElement<JLabel, LocalTagListenerNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val additive: Boolean get() = true
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "localTagListener"

        override fun create(): LocalTagListenerNode = LocalTagListenerNode()

        override fun update(node: LocalTagListenerNode) {
            seen += node.currentValueOf(LocalRefreshTag)
        }
    }

    private class LocalTagListenerNode :
        SwingModifier.ComponentNode<JLabel>(),
        CompositionLocalConsumerModifierNode

    private data class LabelDelegatorElement(
        val writer: Writer? = null,
        val layout: List<ParentLayoutElement> = emptyList(),
        val resets: MutableList<String>? = null,
        val onUpdate: () -> Unit = {},
    ) : SwingModifier.NodeElement<JLabel, LabelDelegatorNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val name: String get() = "delegator"

        override fun create(): LabelDelegatorNode = LabelDelegatorNode(resets)

        override fun update(node: LabelDelegatorNode) {
            onUpdate()
            node.write(writer)
            node.layout(layout)
        }
    }

    private class LabelDelegatorNode(
        private val resets: MutableList<String>?,
    ) : DelegatingNode<JLabel>() {
        private var writer: WriterNode? = null

        fun write(element: Writer?) {
            val current = writer
            when {
                current == null && element != null -> {
                    writer = delegate(element)
                }

                current != null && element != null -> {
                    updateDelegate(current, element)
                }

                current != null -> {
                    undelegate(current)
                    writer = null
                }
            }
        }

        override fun onReset() {
            resets?.add("delegator")
        }

        fun layout(elements: List<ParentLayoutElement>) {
            declareLayoutElements(elements)
        }
    }

    private data class Writer(
        val value: String = "delegate",
        private val resets: MutableList<String>? = null,
    ) : SwingModifier.NodeElement<JLabel, WriterNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = NameDeclarationA.name
        override val additive: Boolean get() = true

        override fun create(): WriterNode = WriterNode(resets)

        override fun update(node: WriterNode) {
            node.component.name = value
        }
    }

    private class WriterNode(
        private val resets: MutableList<String>?,
    ) : SwingModifier.ComponentNode<JLabel>() {
        private var original: String? = null

        override val shouldAutoInvalidate: Boolean get() = true

        override fun onAttach() {
            original = component.name
        }

        override fun onDetach() {
            component.name = original
        }

        override fun onReset() {
            resets?.add("delegate")
        }
    }

    private class ListeningLabel :
        JLabel(),
        DeclaredNodesListener {
        val handoffs = mutableListOf<List<SwingModifier.Node>>()

        override fun onDeclaredNodesChanged(
            componentNode: SwingComponentNode<*>,
            nodes: List<SwingModifier.Node>,
        ) {
            handoffs += nodes
        }
    }

    private class AdditiveLabelElement : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        val node = SwingModifier.ComponentNode<JLabel>()
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val additive: Boolean get() = true
        override val heldProperties: Set<String> get() = emptySet()
        override val declaredValues: Map<String, Any?> get() = emptyMap()
        override val name: String get() = "reader"

        override fun create(): SwingModifier.ComponentNode<JLabel> = node

        override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit

        override fun equals(other: Any?): Boolean = other === this

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    private companion object {
        val LocalRefreshDelegated = compositionLocalOf { true }
        val LocalRefreshTag = compositionLocalOf { "" }
    }
}
