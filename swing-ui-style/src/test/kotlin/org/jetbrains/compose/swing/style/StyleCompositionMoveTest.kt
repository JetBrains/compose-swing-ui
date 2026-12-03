// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import io.mockk.mockk
import kotlinx.coroutines.DisposableHandle
import org.jetbrains.compose.swing.NestedContentHost
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.menu.Menu
import org.jetbrains.compose.swing.components.style.Labels
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.VirtualSwingNode
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.SwingMatcher.Companion.hasTestTag
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.FlowLayout
import java.awt.event.MouseListener
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JMenu
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.UIManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

internal class StyleCompositionMoveTest {
    @Test
    fun movedComponentRestoresCapturedValues() = runComposeSwingTest {
        val original = BorderFactory.createLineBorder(Color.RED)
        var styled by mutableStateOf(true)
        var inOuter by mutableStateOf(false)
        val moved =
            movableContentOf {
                SwingNode(
                    factory = {
                        JLabel("X").apply {
                            toolTipText = "built-in"
                            border = original
                        }
                    },
                    modifier =
                        if (styled) {
                            SwingModifier.styleable(TestNodeKind) {
                                toolTip("hint")
                                emptyBorder(8)
                            }
                        } else {
                            SwingModifier
                        },
                )
            }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        inOuter = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("hint", "the style should apply after the move") { toolTipText }

        styled = false
        awaitIdle()
        onNodeOfType<JLabel>()
            .assertProperty("built-in", "removing the style should restore the tooltip it carried") { toolTipText }
            .assertProperty(true, "removing the style should restore the border it carried") { border === original }
    }

    @Test
    fun aStyledComponentMovedToAnotherCompositionKeepsObservingThroughBothKindsOfDeclaration() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        var hosted by mutableStateOf(true)
        val watched = mutableIntStateOf(0)
        var propertyObserved = -1
        var layoutObserved = -1
        val property =
            stylePropertyOf<Unit> { ObservingElement({ watched.intValue.also { propertyObserved = it } }, {}, {}) }
        val layoutProperty =
            stylePropertyOf<Unit> { ObservingLayoutElement({ watched.intValue.also { layoutObserved = it } }, {}, {}) }
        val modifier =
            SwingModifier.styleable(PlainProbe) {
                property.provide(Unit)
                layoutProperty.provide(Unit)
            }
        val moved = movableContentOf { Label("moved", modifier = modifier) }
        nestedContent({ inOuter }, moved) { hosted }
        awaitIdle()
        inOuter = true
        awaitIdle()
        hosted = false
        awaitIdle()
        watched.intValue++
        awaitIdle()

