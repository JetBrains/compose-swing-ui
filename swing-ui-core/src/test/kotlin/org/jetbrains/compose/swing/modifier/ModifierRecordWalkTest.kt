// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.modifier.layout.layoutConstraint
import org.jetbrains.compose.swing.modifier.listener.CallbackRegistration
import org.jetbrains.compose.swing.modifier.listener.ListenerRegistration
import org.jetbrains.compose.swing.modifier.listener.listener
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.node.RecordingLayoutNodeElement
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestMeasurementParentProtocol
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.event.MouseAdapter
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ModifierRecordWalkTest {
    @Test
    fun layoutNodesOfDifferentClassesKeepTheirIdentityWhenReordered() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val calls = mutableListOf<String>()
        val alpha = Layout("alpha")
        val beta = RecordingLayoutNodeElement("beta", calls)
        var reordered by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                Label("child", modifier = if (reordered) beta then alpha else alpha then beta)
            }
        }
        val initial = manager.declarations.last().elements
        assertEquals(2, initial.size)
        calls.clear()

        reordered = true
        awaitIdle()

        assertEquals(initial.reversed(), manager.declarations.last().elements)
        assertEquals(emptyList(), calls)
    }

    @Test
    fun departedLayoutNodeStaysGoneWhenItsReplacementFailsToAttach() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val departing = Layout("departing")
        val failing = RecordingLayoutNodeElement("failing", mutableListOf()) { error("attach failed") }
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                Label("child", modifier = if (replace) failing else departing)
            }
        }
        val previous = departing.created.single()

        replace = true
        assertEquals("attach failed", assertFailsWith<IllegalStateException> { awaitIdle() }.message)

        assertEquals(1, previous.detaches)
        assertEquals(emptyList(), manager.declarations.last().elements)
    }

    @Test
    fun becomingAWriterReplaysTheEqualAdditiveWriterThatFollows() = runComposeSwingTest {
        val writes = mutableListOf<String>()
        var name by mutableStateOf<String?>(null)
        setContent {
            Label("child", modifier = NameWriter(name, writes) then NameWriter("last", writes))
        }
        val child = onNodeOfType<JLabel>()
        child.assertProperty("last") { this.name }
        writes.clear()

        name = "first"
        awaitIdle()

        child.assertProperty("last") { this.name }
        assertEquals(listOf("first", "last"), writes)
        writes.clear()

        name = null
        awaitIdle()

        assertEquals(listOf("last"), writes)
    }

    @Test
    fun departingWriterReplaysLaterWritersWithDisjointProperties() = runComposeSwingTest {
        val writes = mutableListOf<String>()
        var includeOpaque by mutableStateOf(true)
        setContent {
            val prefix = if (includeOpaque) SwingModifier.property(Opaque, true) else SwingModifier
            Label("child", modifier = prefix then NameWriter("last", writes))
        }
        val child = onNodeOfType<JLabel>()
        child.assertProperty(true) { isOpaque }
        writes.clear()

        includeOpaque = false
        awaitIdle()

        assertEquals(listOf("last"), writes)
    }

    @Test
    fun aReplayedStyleAddsItsHeldPropertiesAndOverwritesToTheSharedFootprint() = runComposeSwingTest {
        var generation = 0
        val opaqueWrites = mutableListOf<Boolean>()
        val namePrefix = staticCompositionLocalOf { "styled" }
        val styledName = stylePropertyOf(NameProperty)
        val styledForeground = stylePropertyOf(::ForegroundWriter)
        val modifier =
            NameWriter("modifier", mutableListOf(), rewriteOn = listOf("enabled"))
                .styleable {
                    styledName.provide("${namePrefix.currentValue}: $generation")
                    styledForeground.provide(Color.RED)
                }.property(ForegroundProperty, Color.BLUE)
                .property(Opaque, true)
        setContent {
            SwingNode(
                factory = {
                    object : JLabel() {
                        override fun setOpaque(isOpaque: Boolean) {
                            opaqueWrites += isOpaque
                            super.setOpaque(isOpaque)
                        }
                    }
                },
                modifier = modifier,
            )
        }
        val child = onNodeOfType<JLabel>()
        child.assertProperty("styled: 0") { name }
        child.assertProperty(Color.BLUE) { foreground }
        child.assertProperty(true) { isOpaque }
        opaqueWrites.clear()

        generation = 1
        child.fetch().isEnabled = false
        awaitIdle()

        child.assertProperty("styled: 1") { name }
        child.assertProperty(Color.BLUE) { foreground }
        child.assertProperty(true) { isOpaque }
        assertEquals(listOf(false, true), opaqueWrites)
    }

    @Test
    fun incompatibleTargetPreventsAnyNodeCreation() = runComposeSwingTest {
        val calls = mutableListOf<String>()
        val first = Probe(onCreate = { calls += "create" }, onUpdate = { calls += "update" })
        assertFailsWith<IllegalStateException> {
            setContent {
                Label("child", modifier = first then WrongTarget)
            }
        }

        assertEquals(emptyList(), calls)
    }

    @Test
    fun createFailureLeavesAnEarlierStandingDeclarationUnchanged() = runComposeSwingTest {
        var fail by mutableStateOf(false)
        val updates = mutableListOf<List<String>>()
        val replaced = Additive("replaced")
        setContent {
            val prefix = Additive(if (fail) "changed" else "kept", visits = updates)
            Label("child", modifier = prefix then (if (fail) CreateFailing else replaced))
        }
        updates.clear()

        fail = true
        assertEquals("create failed", assertFailsWith<IllegalStateException> { awaitIdle() }.message)

        assertEquals(emptyList(), updates)
    }

    @Test
    fun enteringNodeVisitsLaterAdditiveAndLayoutNodesButNoKeyedNodeFromOnAttach() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val kept = Layout("kept")
        val later = Layout("later")
        val keyed = ResetElement("keyed", additive = false, mutableListOf())
        val visited = mutableListOf<SwingModifier.Node>()
        val entering =
            RecordingLayoutNodeElement("entering", mutableListOf()) { node ->
                node.visitDeclaredNodes { visited += it }
            }
        var entered by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                val modifier = if (entered) kept then entering then later then keyed else kept
                SwingNode(factory = { JLabel("child") }, modifier = modifier)
            }
        }

        entered = true
        awaitIdle()

        assertEquals(3, visited.size)
        assertSame(kept.created.single(), visited.first())
        assertSame(later.created.single(), visited.last())
        assertTrue(visited.none { it === keyed.created.single() }, "a keyed node is not visited")
    }

    @Test
    fun laterUpdateSeesTheEarlierLayoutWritePublishedToTheParent() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val received = mutableListOf<Pair<Int, String>>()
        val observe: (Component) -> Unit = { child ->
            val constraint = manager.elementsOf(child).filterIsInstance<LabelLayoutNode>().singleOrNull()
            if (constraint != null) received += manager.declarations.size to constraint.label
        }
        var revision by mutableIntStateOf(0)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                Label("child", modifier = Layout("size $revision") then Probe(revision, onUpdate = observe))
            }
        }
        val before = manager.declarations.size

        revision++
        awaitIdle()

        assertEquals(listOf((before + 1) to "size 1"), received)
    }

    @Test
    fun componentOnlyFailureDoesNotRepublishUnchangedLayout() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val layout = Layout("steady")
        val failing = Probe(onUpdate = { error("update failed") })
        var fail by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                Label("child", modifier = if (fail) layout then failing else layout)
            }
        }
        val before = manager.declarations.toList()

        fail = true
        assertEquals("update failed", assertFailsWith<IllegalStateException> { awaitIdle() }.message)

        assertEquals(before, manager.declarations)
    }

    @Test
    fun reorderingKeyedPropertiesDoesNotPublishAnEqualListener() = runComposeSwingTest {
        val listener = Additive("listener")
        val name = SwingModifier.name("named")
        val opaque = SwingModifier.property(Opaque, true)
        var reordered by mutableStateOf(false)
        setContent {
            val properties = if (reordered) opaque then name else name then opaque
            SwingNode(factory = { ListeningPanel() }, modifier = properties then listener)
        }
        val panel = onNodeOfType<ListeningPanel>()
        panel.assertProperty(listOf(listOf("listener"))) { received.toList() }

        reordered = true
        awaitIdle()

        panel.assertProperty(listOf(listOf("listener"))) { received.toList() }
    }

    @Test
    fun movingAnEqualListenerAcrossALayoutNodeDoesNotRepublishLayout() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val layout = Layout("steady")
        val listener = SwingModifier.mouseListener(object : MouseAdapter() {})
        var moved by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                Label("child", modifier = if (moved) listener then layout else layout then listener)
            }
        }
        val before = manager.declarations.toList()
        assertEquals(listOf(layout.created.single()), before.last().elements)

        moved = true
        awaitIdle()

        assertEquals(before, manager.declarations)
    }

    @Test
    fun replacingALiveCallbackDoesNotReadCallbackIdentityDuringApply() = runComposeSwingTest {
        val enabledEvent = "enabled"
        val calls = mutableListOf<Int>()
        val identityReads = mutableListOf<Int>()
        val registration =
            CallbackRegistration.byCallbackIdentity(
                adapter = { callback -> PropertyChangeListener { callback.report { payload -> payload.dispatch() } } },
                registration =
                    ListenerRegistration<JLabel, PropertyChangeListener>(
                        enabledEvent,
                        { label, listener -> label.addPropertyChangeListener(enabledEvent, listener) },
                        { label, listener -> label.removePropertyChangeListener(enabledEvent, listener) },
                    ),
                CallbackPayload::callback,
            )
        var revision by mutableIntStateOf(0)
        setContent {
            val current = revision
            val payload = CallbackPayload({ calls += current }) { identityReads += current }
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier.listener(JLabel::class, payload, registration),
                update = { set(current) { applying -> identityReads.removeAll { it <= applying } } },
            )
        }
        val child = onNodeOfType<JLabel>().fetch()
        val listener = child.getPropertyChangeListeners(enabledEvent).single()
        child.isEnabled = false
        assertEquals(listOf(0), calls)

        revision++
        awaitIdle()

        assertEquals(emptyList(), identityReads)
        assertSame(listener, child.getPropertyChangeListeners(enabledEvent).single())
        child.isEnabled = true
        assertEquals(listOf(0, 1), calls)
    }

    @Test
    fun reuseResetsKeyedAndAdditiveNodesInTheirSharedDeclarationOrder() = runComposeSwingTest {
        val calls = mutableListOf<String>()
        val modifier = ResetElement("additive", true, calls) then ResetElement("keyed", false, calls)
        var active by mutableStateOf(true)
        setContent {
            ReusableContentHost(active = active) {
                Label("child", modifier = modifier)
            }
        }

        active = false
        awaitIdle()

        assertEquals(listOf("reset additive", "reset keyed", "detach keyed", "detach additive"), calls)
    }

    @Test
    fun incompatibleStyleTargetDetachesTheListenerAndPreservesTheMountedConstraint() = runComposeSwingTest {
        val listener = object : MouseAdapter() {}
        val listening = SwingModifier.mouseListener(listener).layoutConstraint(BorderLayout.NORTH)
        val styled = SwingModifier.styleable(SwingStyle)
        val layout = BorderLayout()
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(factory = ::AwtOnlyComponent, modifier = if (replace) styled else listening)
            }
        }
        val canvas = checkNotNull(layout.getLayoutComponent(BorderLayout.NORTH))
        onNodeOfType<AwtOnlyComponent>().assertProperty(true) { this === canvas }
        assertTrue(listener in canvas.mouseListeners)

        replace = true
        assertFailsWith<IllegalArgumentException> { awaitIdle() }

        assertFalse(listener in canvas.mouseListeners)
        assertSame(canvas, layout.getLayoutComponent(BorderLayout.NORTH))
    }

    @Test
    fun departingLayoutCallbacksVisitBothLayoutNodesInDeclarationOrder() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val visits = mutableListOf<Pair<String, List<SwingModifier.Node>>>()
        val first = DetachVisitor("first", visits)
        val second = DetachVisitor("second", visits)
        var remove by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                Label("child", modifier = if (remove) SwingModifier else first then second)
            }
        }
        val declared: List<SwingModifier.Node> =
            manager.declarations
                .last()
                .elements
                .filterIsInstance<ParentLayoutNode>()
        assertEquals(2, declared.size)

        remove = true
        awaitIdle()

        assertEquals(listOf("second" to declared, "first" to declared), visits)
    }

    @Test
    fun adjacentInPlaceLayoutUpdatesPublishTogetherAtTheEndOfThePass() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        var revision by mutableIntStateOf(0)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                Label("child", modifier = Layout("first $revision") then Layout("second $revision"))
            }
        }
        val before = manager.declarations.size

        revision++
        awaitIdle()

        val publication = manager.declarations.drop(before).single()
        assertEquals(
            listOf("first 1", "second 1"),
            publication.elements.filterIsInstance<LabelLayoutNode>().map { it.label },
        )
    }

    @Test
    fun anEqualComponentRecordLeavesLayoutPendingInAFullDiff() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val separator = Probe(onUpdate = {})
        val publications = mutableListOf<Int>()
        val observe: (Component) -> Unit = { publications += manager.declarations.size }
        var revision by mutableIntStateOf(0)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                val layouts =
                    Layout("first $revision")
                        .then(Layout("second $revision"))
                        .then(separator)
                        .then(Layout("third $revision"))
                Label("child", modifier = layouts.then(Probe(revision, onUpdate = observe)).name("child $revision"))
            }
        }
        val before = manager.declarations.size
        publications.clear()

        revision++
        awaitIdle()

        assertEquals(listOf(before + 1), publications)
        assertEquals(before + 1, manager.declarations.size)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aNewComponentNodeReadsThePrecedingLayoutWriteInOnAttach(autoInvalidates: Boolean) = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val observed = mutableListOf<Pair<Int, String>>()
        val reader =
            Probe(
                onUpdate = {},
                onAttach = { component ->
                    val layout = manager.elementsOf(component).filterIsInstance<LabelLayoutNode>().single()
                    observed += manager.declarations.size to layout.label
                },
            )
        var changed by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                val layout = Layout(if (changed) "3" else "1", autoInvalidates = autoInvalidates)
                Label("child", modifier = if (changed) layout then reader else layout)
            }
        }
        awaitIdle()
        val before = manager.declarations.size

        changed = true
        awaitIdle()

        assertEquals(listOf((before + 1) to "3"), observed)
        assertEquals(before + 1, manager.declarations.size)
    }

    @Test
    fun movedEqualLayoutNodesReachTheParentBeforeTheNextComponentUpdate() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val first = Layout("first")
        val second = RecordingLayoutNodeElement("second", mutableListOf())
        val observed = mutableListOf<List<ParentLayoutNode>>()
        val observe: (Component) -> Unit = { child ->
            observed += manager.elementsOf(child).filterIsInstance<ParentLayoutNode>()
        }
        var moved by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                val layout = if (moved) second then first else first then second
                Label("child", modifier = layout then Probe(if (moved) 1 else 0, onUpdate = observe))
            }
        }
        val initial =
            manager.declarations
                .last()
                .elements
                .filterIsInstance<ParentLayoutNode>()
        assertEquals(2, initial.size)
        observed.clear()

        moved = true
        awaitIdle()

        assertEquals(listOf(initial.reversed()), observed)
    }

    @Test
    fun failedReplacementHandsOnlyStandingNodesToTheDeclaredNodesListener() = runComposeSwingTest {
        val kept = Additive("kept")
        val departing = Additive("departing")
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = ::ListeningPanel,
                modifier = kept then (if (replace) CreateFailing else departing),
            )
        }
        val panel = onNodeOfType<ListeningPanel>().fetch()
        assertEquals(listOf(listOf("kept", "departing")), panel.received)

        replace = true
        assertEquals("create failed", assertFailsWith<IllegalStateException> { awaitIdle() }.message)

        assertFalse(departing.created.single().isAttached)
        assertEquals(listOf(listOf("kept", "departing"), listOf("kept")), panel.received)
    }

    @Test
    fun anEqualRecreatedElementKeepsItsNodeWithoutUpdatingWhenTheNextElementChanges() = runComposeSwingTest {
        val created = mutableListOf<SwingModifier.Node>()
        val updates = mutableListOf<String>()
        val onEqualCreate: (SwingModifier.Node) -> Unit = { created += it }
        val onEqualUpdate: (Component) -> Unit = { updates += "equal" }
        var revision by mutableIntStateOf(0)
        val equalElements = mutableListOf<Probe>()
        setContent {
            val current = revision
            val equal = Probe(onCreate = onEqualCreate, onUpdate = onEqualUpdate)
            equalElements += equal
            val changed = Probe(current, onUpdate = { updates += "revision $current" })
            SwingNode(factory = ::JLabel, modifier = equal then changed)
        }
        assertEquals(listOf("equal", "revision 0"), updates)
        val initialNode = created.single()
        updates.clear()

        revision++
        awaitIdle()

        assertNotSame(equalElements.first(), equalElements.last())
        val attached = buildList { initialNode.visitDeclaredNodes { add(it) } }
        assertSame(initialNode, attached.first())
        assertEquals(listOf("revision 1"), updates)
    }

    @Test
    fun departingNodesVisitTheAttachedChainInDeclarationOrder() = runComposeSwingTest {
        val manager = RecordingMeasurementLayout()
        val visits = mutableListOf<Pair<String, List<SwingModifier.Node>>>()
        val first = DetachVisitor("first", visits)
        val second = DetachVisitor("second", visits)
        val additive = Additive("additive")
        val standing = ResetElement("keyed", additive = false, mutableListOf())
        var remove by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(manager) }) {
                val modifier = if (remove) standing then additive else standing then first then additive then second
                SwingNode(factory = { JLabel("child") }, modifier = modifier)
            }
        }
        val (firstLayout, secondLayout) =
            manager.declarations
                .last()
                .elements
                .filterIsInstance<ParentLayoutNode>()
        val declared = listOf(firstLayout, additive.created.single(), secondLayout)

        remove = true
        awaitIdle()

        assertEquals(listOf("second" to declared, "first" to declared), visits)
    }
}

