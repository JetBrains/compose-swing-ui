// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.DisposableHandle
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.layout.MeasurementLayoutManager
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.key
import org.jetbrains.compose.swing.node.DeclaredLayoutLabel
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.MeasuredAnywhere
import org.jetbrains.compose.swing.node.MeasuringParent
import org.jetbrains.compose.swing.node.OtherMeasuringLayout
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.SwingMatcher.Companion.hasTestTag
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.FlowLayout
import java.awt.LayoutManager
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A parent-layout element a style sets is declared to the component's parent as if it stood last in the
 * component's modifier.
 */
class StyleParentLayoutTest {
    @Test
    fun nestedLayoutStyleReachesParent() = runComposeSwingTest {
        val layout = InsetLayout()
        setContent {
            SwingNode(
                factory = { JPanel() },
                modifier =
                    SwingModifier.styleable(PlainProbeContainer) {
                        provideNestedStyle(Probes) { InsetProperty.provide(2) }
                    },
            ) {
                SwingNode(factory = { JPanel(layout) }) {
                    SwingNode(
                        factory = { JLabel("nested") },
                        modifier = SwingModifier.styleable(NestedProbe, SwingStyle),
                    )
                }
            }
        }
        onNodeWithText(
            "nested",
        ).assertProperty(2) {
            layout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .amount
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2])
    fun movedLayoutWritesOnlyNewParent(next: Int) = runComposeSwingTest {
        var inFirst by mutableStateOf(true)
        val writes = mutableListOf<Int>()
        val onWrite: (Int) -> Unit = { writes += it }
        val property = stylePropertyOf<Int> { Inset(it, "recorded", onWrite) }
        val moved =
            movableContentOf {
                SwingNode(factory = { JLabel("moved") }, modifier = SwingModifier.styleable(NestedProbe, SwingStyle))
            }
        val firstLayout = InsetLayout()
        val secondLayout = InsetLayout()
        setContent {
            val context = rememberCompositionContext()
            NestedContentHost(parent = context) {
                SwingNode(
                    factory = { JPanel(firstLayout) },
                    modifier =
                        SwingModifier.styleable(PlainProbeContainer) {
                            provideNestedStyle(Probes) { property.provide(1) }
                        },
                ) {
                    if (inFirst) moved()
                }
            }
            NestedContentHost(parent = context) {
                SwingNode(
                    factory = { JPanel(secondLayout) },
                    modifier =
                        SwingModifier.styleable(PlainProbeContainer) {
                            provideNestedStyle(Probes) { property.provide(next) }
                        },
                ) {
                    if (!inFirst) moved()
                }
            }
        }
        awaitIdle()
        onNodeWithText(
            "moved",
        ).assertProperty(1) {
            firstLayout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .amount
        }
        writes.clear()

        inFirst = false
        awaitIdle()

        onNodeWithText("moved").assertProperty(next) {
            secondLayout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .amount
        }
        assertEquals(listOf(next), writes)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("changedAmounts")
    fun refusedProtocolReceivesNoDeclarations(next: Int?) = runComposeSwingTest {
        var amount by mutableStateOf<Int?>(1)
        val other = OtherMeasuringLayout()
        setContent {
            Panel(PanelLayout.Border()) { StyledLabel("under a border", amount) }
            SwingNode(factory = { JPanel(other) }) { StyledLabel("measured elsewhere", amount) }
        }
        val declarations = other.declarations.size
        val invalidations = other.invalidations.size

        amount = next
        awaitIdle()

        onNodeWithText("under a border").assertProperty(true) {
            (parent.layout as BorderLayout).getLayoutComponent(BorderLayout.CENTER) === this
        }
        assertTrue(other.declarations.all { it.elements.isEmpty() }, "the parent receives nothing")
        assertEquals(declarations, other.declarations.size, "the parent is not declared to again")
        assertEquals(invalidations, other.invalidations.size, "the parent is not invalidated")
    }

    @Test
    fun layoutValueUpdatesExistingNode() = runComposeSwingTest {
        var amount by mutableStateOf<Int?>(1)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) { StyledLabel("styled", amount) }
        }
        var declared: InsetNode? = null
        onNodeWithText("styled").assertProperty(1) {
            layout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .also {
                    declared =
                        it
                }.amount
        }
        val declarations = layout.declarations.size

        amount = 3
        awaitIdle()