        assertEquals(listOf(1, 1), listOf(propertyObserved, layoutObserved), "both keep observing in their new place")
    }

    @Test
    fun anAttachThatFailsOnMoveInterruptsTheAttachmentAndNothingIsRolledBack() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        val listener = mockk<MouseListener>(relaxed = true)
        val attachFailures =
            AttachFailures { component ->
                assertEquals(1, component.mouseListeners.count { it === listener }, "the earlier listener reattached")
            }
        val failing = stylePropertyOf { value: String -> FailingAttachElement(value, attachFailures) }
        val moved =
            movableContentOf {
                SwingNode(
                    factory = { StyleProbe("leaf") },
                    modifier =
                        SwingModifier
                            .mouseListener(listener)
                            .styleable(PlainProbe) { failing.provide("v0") },
                )
            }
        nestedContent({ inOuter }, moved)
        awaitIdle()

        val leaf = onProbe("leaf")
        leaf.assertProperty(1) { mouseListeners.count { it === listener } }
        val movingComponent = leaf.fetch()

        attachFailures.armed = true
        inOuter = true
        val failure = assertFailsWith<IllegalStateException> { awaitIdle() }

        // Recorded rule (parked-nodes-and-the-applier-index-space.md, "Rejected alternatives", line 231): the throw
        // interrupts the attachment and nothing is rolled back, so the deferred index-space check reports the child
        // still awaiting attachment.
        assertTrue("still awaiting attachment" in failure.message.orEmpty(), failure.message)
        assertEquals(1, movingComponent.mouseListeners.count { it === listener }, "the failed move is not rolled back")
    }

    @Test
    fun aStyleChangeAfterAnAttachFailedOnMoveSurfacesTheFailureAndKeepsTheShownValues() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        var declared by mutableStateOf("v0")
        var declaresFirst by mutableStateOf(true)
        val attachFailures = AttachFailures()
        val failing = stylePropertyOf { value: String -> FailingAttachElement(value, attachFailures) }
        val moved =
            movableContentOf {
                SwingNode(
                    factory = { StyleProbe("leaf") },
                    modifier =
                        SwingModifier
                            .property(FirstDescriptor, "mod")
                            .styleable(PlainProbe) {
                                if (declaresFirst) ProbeFirst.provide(declared)
                                failing.provide(declared)
                                ProbeSecond.provide(declared)
                            },
                )
            }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        val probe = onProbe("leaf").assertProperty("v0") { first }.fetch()

        attachFailures.armed = true
        inOuter = true
        assertFailsWith<IllegalStateException> { awaitIdle() }
        assertEquals("own", probe.first)

        declared = "v1"
        assertFailsWith<IllegalStateException> { awaitIdle() }
        assertEquals("own", probe.first)

        declaresFirst = false
        assertFailsWith<IllegalStateException> { awaitIdle() }
        assertEquals("own", probe.first)
    }

    private fun ComposeSwingTest.nestedContent(
        inOuter: () -> Boolean,
        moved: @Composable () -> Unit,
        hosted: () -> Boolean = { true },
    ) {
        setContent {
            val context = rememberCompositionContext()
            if (hosted()) {
                NestedContentHost(layout = RecordingMeasurementLayout(FlowLayout()), parent = context) {
                    if (!inOuter()) moved()
                }
            }
            SwingNode(factory = { JPanel(RecordingMeasurementLayout(FlowLayout())) }) {
                if (inOuter()) moved()
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun removedStyleRestoresModifierAfterMove(dropsWholeStyle: Boolean) = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        var declared by mutableStateOf(true)
        val moved =
            movableContentOf {
                SwingNode(
                    factory = { StyleProbe("leaf") },
                    modifier =
                        SwingModifier
                            .property(FirstDescriptor, "mod")
                            .styleable(PlainProbe) {
                                if (declared || !dropsWholeStyle) ProbeSecond.provide("s2")
                                if (declared) ProbeFirst.provide("styled")
                            },
                )
            }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        onProbe("leaf").assertProperty("styled") { first }.assertProperty("s2") { second }

        inOuter = true
        declared = false
        awaitIdle()
        onProbe("leaf")
            .assertProperty("mod") { first }
            .assertProperty(if (dropsWholeStyle) PROBE_OWN_VALUE else "s2") { second }
    }

    @Test
    fun aStylePropertyMovedToAnotherCompositionKeepsTheTextEditedAfterInstallation() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        var declaredText by mutableStateOf("declared")
        val initialText = stylePropertyOf(::InstalledTextElement)
        val moved =
            movableContentOf {
                Label("own", modifier = SwingModifier.styleable(PlainProbe) { initialText.provide(declaredText) })
            }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("declared") { text }
        onNodeOfType<JLabel>().fetch().text = "edited"
        onNodeOfType<JLabel>().assertProperty("edited") { text }

        inOuter = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("edited") { text }

        declaredText = "changed"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("changed") { text }
    }

    @Test
    fun droppingTooltipDeclarationsAfterMovingShowsTheEarlierValueThenTheOriginal() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        var earlier by mutableStateOf(true)
        var later by mutableStateOf(true)
        val tooltip = stylePropertyOf(ComponentProperties.toolTipText)
        val moved =
            movableContentOf {
                SwingNode(
                    factory = { JLabel("original").apply { toolTipText = "own tooltip" } },
                    modifier =
                        SwingModifier
                            .styleable(PlainProbe) { if (earlier) tooltip.provide("earlier") }
                            .styleable(PlainProbe) { if (later) tooltip.provide("later") },
                )
            }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("later") { toolTipText }

        inOuter = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("later") { toolTipText }

        later = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("earlier") { toolTipText }

        earlier = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("own tooltip") { toolTipText }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun providedTooltipDetachesOnceOnMove(replaced: Boolean) = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        var declared by mutableStateOf(true)
        val events = ArrayList<String>()
        val tooltip =
            stylePropertyOf<String> { value ->
                if (value == "second") TooltipFromTextElement(value) else LifecycleTooltipElement(value, events)
            }
        val moved =
            movableContentOf {
                SwingNode(
                    factory = {
                        JLabel("original").apply {
                            toolTipText = "original"
                        }
                    },
                    modifier = SwingModifier.styleable(NestedProbe, SwingStyle),
                )
            }
        setContent {
            val context = rememberCompositionContext()
            NestedContentHost(parent = context) {
                ProbeContainer(null, style = {
                    provideNestedStyle(Probes) { tooltip.provide(if (replaced) "first" else "provided") }
                }) { if (!inOuter) moved() }
            }
            ProbeContainer(null, style = {
                if (replaced) provideNestedStyle(Probes) { if (declared) tooltip.provide("second") }
            }) { if (inOuter) moved() }
        }
        awaitIdle()
        onNodeOfType<JLabel>()
            .assertProperty(if (replaced) "first" else "provided") { toolTipText }
        assertEquals(listOf("attach"), events)
        inOuter = true
        awaitIdle()
        onNodeOfType<JLabel>()
            .assertProperty(if (replaced) "second" else "original") { toolTipText }
        assertEquals(listOf("attach", "detach"), events)
        if (replaced) {
            declared = false
            awaitIdle()
            onNodeOfType<JLabel>()
                .assertProperty("original") { toolTipText }
            assertEquals(listOf("attach", "detach"), events)
        }
    }

    @Test
    fun aStatefulStyleDelegateSurvivesAMoveWhenALaterNodeSuppliesItsInputOnAttach() = runComposeSwingTest {
        var inOuter by mutableStateOf(false)
        val input = mutableStateOf<String?>(null)
        val created = ArrayList<SwingModifier.Node>()
        val tooltip = stylePropertyOf<String> { CreationTooltipElement(it, created) }
        val supplier =
            object : SwingModifier.ComponentNode<JLabel>() {
                override fun onAttach() {
                    input.value = "supplied"
                }

                override fun onDetach() {
                    input.value = null
                }
            }
        val moved =
            movableContentOf {
                SwingNode(
                    factory = { JLabel("original") },
                    modifier =
                        SwingModifier.styleable(TestNodeKind) { input.value?.let { tooltip.provide(it) } } then
                            SupplierElement(supplier),
                )
            }
        nestedContent({ inOuter }, moved)
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("supplied") { toolTipText }
        assertEquals(1, created.size)

        inOuter = true
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("supplied") { toolTipText }
        assertEquals(1, created.size, "the delegate instance survives the move")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("movedComponents")
    fun <C : JComponent> styledContentMovedToAnotherCompositionResolvesWithItsNewParent(
        node: @Composable () -> Unit,
        host: @Composable (CompositionContext, String, @Composable () -> Unit) -> Unit,
        find: ComposeSwingTest.() -> SwingNodeInteraction<C>,
        text: (C) -> String?,
    ) = runComposeSwingTest {
        var inFirst by mutableStateOf(true)
        val moved = movableContentOf { node() }
        setContent {
            val context = rememberCompositionContext()
            host(context, "first") { if (inFirst) moved() }
            host(context, "second") { if (!inFirst) moved() }
        }

        find().assertProperty("first") { text(this) }
        val changes = mutableListOf<String?>()
        val leaf = find().fetch()
        leaf.addPropertyChangeListener("text") { changes += text(leaf) }

        inFirst = false
        awaitIdle()
        find().assertProperty("second") { text(this) }
        assertEquals<List<String?>>(listOf("own", "second"), changes)
    }

    @Test
    fun movedSubtreeFollowsNewAncestors() = runComposeSwingTest {
        var underFirst by mutableStateOf(true)
        setContent {
            val moved =
                remember {
                    movableContentOf {
                        ProbeContainer(
                            null,
                            style = SwingStyle,
                        ) { ProbeLeaf("leaf", style = SwingStyle, kind = NestedProbe) }
                    }
                }
            ProbeContainer(null, style = SwingStyle) {
                ProbeContainer(null, style = {
                    provideNestedStyle(Probes) {
                        ProbeFirst.provide("first parent")
                        ProbeSecond.provide("first parent")
                    }
                }) { if (underFirst) VirtualSwingNode { moved() } }
                ProbeContainer(null, style = { provideNestedStyle(Probes) { ProbeFirst.provide("second parent") } }) {
                    if (!underFirst) VirtualSwingNode { moved() }
                }
            }
        }
        lateinit var original: StyleProbe
        val leaf = onProbe("leaf")
        leaf.assertProperty("first parent") {
            original = this
            first
        }
        leaf.assertProperty("first parent") { second }

        underFirst = false
        awaitIdle()

        onProbe("leaf")
            .assertProperty(true) { this === original }
            .assertProperty("second parent") { first }
            .assertProperty(PROBE_OWN_VALUE) { second }
    }

    @Test
    fun anUnstyledLabelMovedUnderAProviderTakesItsStyleAndRestoresMovedOut() = runComposeSwingTest {
        var underProvider by mutableStateOf(false)
        setContent {
            val moved =
                remember {
                    movableContentOf {
                        Panel(style = { provideNestedStyle(Labels) { foreground(Color.GREEN) } }) { Label("moved") }
                    }
                }
            Panel(style = { provideNestedStyle(Labels) { background(Color.RED) } }) { if (underProvider) moved() }
            Panel { if (!underProvider) moved() }
        }
        val original = UIManager.getColor("Label.background")
        onNodeWithText("moved").assertProperty(original) { background }.assertProperty(Color.GREEN) { foreground }
        val label = onNodeWithText("moved").fetch()

        underProvider = true
        awaitIdle()
        onNodeWithText("moved").assertProperty(Color.RED) { background }.assertProperty(Color.GREEN) { foreground }
        assertSame(label, onNodeWithText("moved").fetch())

        underProvider = false
        awaitIdle()
        onNodeWithText("moved").assertProperty(original) { background }.assertProperty(Color.GREEN) { foreground }
        assertSame(label, onNodeWithText("moved").fetch())
    }

    // The test's subject is one component handed to a second node after the first removed it, so it keeps handing in
    // the component it built.
    @Suppress("SwingNodeFactoryReusesComponent")
    @Test
    fun removedLeafRestoresBeforeReuse() = runComposeSwingTest {
        val leaf = StyleProbe("leaf")
        var present by mutableStateOf(true)
        var underSecond by mutableStateOf(false)
        setContent {
            ProbeContainer(null, style = { provideNestedStyle(Probes) { ProbeFirst.provide("provided") } }) {
                if (present) {
                    SwingNode(factory = { leaf }, modifier = SwingModifier.styleable(NestedProbe, SwingStyle))
                }
            }
            ProbeContainer(null, style = { provideNestedStyle(Probes) { ProbeFirst.provide("second provider") } }) {
                if (underSecond) {
                    SwingNode(factory = { leaf }, modifier = SwingModifier.styleable(NestedProbe, SwingStyle))
                }
            }
        }
        onProbe("leaf").assertProperty("provided") { first }

        present = false
        awaitIdle()

        assertEquals("own", leaf.first)

        underSecond = true
        awaitIdle()

        onProbe("leaf").assertProperty("second provider") { first }
    }

    companion object {
        @JvmStatic
        fun movedComponents(): List<Arguments> {
            val labelKind =
                probeKind {
                    LabelText.provide("default")
                    applyNestedStyle(Probes)
                }
            val menuKind =
                probeKind {
                    MenuText.provide("default")
                    applyNestedStyle(Probes)
                }
            val labelNode: @Composable () -> Unit = {
                SwingNode(factory = { JLabel("own") }, modifier = SwingModifier.styleable(labelKind, SwingStyle))
            }
            val menuNode: @Composable () -> Unit = {
                Menu("own", modifier = SwingModifier.testTag("leaf").styleable(menuKind, SwingStyle))
            }
            val labelHost: @Composable (CompositionContext, String, @Composable () -> Unit) -> Unit =
                { context, value, content ->
                    NestedContentHost(parent = context) {
                        ProbeContainer(null, style = { provideNestedStyle(Probes) { LabelText.provide(value) } }) {
                            content()
                        }
                    }
                }
            val menuHost: @Composable (CompositionContext, String, @Composable () -> Unit) -> Unit =
                { context, value, content ->
                    NestedMenuHost(context) { MenuParent(value, content) }
                }
            val findLabel: ComposeSwingTest.() -> SwingNodeInteraction<JLabel> = { onNodeOfType<JLabel>() }
            val findMenu: ComposeSwingTest.() -> SwingNodeInteraction<JMenu> = {
                onAllNodesOfType<JMenu>().filterToOne(hasTestTag("leaf"))
            }
            val labelText: (JLabel) -> String? = { it.text }
            val menuText: (JMenu) -> String? = { it.text }
            return listOf(
                Arguments.of(Named.of("label", labelNode), labelHost, findLabel, labelText),
                Arguments.of(Named.of("menu", menuNode), menuHost, findMenu, menuText),
            )
        }
    }
}

