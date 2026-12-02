// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.MeasuringParent
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.invalidateBelow
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.beans.PropertyChangeListener
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Layout declarations made directly in a modifier chain or by a delegating node. */
class DeclaredElementsChainTest {
    @Test
    fun refusedUpdateThatReplaysAWriterStillDeliversTheRetainedInsets() = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        var refuse by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then
                            DeclaringElement(
                                trace,
                                if (refuse) {
                                    listOf(
                                        layoutOf(Inset(7, "b")),
                                        delegates(
                                            Tracked("text", trace, writesText = "text", additive = false, key = "text"),
                                            ButtonOnly,
                                        ),
                                    )
                                } else {
                                    listOf(
                                        layoutOf(Inset(3, "a"), Inset(7, "b")),
                                        delegates(
                                            Tracked("name", trace, writesName = "name", additive = false, key = "name"),
                                            Tracked("text", trace, writesText = "text", additive = false, key = "text"),
                                        ),
                                    )
                                },
                            ) then Inset(5, "a"),
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        val component = label.fetch()
        assertEquals(listOf(7, 5), amountsOf(layout, component))
        label.assertProperty("name") { name }

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals(listOf(7, 5), amountsOf(layout, component))
        label.assertProperty(null) { name }
        label.assertTextEquals("text")
    }

    @Test
    fun refusedUpdateReportsTheTargetErrorEvenWhenARestoreThrows() = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        var refuseRestore = false
        val descriptor =
            ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }) { component, value ->
                if (refuseRestore && value == null) throw UnsupportedOperationException("restore refused")
                component.name = value
            }
        var refuse by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then
                            DeclaringElement(
                                trace,
                                if (refuse) {
                                    listOf(layoutOf(Inset(7, "b")), propertiesOf(), delegates(ButtonOnly))
                                } else {
                                    listOf(
                                        layoutOf(Inset(3, "a"), Inset(7, "b")),
                                        propertiesOf(ComponentProperty(descriptor, "declared")),
                                    )
                                },
                            ) then Inset(5, "a"),
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf(7, 5), amountsOf(layout, label))
        refuseRestore = true

        refuse = true
        val refusal = assertFailsWith<IllegalStateException> { awaitIdle() }
        assertTrue(
            "buttonOnly" in refusal.message.orEmpty() && "javax.swing.JButton" in refusal.message.orEmpty(),
            "the target refusal stays primary: ${refusal.message}",
        )
        refuseRestore = false

        assertEquals(listOf(7, 5), amountsOf(layout, label))
    }

    @Test
    fun aLaterDeclaredNestedLayoutWinsOverLayoutDeclaredBeforeAReplacedElementList() = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        val nested = DeclaringElement(trace, listOf(layoutOf(PlainLayout("nested"))), tag = "b")
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then
                            DeclaringElement(
                                trace,
                                if (replace) {
                                    listOf(delegates(Marker("A")), layoutOf(PlainLayout("outer")), delegates(nested))
                                } else {
                                    listOf(delegates(Marker("A")))
                                },
                            ),
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()

        replace = true
        awaitIdle()

        assertEquals(listOf("nested"), plainValues(layout, label))
    }

    @Test
    fun aNewOccurrenceOfARepeatingDelegateDeclaredAfterLayoutWins() = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        val first = DeclaringElement(trace, listOf(layoutOf(Inset(1))), tag = "nested", repeats = true)
        val later = first.copy(steps = listOf(layoutOf(Inset(7))))
        var second by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then
                            DeclaringElement(
                                trace,
                                listOf(
                                    delegates(first),
                                    layoutOf(Inset(3)),
                                    if (second) delegates(first, later) else delegates(first),
                                ),
                            ),
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf(3), amountsOf(layout, label))

        second = true
        awaitIdle()

        assertEquals(listOf(7), amountsOf(layout, label))
    }

    @Test
    fun anIdleNestedDelegatorDetachesItsChildrenWhenRedeclaredWithoutDemand() = runComposeSwingTest {
        val trace = Trace()
        val leaf = Tracked("leaf", trace)
        val noDemand: (NodeDemandScope) -> Boolean = { false }
        var keepNested by mutableStateOf(true)
        setContent {
            val needed = if (keepNested) Always else noDemand
            val nested = DeclaringElement(trace, listOf(delegates(leaf)), tag = "nested", needed = needed)
            SwingNode(
                factory = ::JLabel,
                modifier = SwingModifier then DeclaringElement(trace, listOf(delegates(nested)), tag = "outer"),
            )
        }
        assertEquals(1, trace.count("nested attach"))
        assertEquals(1, trace.count("leaf attach"))

        keepNested = false
        awaitIdle()

        assertEquals(1, trace.count("nested detach"))
        assertEquals(1, trace.count("leaf detach"))
    }

    @Test
    fun invalidateBelowReasksADeclaredElementThatReadAPlainAncestorValue() = runComposeSwingTest {
        val trace = Trace()
        val providers = mutableListOf<FlagNode>()
        val needed: (NodeDemandScope) -> Boolean = { scope ->
            (scope.findNearestAncestor(FlagKey) as? FlagNode)?.on == true
        }
        setContent {
            SwingNode(factory = { JPanel() }, modifier = SwingModifier then FlagProvider(providers)) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        SwingModifier then
                            DeclaringElement(trace, listOf(delegates(Tracked("t", trace, needed = needed)))),
                )
            }
        }
        assertEquals(0, trace.count("t attach"))

        providers.single().turnOn()
        awaitIdle()

        assertEquals(1, trace.count("t attach"))
    }

    @Test
    fun anIdleDeclaredListenerElementThatStoppedBeingNeededIsRemovedWithoutALaterApply() = runComposeSwingTest {
        val trace = Trace()
        val listener = PropertyChangeListener { }
        val yes: (NodeDemandScope) -> Boolean = { true }
        val no: (NodeDemandScope) -> Boolean = { false }
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then DeclaringElement(trace, emptyList()))
        }
        val label = onNodeOfType<JLabel>().fetch()
        val declarer = trace.declarers.single()
        declarer.declare(listOf(delegates(Tracked("l", trace, listener = listener, needed = yes))))
        assertEquals(1, label.propertyChangeListeners.count { it === listener })

        declarer.declare(listOf(delegates(Tracked("l", trace, listener = listener, needed = no))))
        awaitIdle()

        assertEquals(0, label.propertyChangeListeners.count { it === listener })
    }

    @Test
    fun aLayoutOnlyDeclarationDoesNotRestartAnExitingRepeatedElement() = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        val yes: (NodeDemandScope) -> Boolean = { true }
        val no: (NodeDemandScope) -> Boolean = { false }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(factory = { JLabel() }, modifier = SwingModifier then DeclaringElement(trace, emptyList()))
            }
        }
        val declarer = trace.declarers.single()
        declarer.declare(listOf(delegates(Tracked("w", trace, winds = true, repeats = true, needed = yes))))
        declarer.declare(listOf(delegates(Tracked("w", trace, winds = true, repeats = true, needed = no))))
        assertEquals(2, trace.count("w update"))

        declarer.declare(listOf(layoutOf(PlainLayout("only"))))
        trace.nodes.single().finish()
        awaitIdle()

        assertEquals(2, trace.count("w update"))
        assertEquals(1, trace.count("w detach"))
    }

    @Test
    fun anIdleElementDetachesEvenWhenASiblingDemandThrowsInTheSameCallback() = runComposeSwingTest {
        val trace = Trace()
        var boom by mutableStateOf(false)
        val yes: (NodeDemandScope) -> Boolean = { true }
        val no: (NodeDemandScope) -> Boolean = { false }
        val sibling: (NodeDemandScope) -> Boolean = { if (boom) error("sibling demand refused") else true }
        setContent {
            SwingNode(factory = { JLabel() }, modifier = SwingModifier then DeclaringElement(trace, emptyList()))
        }
        val declarer = trace.declarers.single()
        declarer.declare(
            listOf(delegates(Tracked("a", trace, winds = true, needed = yes), Tracked("b", trace, needed = sibling))),
        )
        declarer.declare(
            listOf(delegates(Tracked("a", trace, winds = true, needed = no), Tracked("b", trace, needed = sibling))),
        )
        assertEquals(0, trace.count("a detach"))

        boom = true
        assertFailsWith<IllegalStateException> {
            trace.nodes.first().finish()
            awaitIdle()
        }

        assertEquals(1, trace.count("a detach"))
    }

    @Test
    fun aFirstListDeclaredInUpdateAttachesOnceAndALaterOuterWriterKeepsItsValue() = runComposeSwingTest {
        val trace = Trace()
        var delegateName by mutableStateOf("delegate")
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        DeclaringElement(
                            trace,
                            listOf(delegates(Tracked("d", trace, writesName = delegateName))),
                            tag = "host",
                        ) then
                        Tracked("outer", trace, writesName = "outer"),
            )
        }
        val label = onNodeOfType<JLabel>()
        assertEquals(1, trace.count("d attach"))
        label.assertProperty("outer") { name }

        delegateName = "delegate2"
        awaitIdle()

        assertEquals(1, trace.count("d attach"))
        label.assertProperty("outer") { name }
    }

    @Test
    fun ownersKeepSeparateKeyNamespacesForTheSameElementKey() = runComposeSwingTest {
        val trace = Trace()
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        Tracked("outer", trace, additive = false) then
                        DeclaringElement(
                            trace,
                            listOf(delegates(Tracked("one", trace, additive = false))),
                            tag = "d1",
                        ) then
                        DeclaringElement(
                            trace,
                            listOf(delegates(Tracked("two", trace, additive = false))),
                            tag = "d2",
                        ),
            )
        }

        assertEquals(3, trace.nodes.size)
        assertEquals(1, trace.count("outer attach"))
        assertEquals(1, trace.count("one attach"))
        assertEquals(1, trace.count("two attach"))
        assertTrue(trace.events.none { it.endsWith("detach") })
    }

    @Test
    fun departingDelegatesDetachBeforeDeclaredPropertiesAndNewDelegatesFollow() = runComposeSwingTest {
        val trace = Trace()
        var swap by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        DeclaringElement(
                            trace,
                            if (swap) {
                                listOf(
                                    propertiesOf(ComponentProperty(ComponentPropertyFixtures.Name, "declared")),
                                    delegates(
                                        ComponentPropertyFixtures.Declare(
                                            listOf(ComponentProperty(ComponentPropertyFixtures.Name, "new")),
                                        ),
                                    ),
                                )
                            } else {
                                listOf(delegates(Tracked("old", trace, writesName = "old")))
                            },
                        ),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("old") { name }
        label.fetch().addPropertyChangeListener("name") { trace.events += "name=${it.newValue}" }

        swap = true
        awaitIdle()

        val detached = trace.events.indexOf("old detach")
        val declared = trace.events.indexOf("name=declared")
        val written = trace.events.indexOf("name=new")
        assertTrue(detached in 0 until declared, "${trace.events}")
        assertTrue(declared < written, "${trace.events}")
        label.assertProperty("new") { name }
    }

    @Test
    fun nestedDelegatorsThatDeclareInTheirOwnCallbacksAttachEachNodeOnce() = runComposeSwingTest {
        val trace = Trace()
        val inner = DeclaringElement(trace, listOf(delegates(Tracked("leaf", trace))), tag = "m")
        val middle = DeclaringElement(trace, listOf(delegates(inner)), tag = "n")
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier then DeclaringElement(trace, listOf(delegates(middle)), tag = "d"),
            )
        }

        assertEquals(
            listOf("d attach", "leaf attach", "m attach", "n attach"),
            trace.events.filter { it.endsWith("attach") }.sorted(),
        )
        assertTrue(trace.events.none { it.endsWith("detach") })
    }

    @Test
    fun severalDelegatorsLosingAWriterInOnePassLeaveTheLaterWriterInPlace() = runComposeSwingTest {
        val trace = Trace()
        var departing by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then
                        DeclaringElement(
                            trace,
                            listOf(delegates(*writers(departing, Tracked("w1", trace, writesName = "one")))),
                            tag = "d1",
                        ) then
                        DeclaringElement(
                            trace,
                            listOf(delegates(*writers(departing, Tracked("w2", trace, writesName = "two")))),
                            tag = "d2",
                        ) then
                        Tracked("later", trace, writesName = "later"),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("later") { name }

        departing = true
        awaitIdle()

        assertEquals(1, trace.count("w1 detach"))
        assertEquals(1, trace.count("w2 detach"))
        label.assertProperty("later") { name }
    }
}

