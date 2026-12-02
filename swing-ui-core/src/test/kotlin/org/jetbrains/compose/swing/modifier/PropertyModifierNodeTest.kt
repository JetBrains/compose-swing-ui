// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.style.AllComponents
import org.jetbrains.compose.swing.style.foreground
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.tooling.findDeclaringGroup
import org.jetbrains.compose.swing.tooling.isDebugInspectorInfoEnabled
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Color
import java.awt.Component
import javax.swing.JLabel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * A caller-defined [PropertyModifierNode] contributes its values when its component resolves: once when it
 * attaches, once per change to a state it read while contributing, and once per [invalidateProperties] call. A
 * resolution outside those leaves the component alone, and a node that is no longer attached contributes
 * nothing.
 */
class PropertyModifierNodeTest {
    companion object {
        @JvmStatic
        fun laterTooltips(): List<Arguments> = listOf(
            Arguments.of(SwingModifier, "listener"),
            Arguments.of(SwingModifier.property(ComponentProperties.toolTipText, "later"), "later"),
        )
    }

    @AfterTest
    fun turnInspectionOff() = runSwingTest { isDebugInspectorInfoEnabled = false }

    @Test
    fun aStateReadWhileContributingResolvesOnAttachAndOncePerChange() = runComposeSwingTest {
        val probe = NodeProbe()
        var name by mutableStateOf("first")
        val contribution = ProbedContribution(probe) { name }
        setContent { Label("target", modifier = contribution) }
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("first", "the attached node writes its value") { this.name }
        assertEquals(listOf<String?>("first"), probe.writes, "the initial value is written once")
        assertEquals(1, probe.applications, "the initial read does not resolve again")

        name = "second"
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("second", "the changed state shows its new value") { this.name }
        assertEquals(listOf<String?>("first", "second"), probe.writes, "the change is written once")
        assertEquals(2, probe.applications, "the change resolves once")
    }

    @Test
    fun eachInvalidationOutsideAModifierUpdateResolvesOnceAndShowsTheNewPlainInput() = runComposeSwingTest {
        val probe = NodeProbe()
        var plain = "first"
        val contribution = ProbedContribution(probe) { plain }
        setContent { Label("target", modifier = contribution) }
        awaitIdle()
        assertEquals(1, probe.applications, "attaching resolves once")

        repeat(6) { index ->
            plain = "input $index"
            probe.node.invalidateProperties()

            assertEquals(index + 2, probe.applications, "invalidation $index resolves once")
            onNodeOfType<JLabel>().assertProperty("input $index", "invalidation $index shows the input") { name }
        }
    }

    // component-property-slots.md:95 ("Core marks those nodes and resolves them after the outer resolution ends"):
    // an invalidation raised while contributing reruns the resolution instead of being refused.
    @Test
    fun aContributorInvalidatingItsPropertiesWhileContributingRerunsTheResolution() = runComposeSwingTest {
        val contribution = SettableContribution {}
        var applications = 0
        contribution.contribute = {
            set(LabelName, "contributed")
            if (++applications == 1) contribution.node.invalidateProperties()
        }

        setContent { SwingNode(factory = ::JLabel, modifier = contribution) }
        awaitIdle()

        assertEquals(2, applications)
        onNodeOfType<JLabel>().assertProperty("contributed") { name }
    }

    @Test
    fun anInvalidationDoesNotDeliverUnrelatedSnapshotWrites() = runComposeSwingTest {
        val probe = NodeProbe()
        val other = NodeProbe()
        var name by mutableStateOf("first")
        setContent {
            Panel(PanelLayout.Box()) {
                Label("target", modifier = ProbedContribution(probe) { name })
                Label("other", modifier = ProbedContribution(other) { "other" })
            }
        }
        awaitIdle()

        name = "intermediate"
        other.node.invalidateProperties()
        name = "final"
        awaitIdle()

        assertEquals(listOf<String?>("first", "final"), probe.writes, "only the final write is delivered")
    }