private data class TooltipFromTextElement(
    private val value: String,
) : SwingModifier.NodeElement<JLabel, TooltipFromTextElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = "toolTipText"

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.toolTipText = value
    }

    class Node : SwingModifier.ComponentNode<JLabel>() {
        private var captured: String? = null

        override fun onAttach() {
            captured = component.text
        }

        override fun onDetach() {
            component.toolTipText = captured
        }
    }
}

private data class InstalledTextElement(
    private val value: String,
) : SwingModifier.NodeElement<JLabel, InstalledTextElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = "text"

    override val restores: RestorePolicy get() = RestorePolicy.None

    override fun create(): Node = Node()

    override fun update(node: Node) = node.apply(value)

    class Node : SwingModifier.ComponentNode<JLabel>() {
        private var installed: String? = null

        fun apply(value: String) {
            if (installed != value) {
                component.text = value
                installed = value
            }
        }
    }
}

private val MenuText =
    stylePropertyOf(
        ComponentPropertyDescriptor<JMenu, String?>(
            "text",
            { it.text },
            { component, value -> component.text = value },
        ),
    )

private class NestedMenuPanel : JPanel() {
    private var mountedUnder: CompositionContext? = null
    private var mount: DisposableHandle? = null

    fun mount(
        under: CompositionContext,
        content: State<@Composable () -> Unit>,
    ) {
        if (under === mountedUnder) return
        mount?.dispose()
        mountedUnder = under
        mount = JPopupMenu().setContent(parent = under) { content.value() }
    }