internal fun plainValues(
    layout: InsetLayout,
    label: JLabel,
): List<String> = layout.elementsOf(label).filterIsInstance<PlainLayout>().map { it.value }

internal fun amountsOf(
    layout: InsetLayout,
    label: JLabel,
): List<Int> = layout.elementsOf(label).filterIsInstance<InsetNode>().map { it.amount }

internal sealed interface Step {
    data class Elements(
        val list: List<SwingModifier.NodeElement<*, *>>,
    ) : Step

    data class Layout(
        val list: List<ParentLayoutElement>,
    ) : Step

    data class Properties(
        val list: List<ComponentProperty<*>>,
    ) : Step
}

internal class Trace {
    val events = mutableListOf<String>()
    val nodes = mutableListOf<TrackedNode>()
    val declarers = mutableListOf<DeclarerNode>()

    fun count(event: String): Int = events.count { it == event }
}

internal data class DeclaringElement(
    val trace: Trace,
    val steps: List<Step>,
    val tag: String = "d",
    val needed: (NodeDemandScope) -> Boolean = Always,
    override val repeats: Boolean = false,
) : SwingModifier.NodeElement<JLabel, DeclarerNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val key: Any get() = tag
    override val name: String get() = "declarer"

    override fun needsNode(scope: NodeDemandScope): Boolean = needed(scope)

    override fun create(): DeclarerNode = DeclarerNode(trace, tag).also { trace.declarers += it }

    override fun update(node: DeclarerNode) = node.declare(steps)
}

