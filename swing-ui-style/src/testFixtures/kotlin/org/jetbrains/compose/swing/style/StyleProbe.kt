// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.layout.MeasurementLayoutManager
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.ObserverModifierNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import java.awt.Component
import java.awt.Container
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.properties.Delegates
import kotlin.reflect.KMutableProperty1

/** What a [StyleProbe] property holds before any write. */
const val PROBE_OWN_VALUE = "own"

/** A panel whose four properties record each write they receive. */
class StyleProbe(
    name: String? = null,
) : JPanel() {
    /** The writes received so far, as `name=value`. */
    val writes = ArrayList<String>()

    /** The first recorded property. */
    var first: String? by recorded("first")

    /** The second recorded property. */
    var second: String? by recorded("second")

    /** The third recorded property. */
    var third: String? by recorded("third")

    /** The fourth recorded property. */
    var fourth: String? by recorded("fourth")

    init {
        this.name = name
    }

    private fun recorded(name: String) =
        Delegates.observable<String?>(PROBE_OWN_VALUE) { _, _, value ->
            writes += "$name=$value"
        }
}

/** The probe named [name]. */
fun ComposeSwingTest.onProbe(name: String) = onNodeWithName(name).assertIsOfType<StyleProbe>()

/** Asserts the writes the probe received. */
fun SwingNodeInteraction<StyleProbe>.assertWrites(
    expected: List<String>,
    message: String? = null,
) = assertProperty(expected, message) { writes.toList() }

/** Forgets the writes received so far. */
fun SwingNodeInteraction<StyleProbe>.clearWrites() = assertProperty(Unit) { writes.clear() }

/** Reads [pass] so a snapshot observer registers a read of it. */
fun readPass(pass: Int) {
    pass.let { }
}

/** The scope of the probe kinds. */
interface ProbeScope : ComponentStyleScope

/** The scope of the probe kinds that also provide nested styles. */
interface ProbeContainerScope :
    ProbeScope,
    NestedStyleProviderScope

/** The descriptor of [StyleProbe.first]. */
val FirstDescriptor = probeDescriptor(StyleProbe::first)

/** The descriptor of [StyleProbe.second]. */
val SecondDescriptor = probeDescriptor(StyleProbe::second)

/** The style property of [StyleProbe.first]. */
val ProbeFirst = stylePropertyOf(FirstDescriptor)

/** The style property of [StyleProbe.second]. */
val ProbeSecond = stylePropertyOf(SecondDescriptor)

/** The style property of [StyleProbe.third]. */
val ProbeThird = stylePropertyOf(probeDescriptor(StyleProbe::third))

/** The style property of [StyleProbe.fourth]. */
val ProbeFourth = stylePropertyOf(probeDescriptor(StyleProbe::fourth))

/** The style local of [StyleProbe.first]. */
val InheritedFirst = styleLocalOf(FirstDescriptor)

/** The style local of [StyleProbe.second]. */
internal val InheritedSecond = styleLocalOf(SecondDescriptor)

/** The descriptor of a label's text. */
internal val LabelTextDescriptor =
    ComponentPropertyDescriptor<JLabel, String?>("text", { it.text }, { label, value -> label.text = value })

/** The style property of a label's text. */
val LabelText = stylePropertyOf(LabelTextDescriptor)

/** The style property of a component's tooltip text. */
val LabelToolTip = stylePropertyOf(ComponentProperties.toolTipText)

/** The nested style key the probe kinds apply. */
val Probes = NestedStyleKey<ProbeScope>("Probes")

/** A second nested style key of the probe kinds. */
val OtherProbes = NestedStyleKey<ProbeScope>("OtherProbes")

/** A probe kind whose default is [default]. */
fun probeKind(default: SwingStyle<ProbeScope> = SwingStyle): SwingStyleKind<ProbeScope, Unit> =
    SwingStyleKind({ base, _ -> object : ProbeScope, ComponentStyleScope by base {} }, default)

/** A probe container kind whose default is [default]. */
internal fun probeContainerKind(
    default: SwingStyle<ProbeContainerScope> = SwingStyle,
): SwingStyleKind<ProbeContainerScope, Unit> =
    SwingStyleKind({ base, _ -> object : ProbeContainerScope, NestedStyleProviderScope by base {} }, default)

/** A probe kind with no default. */
val PlainProbe = probeKind()

/** A probe kind whose default applies [Probes]. */
val NestedProbe = probeKind { applyNestedStyle(Probes) }

/** A probe container kind with no default. */
val PlainProbeContainer = probeContainerKind()

/** A probe that provides nested styles to the [content] below it. */
@Composable
fun ProbeContainer(
    name: String?,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<ProbeContainerScope> = SwingStyle,
    kind: SwingStyleKind<ProbeContainerScope, Unit> = PlainProbeContainer,
    content: @Composable () -> Unit,
) {
    SwingNode(
        factory = { StyleProbe() },
        modifier = modifier.styleable(kind, style),
        update = { set(name) { this.name = it } },
    ) { content() }
}

