// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.containerListener
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Component
import java.awt.Container
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame

class DeclarationRefusalTest {
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aRefusalRunsOnceAfterDepartedDelegatesDetach(refuseLayout: Boolean) = runComposeSwingTest {
        val trace = Trace()
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(factory = ::JPanel) {
                val elements =
                    when {
                        !replace -> listOf(LabelDelegate(trace))
                        refuseLayout -> emptyList()
                        else -> listOf(ButtonOnly())
                    }
                val layout = if (replace && refuseLayout) listOf(MeasuredAnywhere) else emptyList()
                SwingNode(factory = ::JLabel, modifier = DeclarationElement(elements, layout, trace))
            }
        }
        onNodeOfType<JLabel>().assertProperty("delegate") { name }
        assertEquals(listOf("completed"), trace.events)

        val failure =
            assertFailsWith<IllegalStateException> {
                Snapshot.withMutableSnapshot { replace = true }
                awaitIdle()
            }

        assertContains(failure.message.orEmpty(), if (refuseLayout) "compatible parent" else "JButton")
        assertEquals(listOf("completed", "detached", "refused with delegate detached"), trace.events)
    }

    @Test
    fun aDeclarationSupersededInTheSamePassDoesNotReportARefusal() = runComposeSwingTest {
        val trace = Trace()
        setContent {
            SwingNode(
                factory = ::JLabel,
                modifier = DeclarationElement(listOf(LabelDelegate(trace)), emptyList(), trace, supersede = true),
            )
        }

        onNodeOfType<JLabel>().assertProperty("delegate") { name }
        assertEquals(listOf("completed"), trace.events)
    }

    @Test
    fun aChangedGroupRefusalNotifiesBothLayoutOwnersAndSkipsCompletions() = runComposeSwingTest {
        val layoutOnly = Trace()
        val withCompletion = Trace()
        val layout = RefusingLayout()
        var changed by mutableStateOf(false)
        setContent {
            SwingNode(factory = { MeasuringHost(recording = layout) }) {
                VirtualSwingNode(Mark(if (changed) "new group" else "group", 3, true, MeasuringProtocol)) {
                    val first =
                        DeclarationElement(
                            layout = listOf(Mark(if (changed) "B" else "A", 1, false, MeasuringProtocol)),
                            trace = layoutOnly,
                            complete = false,
                        )
                    val second =
                        DeclarationElement(
                            layout = listOf(Mark(if (changed) "next" else "sibling", 2, false, MeasuringProtocol)),
                            trace = withCompletion,
                        )
                    SwingNode(factory = ::JLabel, modifier = first then second)
                }
            }
        }
        val host = onNodeOfType<MeasuringHost>()
        host.assertProperty(listOf("group", "A", "sibling")) { recording.tagsOf(components.single()) }
        assertEquals(emptyList(), layoutOnly.events)
        assertEquals(listOf("completed"), withCompletion.events)

        val failure =
            assertFailsWith<LayoutRefusal> {
                changed = true
                awaitIdle()
            }

        assertSame(layout.refusal, generateSequence<Throwable>(failure) { it.cause }.last())
        host.assertProperty(listOf("group", "A", "sibling")) { recording.tagsOf(components.single()) }
        assertEquals(listOf("refused"), layoutOnly.events)
        assertEquals(listOf("completed", "refused"), withCompletion.events)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aRefusalBeforePlacementNotifiesOnlyTheNestedOwner(complete: Boolean) = runComposeSwingTest {
        val enclosing = Trace()
        val nested = Trace()
        var placed = false
        val failure =
            assertFailsWith<IllegalStateException> {
                setContent {
                    SwingNode(
                        factory = ::JPanel,
                        modifier = SwingModifier.containerListener(onComponentAdded = { placed = true }),
                    ) {
                        val child =
                            DeclarationElement(
                                layout = listOf(MeasuredAnywhere),
                                trace = nested,
                                complete = complete,
                            )
                        SwingNode(
                            factory = ::JLabel,
                            modifier =
                                DeclarationElement(
                                    delegates = listOf(child),
                                    trace = enclosing,
                                    complete = complete,
                                ),
                        )
                    }
                }
            }

        assertContains(failure.message.orEmpty(), "compatible parent")
        assertFalse(placed)
        assertEquals(listOf("refused"), nested.events)
        assertEquals(emptyList(), enclosing.events)
    }

    @Test
    fun aMeasuringParentRefusalNotifiesOnlyTheNestedLayoutOwner() = runComposeSwingTest {
        val enclosing = Trace()
        val nested = Trace()
        val layout = RefusingLayout()
        var changed by mutableStateOf(false)
        setContent {
            SwingNode(factory = { MeasuringHost(recording = layout) }) {
                val child =
                    DeclarationElement(
                        layout = listOf(Mark(if (changed) "B" else "A", 1, false, MeasuringProtocol)),
                        trace = nested,
                    )
                SwingNode(
                    factory = ::JLabel,
                    modifier = DeclarationElement(delegates = listOf(child), trace = enclosing),
                )
            }
        }
        val host = onNodeOfType<MeasuringHost>()
        host.assertProperty(listOf("A")) { recording.tagsOf(components.single()) }
        assertEquals(listOf("completed"), nested.events)
        assertEquals(listOf("completed"), enclosing.events)

        val failure =
            assertFailsWith<LayoutRefusal> {
                changed = true
                awaitIdle()
            }

        assertSame(layout.refusal, generateSequence<Throwable>(failure) { it.cause }.last())
        host.assertProperty(listOf("A")) { recording.tagsOf(components.single()) }
        assertEquals(listOf("completed", "refused"), nested.events)
        assertEquals(listOf("completed"), enclosing.events)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aRefusedLayoutChangeNotifiesItsOwner(ignoredSibling: Boolean) = runComposeSwingTest {
        val direct = Trace()
        val sibling = Trace()
        val accepted = listOf(Mark("A", 1, false, MeasuringProtocol), Mark("B", 2, false, MeasuringProtocol))
        val rejected = if (ignoredSibling) listOf(accepted[0].copy(tag = "C"), accepted[1]) else accepted.reversed()
        val ignored = Mark("ignored", 3, true, protocolOf("other"))
        val refusal = LayoutRefusal("layout change refused")
        val layout =
            object : RecordingMeasurementLayout() {
                override fun declareComponentLayout(
                    component: Component,
                    parentData: Any?,
                    elements: List<ParentLayoutElement>,
                ) {
                    if (elements == rejected) throw refusal
                    super.declareComponentLayout(component, parentData, elements)
                }
            }
        var replace by mutableStateOf(false)
        setContent {
            SwingNode(factory = { MeasuringHost(recording = layout) }) {
                val modifier = DeclarationElement(layout = if (replace) rejected else accepted, trace = direct)
                val other =
                    if (ignoredSibling) {
                        DeclarationElement(layout = listOf(ignored), trace = sibling)
                    } else {
                        SwingModifier
                    }
                SwingNode(factory = ::JLabel, modifier = modifier then other)
            }
        }
        onNodeOfType<MeasuringHost>().assertProperty(accepted) { recording.elementsOf(components.single()) }

        val failure =
            assertFailsWith<LayoutRefusal> {
                replace = true
                awaitIdle()
            }

        assertSame(refusal, generateSequence<Throwable>(failure) { it.cause }.last())
        assertEquals(listOf("completed", "refused"), direct.events)
        assertEquals(if (ignoredSibling) listOf("completed") else emptyList(), sibling.events)
    }

    @Test
    fun anIncompatibleDelegateReportsRefusalEvenWhenAnotherDelegateReplacesItsKey() = runComposeSwingTest {
        val trace = Trace()
        var replace by mutableStateOf(false)
        setContent {
            val delegates =
                if (replace) {
                    listOf(ButtonOnly(LabelDelegate::class.java), LabelDelegate(trace))
                } else {
                    emptyList()
                }
            SwingNode(factory = ::JLabel, modifier = DeclarationElement(delegates = delegates, trace = trace))
        }

        val failure =
            assertFailsWith<IllegalStateException> {
                replace = true
                awaitIdle()
            }

        assertContains(failure.message.orEmpty(), "JButton")
        assertEquals(listOf("completed", "refused"), trace.events)
    }

    @Test
    fun aSiblingTargetMismatchDiscardsStagedPropertiesAndCompletionWithoutNotifyingTheirOwner() = runComposeSwingTest {
        val sibling = Trace()
        val properties = Trace()
        val stagedColors = mutableListOf<Color>()
        val propertyWriter = ForegroundDeclarer(properties) { stagedColors += it }
        var replace by mutableStateOf(false)
        setContent {
            val driver =
                DeclarationElement(
                    delegates = if (replace) listOf(ButtonOnly()) else emptyList(),
                    trace = sibling,
                    complete = false,
                    text = if (replace) "changed" else "initial",
                )
            SwingNode(factory = ::JLabel, modifier = driver then propertyWriter)
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.RED) { foreground }
        stagedColors.clear()

        val failure =
            assertFailsWith<IllegalStateException> {
                replace = true
                awaitIdle()
            }

        assertContains(failure.message.orEmpty(), "JButton")
        assertEquals(listOf(Color.BLUE), stagedColors)
        label.assertProperty("changed") { text }.assertProperty(Color.RED) { foreground }
        assertEquals(listOf("refused"), sibling.events)
        assertEquals(listOf("completed"), properties.events)
    }

    @Test
    fun anEqualLayoutReachesTheManagerAfterItRefusesTheFirstAttempt() = runComposeSwingTest {
        val trace = Trace()
        val layout = RefusingLayout()
        setContent {
            SwingNode(factory = { MeasuringHost(recording = layout) }) {
                val initial = Mark("A", 1, false, MeasuringProtocol)
                val modifier = DeclarationElement(layout = listOf(initial), trace = trace, complete = false)
                SwingNode(factory = ::JLabel, modifier = modifier)
            }
        }
        val host = onNodeOfType<MeasuringHost>()
        val label = onNodeOfType<JLabel>()
        host.assertProperty(listOf("A")) { recording.tagsOf(components.single()) }
        host.fetch().doLayout()
        label.assertProperty(20) { width }

        val failure =
            assertFailsWith<LayoutRefusal> {
                trace.node.declareLayout(Mark("B", 1, false, MeasuringProtocol))
            }
        assertSame(layout.refusal, failure)
        host.assertProperty(listOf("A")) { recording.tagsOf(components.single()) }
        host.fetch().doLayout()
        label.assertProperty(20) { width }
        assertEquals(listOf("refused"), trace.events)

        trace.node.declareLayout(Mark("B", 1, false, MeasuringProtocol))
        awaitIdle()

        assertEquals(listOf(listOf("B"), listOf("B")), layout.replacementAttempts)
        host.assertProperty(listOf("B")) { recording.tagsOf(components.single()) }
        host.fetch().doLayout()
        label.assertProperty(40) { width }
        assertEquals(listOf("refused"), trace.events)
    }

    @Test
    fun aThrowingRefusalHookIsSuppressedAfterDepartureCleanup() = runComposeSwingTest {
        val hookFailure = IllegalStateException("refusal hook failed")
        val trace = Trace(hookFailure)
        val layout = RefusingLayout()
        var changed by mutableStateOf(false)
        setContent {
            SwingNode(factory = { MeasuringHost(recording = layout) }) {
                val modifier =
                    DeclarationElement(
                        delegates = if (changed) emptyList() else listOf(LabelDelegate(trace)),
                        layout = listOf(Mark(if (changed) "B" else "A", 1, false, MeasuringProtocol)),
                        trace = trace,
                    )
                SwingNode(factory = ::JLabel, modifier = modifier)
            }
        }
        onNodeOfType<JLabel>().assertProperty("delegate") { name }

        val failure =
            assertFailsWith<LayoutRefusal> {
                changed = true
                awaitIdle()
            }

        val refusal = generateSequence<Throwable>(failure) { it.cause }.last()
        assertSame(layout.refusal, refusal)
        assertSame(hookFailure, refusal.suppressed.single())
        onNodeOfType<MeasuringHost>().assertProperty(listOf("A")) { recording.tagsOf(components.single()) }
        assertEquals(listOf("completed", "detached", "refused with delegate detached"), trace.events)
        assertFalse(checkNotNull(trace.delegate).isAttached)
    }

    @Test
    fun aValidRetryRestoresTheLayoutWhenTheManagerStoredTheRefusedDeclaration() = runComposeSwingTest {
        val trace = Trace()
        val accepted = Mark("A", 1, false, MeasuringProtocol)
        val rejected = accepted.copy(tag = "B")
        val refusal = LayoutRefusal("layout B refused")
        val layout =
            object : RecordingMeasurementLayout() {
                override fun declareComponentLayout(
                    component: Component,
                    parentData: Any?,
                    elements: List<ParentLayoutElement>,
                ) {
                    super.declareComponentLayout(component, parentData, elements)
                    if (rejected in elements) throw refusal
                }
            }
        setContent {
            SwingNode(factory = { MeasuringHost(recording = layout) }) {
                val modifier = DeclarationElement(layout = listOf(accepted), trace = trace, complete = false)
                SwingNode(factory = ::JLabel, modifier = modifier)
            }
        }
        val host = onNodeOfType<MeasuringHost>()
        host.assertProperty(listOf("A")) { recording.tagsOf(components.single()) }
        layout.declarations.clear()

        assertSame(refusal, assertFailsWith<LayoutRefusal> { trace.node.declareLayout(rejected) })
        trace.node.declareLayout(accepted)
        awaitIdle()

        host.assertProperty(listOf("A")) { recording.tagsOf(components.single()) }
        assertEquals(listOf(listOf(rejected), listOf(accepted)), layout.declarations.map { it.elements })
    }

    private class Trace(
        private val hookFailure: IllegalStateException? = null,
    ) {
        val events = mutableListOf<String>()
        var delegate: SwingModifier.ComponentNode<JLabel>? = null
        lateinit var node: DeclarationElement.Node

        fun refused() {
            events +=
                when (delegate?.isAttached) {
                    true -> "refused with delegate attached"
                    false -> "refused with delegate detached"
                    null -> "refused"
                }
            hookFailure?.let { throw it }
        }
    }

    private data class DeclarationElement(
        val delegates: List<SwingModifier.NodeElement<*, *>> = emptyList(),
        val layout: List<ParentLayoutElement> = emptyList(),
        val trace: Trace,
        val supersede: Boolean = false,
        val complete: Boolean = true,
        val text: String? = null,
    ) : SwingModifier.NodeElement<JLabel, DeclarationElement.Node>() {
        override val name: String get() = "declarer"
        override val key: Any get() = trace
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>>
            get() = if (text == null) emptyList() else listOf(ComponentPropertyFixtures.Text)

        override fun create(): Node = Node(trace).also { trace.node = it }

        override fun update(node: Node) = node.declare(this)

        class Node(
            private val trace: Trace,
        ) : DelegatingNode<JLabel>() {
            fun declare(element: DeclarationElement) {
                element.text?.let { component.text = it }
                if (element.supersede) declareElements(listOf(ButtonOnly()))
                declareElements(element.delegates)
                declareLayoutElements(element.layout)
                if (element.complete) afterDeclarationsApply { trace.events += "completed" }
            }

            fun declareLayout(mark: Mark) = declareLayoutElements(listOf(mark))

            override fun onDeclarationsRefused() = trace.refused()
        }
    }

    private data class ForegroundDeclarer(
        val trace: Trace,
        val staged: (Color) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, ForegroundDeclarer.Node>() {
        override val name: String get() = "foregroundDeclarer"
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val rewriteOn: List<String> get() = listOf("text")

        override fun create(): Node = Node(trace)

        override fun update(node: Node) {
            val color = if (node.component.text == "changed") Color.BLUE else Color.RED
            node.declareForeground(color)
            staged(color)
        }

        class Node(
            private val trace: Trace,
        ) : DelegatingNode<JLabel>() {
            fun declareForeground(color: Color) {
                declareProperties(listOf(ComponentProperty(ComponentProperties.foreground, color)))
                afterDeclarationsApply { trace.events += "completed" }
            }

            override fun onDeclarationsRefused() = trace.refused()
        }
    }

    class LayoutRefusal(
        message: String,
    ) : RuntimeException(message)

    private class RefusingLayout : RecordingMeasurementLayout() {
        val refusal = LayoutRefusal("layout B refused")
        val replacementAttempts = mutableListOf<List<String>>()

        override fun layoutContainer(parent: Container) {
            for (child in parent.components) {
                child.setBounds(0, 0, if ("B" in tagsOf(child)) 40 else 20, 20)
            }
        }

        override fun declareComponentLayout(
            component: Component,
            parentData: Any?,
            elements: List<ParentLayoutElement>,
        ) {
            val tags = elements.map { (it as TaggedDeclaration).tag }
            if ("B" in tags) {
                replacementAttempts += tags
                if (replacementAttempts.size == 1) throw refusal
            }
            super.declareComponentLayout(component, parentData, elements)
        }
    }

    private data class LabelDelegate(
        val trace: Trace,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val name: String get() = "labelDelegate"
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()
        override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>>
            get() = listOf(ComponentPropertyFixtures.Name)

        override fun create(): SwingModifier.ComponentNode<JLabel> {
            val node =
                object : SwingModifier.ComponentNode<JLabel>() {
                    override fun onDetach() {
                        trace.events += "detached"
                    }
                }
            trace.delegate = node
            return node
        }

        override fun update(node: SwingModifier.ComponentNode<JLabel>) {
            node.component.name = "delegate"
        }
    }

    private data class ButtonOnly(
        override val key: Any = ButtonOnly::class.java,
    ) : SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
        override val name: String get() = "buttonOnly"
        override val targetType: Class<JButton> get() = JButton::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit
    }
}