        var rewritten: InsetNode? = null
        onNodeWithText("styled").assertProperty(3) {
            layout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .also {
                    rewritten =
                        it
                }.amount
        }
        assertSame(declared, rewritten, "the node is kept")
        assertEquals(declarations + 1, layout.declarations.size, "the parent is declared to again")
    }

    @Test
    fun aFailedStyleLayoutUpdateStillRedeclaresItsMutatedNodeToTheParent() = runComposeSwingTest {
        var amount by mutableStateOf(1)
        val failure = IllegalArgumentException("layout update failed after mutation")
        val property =
            stylePropertyOf<Int> { value ->
                Inset(value) { written -> if (written == 3) throw failure }
            }
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = SwingModifier.styleable(PlainProbe) { property.provide(amount) },
                )
            }
        }
        val label = onNodeWithText("styled").fetch<JLabel>()
        val declared = layout.elementsOf(label).filterIsInstance<InsetNode>().single()
        assertEquals(1, declared.amount)
        val declarations = layout.declarations.size

        amount = 3
        assertSame(failure, assertFailsWith<IllegalArgumentException> { awaitIdle() })

        val current = layout.elementsOf(label).filterIsInstance<InsetNode>().single()
        assertSame(declared, current)
        assertEquals(3, current.amount)
        assertEquals(declarations + 1, layout.declarations.size, "the parent is declared after the failed write")
    }

    @Test
    fun multipleStylesComposeParentLayoutKeysAndRestoreRemainingNodes() = runComposeSwingTest {
        var includeFirst by mutableStateOf(true)
        var includeLater by mutableStateOf(false)
        val layout = InsetLayout()
        val firstOnly = stylePropertyOf<Int> { Inset(it, key = "first-only") }
        val laterOnly = stylePropertyOf<Int> { Inset(it, key = "later-only") }
        val first =
            SwingStyle<ProbeScope> {
                InsetProperty.provide(1)
                firstOnly.provide(10)
            }
        val later =
            SwingStyle<ProbeScope> {
                InsetProperty.provide(2)
                laterOnly.provide(20)
            }

        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val modifier =
                    SwingModifier
                        .then(if (includeFirst) SwingModifier.styleable(PlainProbe, first) else SwingModifier)
                        .then(if (includeLater) SwingModifier.styleable(PlainProbe, later) else SwingModifier)
                SwingNode(factory = { JLabel("styled") }, modifier = modifier)
            }
        }
        val label = onNodeWithText("styled").fetch<JLabel>()

        fun nodes() = layout.elementsOf(label).filterIsInstance<InsetNode>()

        val originalSameKeyNode = nodes().single { it.amount == 1 }
        val firstOnlyNode = nodes().single { it.amount == 10 }
        assertEquals(listOf(1, 10), nodes().map { it.amount }.sorted())

        includeLater = true
        awaitIdle()
        assertEquals(listOf(2, 10, 20), nodes().map { it.amount }.sorted())
        assertSame(firstOnlyNode, nodes().single { it.amount == 10 })

        includeLater = false
        awaitIdle()
        assertEquals(listOf(1, 10), nodes().map { it.amount }.sorted())
        assertSame(originalSameKeyNode, nodes().single { it.amount == 1 })

        includeLater = true
        awaitIdle()
        includeFirst = false
        awaitIdle()
        assertEquals(listOf(2, 20), nodes().map { it.amount }.sorted())
    }

    @Test
    fun laterModifierLayoutOverridesStyleUntilRemoved() = runComposeSwingTest {
        var includeWinners by mutableStateOf(true)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("modifier wins") },
                    modifier =
                        SwingModifier
                            .styleable(PlainProbe) { InsetProperty.provide(7) }
                            .then(MeasuredAnywhere)
                            .then(if (includeWinners) Inset(5) else SwingModifier),
                )
                SwingNode(
                    factory = { JLabel("style wins") },
                    modifier =
                        SwingModifier
                            .then(Inset(5))
                            .then(MeasuredAnywhere)
                            .styleable(PlainProbe) { if (includeWinners) InsetProperty.provide(7) },
                )
            }
        }

        fun Component.insetAmount(): Int {
            val nodes = layout.elementsOf(this).filterIsInstance<InsetNode>()
            return nodes.single().amount
        }

        val modifierWins = onNodeWithText("modifier wins")
        val styleWins = onNodeWithText("style wins")
        modifierWins
            .assertProperty(2) { layout.elementsOf(this).size }
            .assertProperty(MeasuredAnywhere) { layout.elementsOf(this).first() }
            .assertProperty(5) { insetAmount() }
        styleWins
            .assertProperty(2) { layout.elementsOf(this).size }
            .assertProperty(MeasuredAnywhere) { layout.elementsOf(this).first() }
            .assertProperty(7) { insetAmount() }

        includeWinners = false
        awaitIdle()

        modifierWins
            .assertProperty(7) { insetAmount() }
            .assertProperty(MeasuredAnywhere) { layout.elementsOf(this).last() }
        styleWins
            .assertProperty(5) { insetAmount() }
            .assertProperty(MeasuredAnywhere) { layout.elementsOf(this).last() }
    }

    @Test
    fun reorderedLayoutNodesReachComponent() = runComposeSwingTest {
        var reversed by mutableStateOf(false)
        val first = stylePropertyOf<Int> { Inset(it, "first") }
        val second = stylePropertyOf<Int> { Inset(it, "second") }
        setContent {
            SwingNode(factory = { JPanel(InsetLayout()) }) {
                SwingNode(
                    factory = { DeclaredLayoutLabel() },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            if (reversed) {
                                second.provide(2)
                                first.provide(1)
                            } else {
                                first.provide(1)
                                second.provide(2)
                            }
                        },
                )
            }
        }
        val label = onNodeOfType<DeclaredLayoutLabel>().fetch()
        assertEquals(listOf(1, 2), label.declared.map { (it as InsetNode).amount })
        val original = label.declared.toList()

        reversed = true
        awaitIdle()

        assertEquals(listOf(2, 1), label.declared.map { (it as InsetNode).amount })
        assertEquals(original.reversed(), label.declared)
    }

    /** Cleanup follows retained records when the first update failed after attachment. */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun failedFirstUpdateReleasesParentAndListenerDeclarations(dispose: Boolean) = runComposeSwingTest {
        var phase by mutableStateOf(0)
        val events = ArrayList<String>()
        val failure = IllegalArgumentException("First layout update failed")
        val property = stylePropertyOf<Unit> { FirstUpdateFailingLayout(events, failure) }
        val layout = InsetLayout()
        var mounted by mutableStateOf(true)
        setContent {
            ParentlessMountHost(layout = layout, mounted = mounted) {
                SwingNode(
                    factory = { DeclaredLayoutLabel() },
                    modifier = SwingModifier.styleable(PlainProbe) { if (phase == 1) property.provide(Unit) },
                )
            }
        }
        awaitIdle()
        val label = onNodeOfType<DeclaredLayoutLabel>().fetch()
        phase = 1
        assertSame(failure, assertFailsWith<IllegalArgumentException> { awaitIdle() })
        assertEquals(1, layout.elementsOf(label).size)

        if (dispose) mounted = false else phase = 2
        awaitIdle()

        assertEquals(listOf("attach", "update", "detach"), events)
        assertEquals(emptyList(), layout.elementsOf(label))
        assertEquals(emptyList(), label.declared)
    }

    @ParameterizedTest
    @MethodSource("siblingFailures")
    fun layoutRemovalSurvivesSiblingFailure(
        replacementKey: String,
        attachFailure: IllegalArgumentException?,
        updateFailure: IllegalArgumentException?,
        remainingAmounts: List<Int>,
    ) = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val failure = checkNotNull(attachFailure ?: updateFailure)
        val layout = InsetLayout()
        val second =
            stylePropertyOf<Boolean> { fails ->
                if (fails) {
                    FailingLayoutElement(replacementKey, 3, attachFailure, updateFailure)
                } else {
                    StandingLayoutElement("B", 2)
                }
            }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            if (!changed) StandingLayoutAProperty.provide(Unit)
                            second.provide(changed)
                        },
                )
            }
        }
        val label = onNodeWithText("styled").fetch<JLabel>()
        val departing = layout.elementsOf(label).map { it as FailureLayoutNode }
        assertEquals(listOf(1, 2), departing.map { it.amount })

        changed = true
        assertSame(failure, assertFailsWith<IllegalArgumentException> { awaitIdle() })

        assertEquals(remainingAmounts, layout.elementsOf(label).map { (it as FailureLayoutNode).amount })
        departing.forEach { node ->
            assertFailsWith<IllegalStateException>("a departed node stays detached") { node.component }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("removals")
    fun removedLayoutLeavesParent(declare: (present: () -> Boolean) -> SwingModifier) = runComposeSwingTest {
        var present by mutableStateOf(true)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(factory = { DeclaredLayoutLabel("styled") }, modifier = declare { present })
            }
        }
        var node: InsetNode? = null
        onNodeWithText("styled").assertProperty(1) {
            layout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .also {
                    node =
                        it
                }.amount
        }
        onNodeOfType<DeclaredLayoutLabel>().assertProperty(1) { declared.size }

        present = false
        awaitIdle()

        onNodeWithText("styled")
            .assertProperty(emptyList<ParentLayoutElement>(), "the parent is declared to without the element") {
                layout.elementsOf(this)
            }
        onNodeOfType<DeclaredLayoutLabel>().assertProperty(emptyList()) { declared }
        assertFailsWith<IllegalStateException>("a detached node has no component") { checkNotNull(node).component }

        present = true
        awaitIdle()

        onNodeWithText("styled").assertProperty(1, "it declares again") {
            layout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .amount
        }
    }

    @Test
    fun aPropertyOnlyStyleCanAddAndRemoveLayout() = runComposeSwingTest {
        var inset by mutableStateOf(false)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            foreground(Color.MAGENTA)
                            if (inset) InsetProperty.provide(4)
                        },
                )
            }
        }

        val label = onNodeOfType<JLabel>()
        label.assertProperty(emptyList()) { layout.elementsOf(this) }
        inset = true
        awaitIdle()
        label.assertProperty(4) {
            layout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .amount
        }

        inset = false
        awaitIdle()
        label.assertProperty(emptyList()) { layout.elementsOf(this) }
    }

    @Test
    fun removedStyleClearsPlainLayout() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        val layout = InsetLayout()
        val property = stylePropertyOf<Unit> { MeasuredAnywhere }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("plain") },
                    modifier =
                        if (styled) {
                            SwingModifier.styleable(PlainProbe) { property.provide(Unit) }
                        } else {
                            SwingModifier
                        },
                )
            }
        }
        onNodeWithText("plain").assertProperty(listOf(MeasuredAnywhere)) { layout.elementsOf(this) }

        styled = false
        awaitIdle()

        onNodeWithText("plain").assertProperty(emptyList<ParentLayoutElement>()) { layout.elementsOf(this) }
    }

    @Test
    fun aModifierUpdateThatChangesKeysAndDropsAStyleDeclaresWithoutTheStyleLayoutElements() = runComposeSwingTest {
        var dropped by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { MeasuringHost() },
                modifier =
                    SwingModifier.testTag(MEASURING_HOST_TAG).styleable {
                        provideNestedStyle(StyledMarks) { StyledMarkProperty.provide("styled") }
                    },
            ) {
                Label(
                    "a",
                    modifier =
                        if (dropped) {
                            SwingModifier.mark("own", slot = 6)
                        } else {
                            SwingModifier.mark("own", slot = 5).styleable { applyNestedStyle(StyledMarks) }
                        },
                )
            }
        }
        val host = hostOf()
        val label = host.components.single()
        assertEquals(listOf("own", "styled"), host.recording.tagsOf(label))

        dropped = true
        awaitIdle()

        assertEquals(listOf("own"), host.recording.tagsOf(label))
    }

    companion object {
        @JvmStatic
        fun siblingFailures(): List<Arguments> {
            val failure = IllegalArgumentException("Layout failed")
            return listOf(
                Arguments.of("C", failure, null, emptyList<Int>()),
                Arguments.of("B", null, failure, listOf(3)),
            )
        }

        private fun case(
            name: String,
            declare: (present: () -> Boolean) -> SwingModifier,
        ): Arguments = Arguments.of(Named.of(name, declare))

        @JvmStatic
        fun removals(): List<Arguments> = listOf(
            case("the style stops setting it") { present ->
                SwingModifier.styleable(PlainProbe) { if (present()) InsetProperty.provide(1) }
            },
            case("the style leaves the modifier") { present ->
                if (present()) SwingModifier.styleable(PlainProbe) { InsetProperty.provide(1) } else SwingModifier
            },
            case("the style leaves as the modifier's keys change") { present ->
                SwingModifier.key(present()).then(
                    if (present()) SwingModifier.styleable(PlainProbe) { InsetProperty.provide(1) } else SwingModifier,
                )
            },
        )

        @JvmStatic
        fun changedAmounts(): List<Arguments> = listOf(
            Arguments.of(Named.of("a changed amount", 2)),
            Arguments.of(Named.of("a removed element", null)),
        )
    }
}