/** A probe with no children. */
@Composable
fun ProbeLeaf(
    name: String?,
    kind: SwingStyleKind<ProbeScope, Unit>,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<ProbeScope> = SwingStyle,
) {
    SwingNode(
        factory = { StyleProbe() },
        modifier = modifier.styleable(kind, style),
        update = { set(name) { this.name = it } },
    )
}

/** The protocol of a measuring parent. */
val MeasuringParent: ParentProtocol<Container> = MeasurementLayoutManager.parentProtocol("measuring parent")

/** An element whose node observes [read] and reports a change and its detach. */
class ObservingElement(
    private val read: () -> Int,
    private val onDetach: () -> Unit,
    private val onChange: () -> Unit,
) : SwingModifier.NodeElement<Component, ObservingElement.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): Node = Node(read, onDetach, onChange)

    override fun update(node: Node) = Unit

    override fun equals(other: Any?): Boolean = other is ObservingElement

    override fun hashCode(): Int = ObservingElement::class.hashCode()

    /** The node of [ObservingElement]. */
    class Node(
        private val read: () -> Int,
        private val onDetach: () -> Unit,
        private val onChange: () -> Unit,
    ) : SwingModifier.ComponentNode<Component>(),
        ObserverModifierNode {
        override fun onAttach() = observe()

        override fun onDetach() = onDetach.invoke()

        override fun onObservedReadsChanged() {
            onChange()
            observe()
        }

        private fun observe() = observeReads { read() }
    }
}

/** As [ObservingElement], for a parent layout declaration. */
class ObservingLayoutElement(
    private val read: () -> Int,
    private val onDetach: () -> Unit,
    private val onChange: () -> Unit,
) : ParentLayoutNodeElement<ObservingLayoutElement.Node>() {
    override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

    override fun create(): Node = Node(read, onDetach, onChange)

    override fun update(node: Node) = Unit

    override fun equals(other: Any?): Boolean = other is ObservingLayoutElement

    override fun hashCode(): Int = ObservingLayoutElement::class.hashCode()

    /** The node of [ObservingLayoutElement]. */
    class Node(
        private val read: () -> Int,
        private val onDetach: () -> Unit,
        private val onChange: () -> Unit,
    ) : ParentLayoutNode(),
        ObserverModifierNode {
        override val key: Any get() = ObservingLayoutElement::class.java

        override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

        override fun onAttach() = observe()

        override fun onDetach() = onDetach.invoke()

        override fun onObservedReadsChanged() {
            onChange()
            observe()
        }

        private fun observe() = observeReads { read() }
    }
}

/** A tooltip declaration that records its lifecycle into [events] and can fail on update or detach. */
class LifecycleElement(
    private val value: String,
    private val events: MutableList<String>,
    private val updateFailure: Throwable? = null,
    private val detachFailure: Throwable? = null,
) : SwingModifier.NodeElement<JComponent, LifecycleElement.Node>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java

    override val name: String get() = "toolTipText"

    override fun create(): Node = Node(events, detachFailure)

    override fun update(node: Node) {
        events += "update $value"
        updateFailure?.let { throw it }
        node.value = value
    }

    override fun equals(other: Any?): Boolean =
        other is LifecycleElement && value == other.value && events === other.events

    override fun hashCode(): Int = 31 * value.hashCode() + System.identityHashCode(events)

    /** The node of [LifecycleElement]. */
    class Node(
        private val events: MutableList<String>,
        private val detachFailure: Throwable?,
    ) : SwingModifier.ComponentNode<JComponent>(),
        PropertyModifierNode {
        /** The tooltip text the node applies. */
        var value: String? = null

        override fun onAttach() {
            events += "attach"
        }

        override fun onDetach() {
            events += "detach"
            detachFailure?.let { throw it }
        }

        override fun ComponentPropertyScope.applyProperties() {
            set(ComponentProperties.toolTipText, value)
        }
    }
}

/** A tooltip declaration whose node applies the text and restores nothing. */
internal data class NonRestoringLifecycleElement(
    private val value: String,
) : SwingModifier.NodeElement<JComponent, NonRestoringLifecycleElement.Node>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java

    override val name: String get() = "toolTipText"

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.toolTipText = value
    }

    /** The node of [NonRestoringLifecycleElement]. */
    class Node : SwingModifier.ComponentNode<JComponent>()
}

private fun probeDescriptor(property: KMutableProperty1<StyleProbe, String?>) =
    ComponentPropertyDescriptor<StyleProbe, String?>(
        property.name,
        { property.get(it) },
        { probe, value -> property.set(probe, value) },
    )