    fun release() {
        mount?.dispose()
        mount = null
    }
}

@Composable
private fun NestedMenuHost(
    parent: CompositionContext,
    content: @Composable () -> Unit,
) {
    val current = rememberUpdatedState(content)
    SwingNode(
        factory = { NestedMenuPanel() },
        update = { set(parent) { mount(it, current) } },
        onRelease = { release() },
    )
}

@Composable
private fun MenuParent(
    value: String,
    content: @Composable () -> Unit,
) {
    Menu(
        "",
        modifier =
            SwingModifier.styleable(PlainProbeContainer) { provideNestedStyle(Probes) { MenuText.provide(value) } },
    ) {
        content()
    }
}

private data class LifecycleTooltipElement(
    private val value: String,
    private val events: MutableList<String>,
) : SwingModifier.NodeElement<JLabel, LifecycleTooltipElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = "toolTipText"

    override fun create(): Node = Node(events)

    override fun update(node: Node) {
        node.component.toolTipText = value
    }

    class Node(
        private val events: MutableList<String>,
    ) : SwingModifier.ComponentNode<JLabel>() {
        private var captured: String? = null

        override fun onAttach() {
            captured = component.toolTipText
            events += "attach"
        }

        override fun onDetach() {
            component.toolTipText = captured
            events += "detach"
        }
    }
}