@Composable
private fun StyledLabel(
    text: String,
    amount: Int?,
) {
    SwingNode(
        factory = { JLabel() },
        modifier = SwingModifier.styleable(PlainProbe) { amount?.let { InsetProperty.provide(it) } },
        update = { set(text) { this.text = it } },
    )
}

@Composable
private fun ParentlessMountHost(
    layout: LayoutManager,
    mounted: Boolean,
    content: @Composable () -> Unit,
) {
    val current = rememberUpdatedState(content)
    SwingNode(
        factory = { ParentlessMountPanel() },
        update = {
            set(layout) { this.layout = it }
            set(mounted) { if (it) mount(current) else dispose() }
        },
        onRelease = { dispose() },
    )
}

private class ParentlessMountPanel :
    JPanel(),
    DisposableHandle {
    private var mount: DisposableHandle? = null

    fun mount(content: State<@Composable () -> Unit>) {
        if (mount == null) mount = setContent { content.value() }
    }

    override fun dispose() {
        mount?.dispose()
        mount = null
    }
}

private data class StandingLayoutElement(
    override val key: String,
    val amount: Int,
) : ParentLayoutNodeElement<FailureLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("key" to key, "amount" to amount)

    override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

    override fun create(): FailureLayoutNode = FailureLayoutNode(amount)

    override fun update(node: FailureLayoutNode) = Unit
}