internal class DeclarerNode(
    private val trace: Trace,
    private val tag: String,
) : DelegatingNode<JLabel>() {
    fun declare(steps: List<Step>) {
        steps.forEach {
            when (it) {
                is Step.Elements -> declareElements(it.list)
                is Step.Layout -> declareLayoutElements(it.list)
                is Step.Properties -> declareProperties(it.list)
            }
        }
    }

    override fun onAttach() {
        trace.events += "$tag attach"
    }

    override fun onDetach() {
        trace.events += "$tag detach"
    }
}

internal data class Tracked(
    val tag: String,
    val trace: Trace,
    val writesName: String? = null,
    val writesText: String? = null,
    val listener: PropertyChangeListener? = null,
    val winds: Boolean = false,
    val needed: (NodeDemandScope) -> Boolean = Always,
    override val additive: Boolean = true,
    override val repeats: Boolean = false,
    override val key: Any = Tracked::class.java,
) : SwingModifier.NodeElement<JLabel, TrackedNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val name: String get() = "tracked"
    override val heldProperties: Set<String>
        get() = setOfNotNull("name".takeIf { writesName != null }, "text".takeIf { writesText != null })

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>>
        get() =
            listOfNotNull(
                NameDescriptor.takeIf { writesName != null },
                TextDescriptor.takeIf { writesText != null },
            )

    override fun needsNode(scope: NodeDemandScope): Boolean = needed(scope)

    override fun create(): TrackedNode = TrackedNode(this).also { trace.nodes += it }

    override fun update(node: TrackedNode) {
        trace.events += "$tag update"
        writesName?.let { node.component.name = it }
        writesText?.let { node.component.text = it }
    }
}