private data class FailingAttachElement(
    private val value: String,
    private val failures: AttachFailures,
) : SwingModifier.NodeElement<StyleProbe, FailingAttachElement.Node>() {
    override val targetType: Class<StyleProbe> get() = StyleProbe::class.java

    override val name: String get() = "failingReattach"

    override fun create(): Node = Node(failures)

    override fun update(node: Node) = Unit

    class Node(
        private val failures: AttachFailures,
    ) : SwingModifier.ComponentNode<StyleProbe>() {
        override fun onAttach() {
            if (failures.armed) {
                failures.beforeFailure(component)
                error("boom on attach #${++failures.count}")
            }
        }
    }
}

private class AttachFailures(
    val beforeFailure: (StyleProbe) -> Unit = {},
) {
    var armed = false
    var count = 0
}

private data class CreationTooltipElement(
    private val value: String,
    private val created: MutableList<SwingModifier.Node>,
) : SwingModifier.NodeElement<JLabel, CreationTooltipElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = "toolTipText"

    override fun create(): Node = Node().also { created += it }

    override fun update(node: Node) {
        node.component.toolTipText = value
    }

    class Node : SwingModifier.ComponentNode<JLabel>() {
        private var captured: String? = null

        override fun onAttach() {
            captured = component.toolTipText
        }

        override fun onDetach() {
            component.toolTipText = captured
        }
    }
}

private data class SupplierElement(
    private val node: SwingModifier.ComponentNode<JLabel>,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val name: String get() = "supplier"

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override fun create(): SwingModifier.ComponentNode<JLabel> = node

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}