private data class FailingLayoutElement(
    override val key: String,
    val amount: Int,
    val attachFailure: IllegalArgumentException? = null,
    val updateFailure: IllegalArgumentException? = null,
) : ParentLayoutNodeElement<FailureLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "key" to key,
            "amount" to amount,
            "attachFailure" to attachFailure,
            "updateFailure" to updateFailure,
        )

    override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

    override fun create(): FailureLayoutNode = FailureLayoutNode(amount, attachFailure)

    override fun update(node: FailureLayoutNode) {
        updateFailure?.let { throw it }
    }
}

private class FailureLayoutNode(
    val amount: Int,
    private val attachFailure: IllegalArgumentException? = null,
) : ParentLayoutNode() {
    override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

    override fun onAttach() {
        attachFailure?.let { throw it }
    }
}

private class FirstUpdateFailingLayout(
    private val events: MutableList<String>,
    private val failure: IllegalArgumentException,
) : ParentLayoutNodeElement<FirstUpdateFailingLayout.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("events" to events, "failure" to failure)

    override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

    override fun create(): Node = Node(events)

    override fun update(node: Node) {
        events += "update"
        throw failure
    }

    override fun equals(other: Any?): Boolean = other is FirstUpdateFailingLayout && events === other.events

    override fun hashCode(): Int = System.identityHashCode(events)

    class Node(
        private val events: MutableList<String>,
    ) : ParentLayoutNode() {
        override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

        override fun onAttach() {
            events += "attach"
        }

        override fun onDetach() {
            events += "detach"
        }
    }
}