internal class TrackedNode(
    private val element: Tracked,
) : SwingModifier.ComponentNode<JLabel>() {
    private var finished = !element.winds

    override val isIdle: Boolean get() = finished

    fun finish() {
        finished = true
        idle()
    }

    override fun onAttach() {
        element.listener?.let { component.addPropertyChangeListener(it) }
        element.trace.events += "${element.tag} attach"
    }

    override fun onDetach() {
        element.trace.events += "${element.tag} detach"
        element.listener?.let { component.removePropertyChangeListener(it) }
    }
}

internal data class PlainLayout(
    val value: String,
    override val key: Any = "plain",
) : ParentLayoutElement {
    override val parentProtocol: ParentProtocol<*> get() = MeasuringParent
    override val name: String get() = "plain"
    override val declaredValues: Map<String, Any?> get() = mapOf("value" to value)
}

internal data class Marker(
    val tag: String,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "marker"

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}

internal object ButtonOnly : SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
    override val targetType: Class<JButton> get() = JButton::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "buttonOnly"

    override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private data class FlagProvider(
    private val created: MutableList<FlagNode>,
) : SwingModifier.NodeElement<JPanel, FlagNode>() {
    override val targetType: Class<JPanel> get() = JPanel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "flagProvider"

    override fun create(): FlagNode = FlagNode().also { created += it }

    override fun update(node: FlagNode) = Unit
}

private class FlagNode :
    SwingModifier.ComponentNode<JPanel>(),
    TraversableNode {
    var on = false
        private set

    override val traverseKey: Any get() = FlagKey

    fun turnOn() {
        on = true
        invalidateBelow()
    }
}

private val Always: (NodeDemandScope) -> Boolean = { true }
private val FlagKey = Any()

private fun writers(
    departing: Boolean,
    writer: Tracked,
): Array<Tracked> = if (departing) emptyArray() else arrayOf(writer)

internal fun delegates(vararg elements: SwingModifier.NodeElement<*, *>): Step = Step.Elements(elements.toList())

internal fun layoutOf(vararg elements: ParentLayoutElement): Step = Step.Layout(elements.toList())

private fun propertiesOf(vararg properties: ComponentProperty<*>): Step = Step.Properties(properties.toList())

private val NameDescriptor =
    ComponentPropertyDescriptor<JLabel, String?>(name = "name", read = { it.name }, write = { l, v -> l.name = v })

private val TextDescriptor =
    ComponentPropertyDescriptor<JLabel, String?>(name = "text", read = { it.text }, write = { l, v -> l.text = v })
