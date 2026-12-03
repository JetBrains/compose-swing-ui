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
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.key
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.BorderLayout
import java.awt.Component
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

    @Test
    fun aNodeReplacingAStyleSeesNoDetachedLayoutDelegateInTheParentsRecord() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        val layout = InsetLayout()
        val seen = mutableListOf<List<ParentLayoutElement>>()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("replaced") },
                    modifier =
                        if (styled) {
                            SwingModifier.styleable(PlainProbe) { InsetProperty.provide(1) }
                        } else {
                            SwingModifier then ReadingElement { seen += layout.elementsOf(it) }
                        },
                )
            }
        }
        awaitIdle()
        val label = onNodeWithText("replaced").fetch<JLabel>()
        assertEquals(1, layout.elementsOf(label).filterIsInstance<InsetNode>().size)

        styled = false
        awaitIdle()

        assertEquals(1, seen.size)
        assertTrue(seen.single().isEmpty(), "the replacing node reads ${seen.single()}")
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
    fun aLayoutValueAfterAStyleWithoutANodeUpdatesTheExistingNode() = runComposeSwingTest {
        var amount by mutableStateOf<Int?>(1)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier =
                        SwingModifier
                            .styleable(PlainProbe, SwingStyle)
                            .styleable(PlainProbe) { amount?.let { InsetProperty.provide(it) } },
                )
            }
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

    @ParameterizedTest(name = "keepStylePosition = {0}")
    @ValueSource(booleans = [false, true])
    fun multipleStylesComposeParentLayoutKeysAndRestoreRemainingNodes(keepStylePosition: Boolean) =
        runComposeSwingTest {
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

            fun styleModifier(
                style: SwingStyle<ProbeScope>,
                included: Boolean,
            ): SwingModifier = when {
                included -> SwingModifier.styleable(PlainProbe, style)
                keepStylePosition -> SwingModifier.styleable(PlainProbe, SwingStyle)
                else -> SwingModifier
            }

            setContent {
                SwingNode(factory = { JPanel(layout) }) {
                    val modifier =
                        styleModifier(first, includeFirst)
                            .testTag("styled")
                            .then(styleModifier(later, includeLater))
                    SwingNode(factory = { JLabel("styled") }, modifier = modifier)
                }
            }
            val label = onNodeWithTag("styled")
            val child = label.fetch()

            fun nodes(component: Component) = layout.elementsOf(component).filterIsInstance<InsetNode>()

            val originalSameKeyNode = nodes(child).single { it.amount == 1 }
            val firstOnlyNode = nodes(child).single { it.amount == 10 }
            label.assertProperty(listOf(1, 10)) { nodes(this).map { it.amount }.sorted() }

            includeLater = true
            awaitIdle()
            label.assertProperty(listOf(2, 10, 20)) { nodes(this).map { it.amount }.sorted() }
            assertSame(firstOnlyNode, nodes(child).single { it.amount == 10 })

            includeLater = false
            awaitIdle()
            label.assertProperty(listOf(1, 10)) { nodes(this).map { it.amount }.sorted() }
            assertSame(originalSameKeyNode, nodes(child).single { it.amount == 1 })
            assertSame(firstOnlyNode, nodes(child).single { it.amount == 10 })

            includeLater = true
            awaitIdle()
            val laterSameKeyNode = nodes(child).single { it.amount == 2 }
            val laterOnlyNode = nodes(child).single { it.amount == 20 }
            includeFirst = false
            awaitIdle()
            label.assertProperty(listOf(2, 20)) { nodes(this).map { it.amount }.sorted() }
            assertSame(laterSameKeyNode, nodes(child).single { it.amount == 2 })
            assertSame(laterOnlyNode, nodes(child).single { it.amount == 20 })
        }

    @Test
    fun styleLayoutOverridesModifier() = runComposeSwingTest {
        var amount by mutableStateOf<Int?>(7)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier =
                        SwingModifier then Inset(5) then MeasuredAnywhere then
                            SwingModifier.styleable(PlainProbe) { amount?.let { InsetProperty.provide(it) } },
                )
            }
        }
        onNodeWithText("styled")
            .assertProperty(2) { layout.elementsOf(this).size }
            .assertProperty(MeasuredAnywhere) { layout.elementsOf(this).first() }
            .assertProperty(7) {
                layout
                    .elementsOf(this)
                    .filterIsInstance<InsetNode>()
                    .single()
                    .amount
            }

        amount = null
        awaitIdle()

        onNodeWithText("styled")
            .assertProperty(5) {
                layout
                    .elementsOf(this)
                    .filterIsInstance<InsetNode>()
                    .single()
                    .amount
            }.assertProperty(MeasuredAnywhere) { layout.elementsOf(this).last() }
    }

    @Test
    fun movingALayoutNodeBeforeAStyleLetsTheStyleWin() = runComposeSwingTest {
        var moved by mutableStateOf(false)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val styled = SwingModifier.styleable(PlainProbe) { InsetProperty.provide(7) }
                val ordinary = SwingModifier then Inset(5)
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = if (moved) ordinary then styled else styled then ordinary,
                )
            }
        }
        onNodeWithText("styled").assertProperty(5) {
            layout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .amount
        }

        moved = true
        awaitIdle()

        onNodeWithText("styled").assertProperty(listOf(7)) {
            layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount }
        }
    }

    @Test
    fun reorderedLayoutNodesReachComponentAndAFollowingNodeSurvivesEarlierRemoval() = runComposeSwingTest {
        val layout = InsetLayout()
        var phase by mutableStateOf(0)
        val first = stylePropertyOf<Int> { Inset(it, "first") }
        val second = stylePropertyOf<Int> { Inset(it, "second") }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { DeclaredLayoutLabel() },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            if (phase == 1) second.provide(2)
                            first.provide(1)
                            if (phase == 0) second.provide(2)
                        },
                )
            }
        }
        val label = onNodeOfType<DeclaredLayoutLabel>()
        label.assertProperty(listOf(1, 2)) { declared.map { (it as InsetNode).amount } }
        label.assertProperty(listOf(1, 2)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }

        phase = 1
        awaitIdle()

        label.assertProperty(listOf(2, 1)) { declared.map { (it as InsetNode).amount } }
        label.assertProperty(listOf(2, 1)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }

        phase = 2
        awaitIdle()

        label.assertProperty(listOf(1)) { declared.map { (it as InsetNode).amount } }
        label.assertProperty(listOf(1)) { layout.elementsOf(this).filterIsInstance<InsetNode>().map { it.amount } }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun styledLayoutChildrenVisitAttachedPeersAndDetachInReverse(keepStyle: Boolean) = runComposeSwingTest {
        var present by mutableStateOf(true)
        val events = mutableListOf<String>()
        val record: (String) -> Unit = { events += it }
        val first = stylePropertyOf<Int> { LayoutCallbackElement(it, record) }
        val second = stylePropertyOf<Int> { LayoutCallbackElement(it, record) }
        setContent {
            SwingNode(factory = { JPanel(InsetLayout()) }) {
                val modifier =
                    if (present || keepStyle) {
                        SwingModifier.styleable(PlainProbe) {
                            if (!keepStyle || present) {
                                first.provide(1)
                                second.provide(2)
                            }
                        }
                    } else {
                        SwingModifier
                    }
                SwingNode(factory = { JLabel() }, modifier = modifier)
            }
        }
        present = false
        awaitIdle()

        val lastPeers = if (keepStyle) "1" else "1, 2"
        assertEquals(
            listOf("attach 1 [1]", "attach 2 [1, 2]", "detach 2 [1, 2]", "detach 1 [$lastPeers]"),
            events,
        )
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
        val first = stylePropertyOf<Unit> { FailingLayoutElement("A", 1) }
        val second =
            stylePropertyOf<Boolean> { fails ->
                FailingLayoutElement(
                    key = if (fails) replacementKey else "B",
                    amount = 2,
                    attachFailure = if (fails) attachFailure else null,
                    updateFailure = if (fails) updateFailure else null,
                )
            }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            if (!changed) first.provide(Unit)
                            second.provide(changed)
                        },
                )
            }
        }
        onNodeWithText("styled").assertProperty(listOf(1, 2)) {
            layout.elementsOf(this).mapNotNull { (it as? FailureLayoutNode)?.amount }
        }

        changed = true
        assertSame(failure, assertFailsWith<IllegalArgumentException> { awaitIdle() })

        onNodeWithText("styled").assertProperty(remainingAmounts) {
            layout.elementsOf(this).mapNotNull { (it as? FailureLayoutNode)?.amount }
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

    companion object {
        @JvmStatic
        fun siblingFailures(): List<Arguments> {
            val failure = IllegalArgumentException("Layout failed")
            return listOf(
                Arguments.of("C", failure, null, emptyList<Int>()),
                Arguments.of("B", null, failure, listOf(2)),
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

    @Test
    fun aStyleLayoutNodeKeyedDifferentlyThanItsElementIsRefusedAtCreation() {
        val mismatched = stylePropertyOf<Int> { MismatchedInset(it, key = "shared", nodeKey = "node-only") }
        val failure =
            assertFailsWith<IllegalStateException> {
                runComposeSwingTest {
                    setContent {
                        SwingNode(factory = { JPanel(InsetLayout()) }) {
                            SwingNode(
                                factory = { JLabel("styled") },
                                modifier = SwingModifier.styleable(PlainProbe) { mismatched.provide(7) },
                            )
                        }
                    }
                }
            }
        assertTrue("must report the key" in failure.message.orEmpty(), "the refusal names the key its element declares")
    }

    @Test
    fun aStyleLayoutNodeUpdatedInPlaceIsHeldToWhatItsElementDeclares() = runComposeSwingTest {
        val layout = InsetLayout()
        val shifting = stylePropertyOf<Int> { ShiftingInset(it) }
        var amount by mutableStateOf(1)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = SwingModifier.styleable(PlainProbe) { shifting.provide(amount) },
                )
            }
        }

        amount = 2
        val failure = assertFailsWith<IllegalStateException> { awaitIdle() }

        assertTrue(
            failure.message.orEmpty().contains("must declare the parentProtocol and inheritable its element"),
            "the update that left the node declaring otherwise than its element is refused: ${failure.message}",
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

    override fun create(): FailureLayoutNode = FailureLayoutNode(amount, key, attachFailure)

    override fun update(node: FailureLayoutNode) {
        updateFailure?.let { throw it }
    }
}

private class FailureLayoutNode(
    val amount: Int,
    override val key: Any,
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
        override val key: Any get() = FirstUpdateFailingLayout::class.java

        override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

        override fun onAttach() {
            events += "attach"
        }

        override fun onDetach() {
            events += "detach"
        }
    }
}

private data class LayoutCallbackElement(
    override val key: Int,
    private val record: (String) -> Unit,
) : ParentLayoutNodeElement<LayoutCallbackNode>() {
    override val name: String get() = "layoutCallback"

    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol

    override val inheritable: Boolean get() = true

    override fun create(): LayoutCallbackNode = LayoutCallbackNode(key, record)

    override fun update(node: LayoutCallbackNode) = Unit
}

private class LayoutCallbackNode(
    private val id: Int,
    private val record: (String) -> Unit,
) : ParentLayoutNode() {
    override val key: Any get() = id

    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol

    override val inheritable: Boolean get() = true

    override fun onAttach() = recordPeers("attach")

    override fun onDetach() = recordPeers("detach")

    private fun recordPeers(callback: String) {
        val peers =
            buildList {
                visitDeclaredNodes { if (it is LayoutCallbackNode) add(it.id) }
            }
        record("$callback $id $peers")
    }
}

/** A declaration whose node is keyed by [nodeKey], which differs from the [key] the declaration states. */
private data class MismatchedInset(
    val amount: Int,
    override val key: Any,
    val nodeKey: Any,
) : ParentLayoutNodeElement<InsetNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("amount" to amount, "key" to key, "nodeKey" to nodeKey)

    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol

    override val inheritable: Boolean get() = true

    override fun create(): InsetNode = InsetNode(amount, nodeKey)

    override fun update(node: InsetNode) {
        node.amount = amount
    }
}

/** A declaration whose node stops being inheritable the first time the declaration updates it in place. */
private data class ShiftingInset(
    val amount: Int,
) : ParentLayoutNodeElement<ShiftingInsetNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("amount" to amount)

    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol

    override val inheritable: Boolean get() = true

    override fun create(): ShiftingInsetNode = ShiftingInsetNode()

    override fun update(node: ShiftingInsetNode) {
        node.shifted = amount > 1
    }
}

private class ShiftingInsetNode : ParentLayoutNode() {
    var shifted = false

    override val key: Any get() = ShiftingInset::class.java

    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol

    override val inheritable: Boolean get() = !shifted
}

/** A node element whose node runs [read] as it attaches. */
private data class ReadingElement(
    private val read: (JLabel) -> Unit,
) : SwingModifier.NodeElement<JLabel, ReadingElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): Node = Node(read)

    override fun update(node: Node) = Unit

    override val declaredValues: Map<String, Any?> get() = mapOf("read" to read)

    class Node(
        private val read: (JLabel) -> Unit,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() = read(component)
    }
}