private val NameProperty =
    ComponentPropertyDescriptor<JLabel, String?>(
        name = "name",
        read = { it.name },
        write = { label, value -> label.name = value },
    )

private val ForegroundProperty =
    ComponentPropertyDescriptor<JLabel, Color?>(
        name = "foreground",
        read = { if (it.isForegroundSet) it.foreground else null },
        write = { label, value -> label.foreground = value },
    )

private data class ForegroundWriter(
    private val color: Color,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val name: String get() = ForegroundProperty.name

    override val declaredValues get() = mapOf("color" to color)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(ForegroundProperty, Opaque)

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        node.component.foreground = color
        node.component.isOpaque = false
    }
}

private class CallbackPayload(
    private val handler: () -> Unit,
    private val onIdentityRead: () -> Unit,
) {
    val callback: () -> Unit
        get() {
            onIdentityRead()
            return handler
        }

    fun dispatch() = handler()
}

private val Opaque =
    ComponentPropertyDescriptor<JComponent, Boolean>(
        name = "opaque",
        read = { it.isOpaque },
        write = { component, value -> component.isOpaque = value },
    )

private data class NameWriter(
    private val value: String?,
    private val writes: MutableList<String>,
    override val rewriteOn: List<String> = emptyList(),
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val name: String get() = "name"

    override val declaredValues get() = mapOf("name" to value)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val additive: Boolean get() = true

    override val heldProperties: Set<String> get() = if (value == null) emptySet() else setOf(name)

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>>
        get() = if (value == null) emptyList() else listOf(NameProperty)

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        value?.let {
            node.component.name = it
            writes += it
        }
    }
}