/** The key of the nested style that gives a descendant a layout element of its own key. */
private val StyledMarks = NestedStyleKey<ComponentStyleScope>("StyledMarks")

/** Declares `Mark(value, 2)`, the layout element a style contributes. */
private val StandingLayoutAProperty = stylePropertyOf<Unit> { StandingLayoutElement("A", 1) }
private val StyledMarkProperty = stylePropertyOf<String> { Mark(it, 2, false, MeasuringProtocol) }

private const val MEASURING_HOST_TAG = ""

private val MeasuringProtocol: ParentProtocol<Container> = MeasurementLayoutManager.parentProtocol("measuring parent")

/** A declaration to the measuring parent, replaced by the next one of its [slot]. */
private data class Mark(
    val tag: String,
    val slot: Any,
    override val inheritable: Boolean,
    val protocol: ParentProtocol<Container>,
) : ParentLayoutElement {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "tag" to tag,
            "slot" to slot,
            "inheritable" to inheritable,
            "protocol" to protocol,
        )

    override val parentProtocol: ParentProtocol<*> get() = protocol

    override val key: Any get() = slot
}

/** A container whose layout records each child's declaration. */
private class MeasuringHost(
    val recording: RecordingMeasurementLayout = RecordingMeasurementLayout(FlowLayout()),
) : JPanel(recording)

private fun RecordingMeasurementLayout.tagsOf(component: Component): List<String> =
    elementsOf(component).map { (it as Mark).tag }

private fun SwingModifier.mark(
    tag: String,
    slot: Int = 1,
): SwingModifier = this then Mark(tag, slot, inheritable = false, MeasuringProtocol)

private fun ComposeSwingTest.hostOf(): MeasuringHost =
    onAllNodesOfType<MeasuringHost>().filterToOne(hasTestTag(MEASURING_HOST_TAG)).fetch()