    @Test
    fun aRequestRaisedDuringAResolutionThatThrowsIsAskedAgainWhenTheUpdateEnds() = runComposeSwingTest {
        var name by mutableStateOf("first")
        val reading = SettableContribution { set(LabelName, name) }
        val failing = SettableContribution {}
        setContent { SwingNode(factory = ::JLabel, modifier = reading.then(failing)) }
        awaitIdle()
        val failure = IllegalStateException("contribution failed")
        failing.contribute = {
            name = "second"
            Snapshot.sendApplyNotifications()
            failing.contribute = {}
            throw failure
        }

        failing.node.invalidateProperties()
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitEventsDelivered() })
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("second", "the failed resolution's state shows") { this.name }
    }

    @Test
    fun aPlainInputChangeWaitsForAnInvalidation() = runComposeSwingTest {
        val probe = NodeProbe()
        var plain = "first"
        val contribution = ProbedContribution(probe) { plain }
        setContent { Label("target", modifier = contribution) }
        awaitIdle()

        plain = "second"
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("first", "a plain input alone does not display") { name }
        assertEquals(1, probe.applications, "a plain input alone does not resolve")

        probe.node.invalidateProperties()

        onNodeOfType<JLabel>().assertProperty("second", "the invalidation shows the plain input") { name }
        assertEquals(2, probe.applications, "the invalidation resolves once")
    }

    @Test
    fun readingInspectionOutputNeverResolvesTheContributions() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        val probe = NodeProbe()
        val contribution = ProbedContribution(probe) { "value" }
        setContent { Label("target", modifier = contribution) }
        awaitIdle()
        val label = onNodeOfType<JLabel>().fetch()

        repeat(3) { assertContains(label.inspectedElementNames(), "contribute", "the modifier reports the node") }
        assertEquals(1, probe.applications, "reading the output does not resolve")

        probe.node.invalidateProperties()
        assertContains(label.inspectedElementNames(), "contribute", "the modifier still reports the node")

        assertEquals(2, probe.applications, "only the invalidation resolves, not the reads around it")
    }

    @Test
    fun aContributorInvalidatingBeforeItStoresItsValueShowsTheFinalValueWhenAnOrdinaryDeclarationLeaves() =
        runComposeSwingTest {
            val probe = NodeProbe()
            var declared by mutableStateOf(true)
            val initial = ProbedContribution(probe) { "stale" }.property(probe.name, "declared")
            val replacement = ProbedContribution(probe, invalidatesBeforeStoring = true) { "final" }
            setContent {
                Label("target", modifier = if (declared) initial else replacement)
            }
            awaitIdle()
            onNodeOfType<JLabel>().assertProperty("declared", "the later ordinary declaration stands") { name }

            declared = false
            awaitIdle()

            onNodeOfType<JLabel>().assertProperty("final", "the component displays the stored value") { name }
            assertEquals(
                listOf<String?>("declared", "final"),
                probe.writes,
                "the update resolves after it ends, so the old value is never written back",
            )
            assertEquals(2, probe.applications, "the whole update resolves once")
        }

    @Test
    fun aParkedComponentIsOutOfItsParentAndItsNodeContributesNothing() = runComposeSwingTest {
        val probe = NodeProbe()
        var active by mutableStateOf(true)
        var name by mutableStateOf("first")
        val contribution = ProbedContribution(probe) { name }
        setContent {
            Panel(PanelLayout.Box()) {
                ReusableContentHost(active = active) { Label("target", modifier = contribution) }
            }
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals("first", label.name, "the node contributes while its component is shown")

        active = false
        awaitIdle()
        val parkedName = label.name
        val parkedWrites = probe.writes.toList()

        name = "second"
        awaitIdle()

        assertNull(label.parent, "the parked component is absent from its parent")
        assertEquals(1, probe.applications, "the parked node never contributes")
        assertEquals(parkedWrites, probe.writes, "no write reaches the parked component")
        assertEquals(parkedName, label.name, "the parked component keeps what it held")
    }

    @Test
    fun aListenerInvalidatingASecondContributionDuringASetterResolvesItAfterTheFirstResolution() = runComposeSwingTest {
        val captured = SettableContribution {}
        val texts = mutableListOf<String?>()
        var present by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JLabel("original text").apply { name = "original name" } },
                modifier =
                    SwingModifier
                        .propertyChangeListener("name") { event ->
                            if (event.newValue == "first") {
                                captured.contribute = {
                                    set(LabelName, "first")
                                    set(LabelText, "newer")
                                }
                                captured.node.invalidateProperties()
                            }
                        }.propertyChangeListener("text") { texts += it.newValue as String? }
                        .then(if (present) captured else SwingModifier),
            )
        }
        awaitIdle()

        captured.contribute = {
            set(LabelName, "first")
            set(LabelText, "second")
        }
        captured.node.invalidateProperties()

        onNodeOfType<JLabel>().assertProperty("first") { name }
        onNodeOfType<JLabel>().assertProperty("newer") { text }
        assertEquals(listOf<String?>("second", "newer"), texts)

        captured.node.invalidateProperties()
        assertEquals(listOf<String?>("second", "newer"), texts)

        present = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("original name") { name }
        onNodeOfType<JLabel>().assertProperty("original text") { text }
    }

    @Test
    fun aPropertyReaderSeesTheEarlierWriterAfterAPublishingStyle() = runComposeSwingTest {
        val styleResolved =
            ComponentPropertyDescriptor<JLabel, String?>(
                "styleResolved",
                { it.name },
                { label, name -> label.name = name },
            )
        val reader = SettableContribution { set(LabelText, get(styleResolved)) }
        setContent {
            SwingNode(
                factory = ::JLabel,
                modifier =
                    SwingModifier
                        .property(styleResolved, "ready")
                        .styleable { provideNestedStyle(AllComponents) { foreground(Color.BLUE) } }
                        .then(reader),
            )
        }
        onNodeOfType<JLabel>().assertProperty("ready") { text }
    }

    @Test
    fun aFailedReadOnlyResolutionLeavesTheOriginalForTheFirstWriterToCapture() = runComposeSwingTest {
        val contribution = SettableContribution {}
        val failure = IllegalStateException("read-only resolution failed")
        val changes = mutableListOf<String?>()
        var present by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JLabel().apply { name = "original name" } },
                modifier =
                    SwingModifier
                        .propertyChangeListener("name") { changes += it.newValue as String? }
                        .then(if (present) contribution else SwingModifier),
            )
        }
        val label = onNodeOfType<JLabel>()
        contribution.contribute = {
            assertEquals("original name", get(LabelName))
            throw failure
        }

        contribution.node.invalidateProperties()
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitEventsDelivered() })
        label.assertProperty("original name") { name }
        assertEquals(emptyList(), changes)

        label.fetch().name = "external name"
        contribution.contribute = { set(LabelName, "declared name") }
        contribution.node.invalidateProperties()
        label.assertProperty("declared name") { name }

        present = false
        awaitIdle()

        label.assertProperty("external name") { name }
        assertEquals(listOf<String?>("external name", "declared name", "external name"), changes)
    }

    @ParameterizedTest(name = "resolves to {1}")
    @MethodSource("laterTooltips")
    fun aListenerInvalidatingAContributionResolvesItsValueAndKeepsADirectForegroundWrite(
        later: SwingModifier,
        expectedTooltip: String,
    ) = runComposeSwingTest {
        val tooltip = SettableContribution { set(ComponentProperties.toolTipText, "initial") }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier
                        .propertyChangeListener("name") { event ->
                            if (event.newValue == "owned") {
                                tooltip.contribute = { set(ComponentProperties.toolTipText, "listener") }
                                tooltip.node.invalidateProperties()
                                (event.source as JLabel).foreground = Color.RED
                            }
                        }.property(ComponentProperties.foreground, Color.BLUE)
                        .then(tooltip)
                        .property(LabelName, "owned")
                        .then(later),
            )
        }
        val label = onNodeOfType<JLabel>()

        label.assertProperty("owned") { name }
        label.assertProperty(expectedTooltip) { toolTipText }
        label.assertProperty(Color.RED) { foreground }
    }

    @Test
    fun invalidatingTheEarlierNameSlotLeavesExternalValuesOfOtherSlotsUntouched() = runComposeSwingTest {
        val early =
            SettableContribution {
                set(LabelName, "early")
                set(ComponentProperties.foreground, Color.RED)
            }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = early then SwingModifier.property(ComponentProperties.toolTipText, "later"),
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("early") { name }
        label.assertProperty("later") { toolTipText }
        label.assertProperty(Color.RED) { foreground }

        label.assertProperty(Unit) {
            name = "changed"
            foreground = Color.BLUE
            toolTipText = "external"
        }
        early.contribute = {
            set(LabelName, "declared again")
            set(ComponentProperties.foreground, Color.RED)
        }
        early.node.invalidateProperties()

        label.assertProperty("declared again") { name }
        label.assertProperty(Color.BLUE) { foreground }
        label.assertProperty("external") { toolTipText }
    }

    @Test
    fun anExternalValueAndAnUnrelatedOrSameNameClientEntryStayUntouchedWhenAnEarlierSlotChanges() =
        runComposeSwingTest {
            var bean by mutableStateOf("bean one")
            var name by mutableStateOf("name one")
            setContent {
                SwingNode(
                    factory = { BeanLabel() },
                    modifier =
                        SwingModifier
                            .property(BeanProperty, bean)
                            .property(LabelName, name)
                            .property(LabelText, "declared text")
                            .clientProperty("unrelated", "declared client")
                            .clientProperty("name", "declared client"),
                )
            }
            val label = onNodeOfType<BeanLabel>().fetch<BeanLabel>()
            label.text = "external text"
            label.putClientProperty("unrelated", "external client")
            label.putClientProperty("name", "external client")

            bean = "bean two"
            name = "name two"
            awaitIdle()

            assertEquals("bean two", label.clientProperty)
            assertEquals("name two", label.name)
            assertEquals("external text", label.text)
            assertEquals("external client", label.getClientProperty("unrelated"))
            assertEquals("external client", label.getClientProperty("name"))
        }
}