private data object CreateFailing : SwingModifier.NodeElement<Component, LabelNode>() {
    override val name: String get() = "createFailing"

    override val declaredValues get() = emptyMap<String, Nothing>()

    override val targetType: Class<Component> get() = Component::class.java

    override val additive: Boolean get() = true

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): LabelNode = error("create failed")

    override fun update(node: LabelNode) = Unit
}

/** A lightweight AWT component, which no Swing style can target. */
private class AwtOnlyComponent : Component()

private data class Probe(
    private val revision: Int = 0,
    private val onCreate: (SwingModifier.Node) -> Unit = {},
    private val onUpdate: (Component) -> Unit,
    private val onAttach: (Component) -> Unit = {},
) : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val name: String get() = "probe"

    override val declaredValues get() = mapOf("revision" to revision, "onCreate" to onCreate, "onUpdate" to onUpdate)

    override val targetType: Class<Component> get() = Component::class.java

    override val additive: Boolean get() = true

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): SwingModifier.ComponentNode<Component> = object : SwingModifier.ComponentNode<Component>() {
        override fun onAttach() = this@Probe.onAttach(component)
    }.also(onCreate)

    override fun update(node: SwingModifier.ComponentNode<Component>) = onUpdate(node.component)
}

private data class DetachVisitor(
    private val label: String,
    private val visits: MutableList<Pair<String, List<SwingModifier.Node>>>,
) : ParentLayoutNodeElement<DetachVisitor.Node>() {
    override val declaredValues get() = mapOf("label" to label)

    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override val additive: Boolean get() = true

    override fun create(): Node = Node(label, visits)

    override fun update(node: Node) = Unit

    class Node(
        private val label: String,
        private val visits: MutableList<Pair<String, List<SwingModifier.Node>>>,
    ) : ParentLayoutNode() {
        override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

        override fun onDetach() {
            val declared = buildList { visitDeclaredNodes { add(it) } }
            visits += label to declared
        }
    }
}

private data object WrongTarget : SwingModifier.NodeElement<JTextField, SwingModifier.ComponentNode<JTextField>>() {
    override val name: String get() = "wrongTarget"

    override val declaredValues get() = emptyMap<String, Nothing>()

    override val targetType: Class<JTextField> get() = JTextField::class.java

    override fun create(): SwingModifier.ComponentNode<JTextField> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JTextField>) = Unit
}

private data class ResetElement(
    override val name: String,
    override val additive: Boolean,
    private val calls: MutableList<String>,
) : SwingModifier.NodeElement<JLabel, ResetElement.Node>() {
    val created = mutableListOf<Node>()
    override val declaredValues get() = mapOf("name" to name, "additive" to additive)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): Node = Node(name, calls).also { created += it }

    override fun update(node: Node) = Unit

    class Node(
        private val id: String,
        private val calls: MutableList<String>,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onReset() {
            calls += "reset $id"
        }

        override fun onDetach() {
            calls += "detach $id"
        }
    }
}