private class BeanLabel : JLabel() {
    var clientProperty = "bean"
}

private val BeanProperty =
    ComponentPropertyDescriptor<BeanLabel, String>(
        "clientProperty",
        { it.clientProperty },
        { label, value -> label.clientProperty = value },
    )

private val LabelName =
    ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }, { label, value -> label.name = value })

private val LabelText =
    ComponentPropertyDescriptor<JLabel, String?>("text", { it.text }, { label, value -> label.text = value })

/** A contribution of [contribute]'s values that a test replaces, then resolves through `invalidateProperties`. */
private class SettableContribution(
    var contribute: ComponentPropertyScope.() -> Unit,
) : SwingModifier.NodeElement<JLabel, SettableNode>() {
    lateinit var node: SettableNode
        private set

    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val name: String get() = "settable"

    override fun create(): SettableNode = SettableNode(this).also { node = it }

    override fun update(node: SettableNode) = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class SettableNode(
    private val element: SettableContribution,
) : SwingModifier.ComponentNode<JLabel>(),
    PropertyModifierNode {
    override fun ComponentPropertyScope.applyProperties() = element.contribute(this)
}

/** What a test observes about one contributing node: its writes, its resolutions and the node itself. */
private class NodeProbe {
    val writes = mutableListOf<String?>()
    var applications = 0
    lateinit var node: ProbedNode

    val name =
        ComponentPropertyDescriptor<JLabel, String?>(
            "name",
            { it.name },
            { label, value ->
                label.name = value
                writes += value
            },
        )
}

/** Contributes [read]'s value as the name of its label. Equal only to itself, so each declaration updates. */
private class ProbedContribution(
    val probe: NodeProbe,
    val invalidatesBeforeStoring: Boolean = false,
    val read: () -> String?,
) : SwingModifier.NodeElement<JLabel, ProbedNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val name: String get() = "contribute"

    override fun create(): ProbedNode = ProbedNode(probe, this)

    override fun update(node: ProbedNode) {
        if (invalidatesBeforeStoring) node.invalidateProperties()
        node.element = this
    }

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class ProbedNode(
    private val probe: NodeProbe,
    var element: ProbedContribution,
) : SwingModifier.ComponentNode<JLabel>(),
    PropertyModifierNode {
    override fun onAttach() {
        probe.node = this
    }

    override fun ComponentPropertyScope.applyProperties() {
        probe.applications++
        set(probe.name, element.read())
    }
}

/** The names of the modifier's elements as a tool reads them from the composition. */
private fun Component.inspectedElementNames(): List<String> {
    val node = assertNotNull(findDeclaringGroup()?.node as? SwingComponentNode<*>, "no composition declared $this")
    return node.modifier.foldIn(mutableListOf()) { names, element ->
        names.apply { if (element is SwingModifier.InspectableElement) add(element.name) }
    }
}
