// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.fixtures.style.StyleableFixture
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.parentProtocolOf
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.layout.layoutConstraint
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.rawSwingTests
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onChild
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.FlowLayout
import java.awt.event.MouseAdapter
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

internal class StyleNodeTest {
    @Test
    fun declaringAStyleDoesNotOwnItsStatesRememberLifecycle() {
        val state = mockk<RememberObserver>(relaxed = true)
        val kind = SwingStyleKind<ComponentStyleScope, RememberObserver>({ base, _ -> base })
        runComposeSwingTest {
            var shown by mutableStateOf(true)
            setContent {
                if (shown) {
                    Label(text = "", modifier = SwingModifier.styleable(kind, state, SwingStyle))
                }
            }
            verify(exactly = 0) { state.onRemembered() }
            verify(exactly = 0) { state.onForgotten() }
            verify(exactly = 0) { state.onAbandoned() }

            shown = false
            awaitIdle()
            verify(exactly = 0) { state.onRemembered() }
            verify(exactly = 0) { state.onForgotten() }
            verify(exactly = 0) { state.onAbandoned() }
        }
        verify(exactly = 0) { state.onRemembered() }
        verify(exactly = 0) { state.onForgotten() }
        verify(exactly = 0) { state.onAbandoned() }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedElements")
    fun stylePropertyRejectsUnsupportedElements(element: SwingModifier.Element) {
        val property = stylePropertyOf<Unit> { element }
        assertFailsWith<IllegalArgumentException> {
            runComposeSwingTest {
                setContent {
                    Label(text = "", modifier = SwingModifier.styleable(PlainProbe) { property.provide(Unit) })
                }
            }
        }
    }

    @Test
    fun styleRejectsDualRoleElementEvenWhenReplacedBySameKey() {
        val property = stylePropertyOf<NodeOnlyElement> { it }
        val replacement = NodeOnlyElement()
        assertFailsWith<IllegalArgumentException> {
            runComposeSwingTest {
                setContent {
                    Label(
                        text = "",
                        modifier =
                            SwingModifier.styleable(PlainProbe) {
                                property.provide(DualRoleElement)
                                property.provide(replacement)
                            },
                    )
                }
            }
        }
    }

    @Test
    fun theKindlessStyleOffersJComponentPropertiesAndProvidesNestedStyles() = runComposeSwingTest {
        setContent {
            Panel(
                modifier =
                    SwingModifier.testTag("container").styleable {
                        toolTip("container")
                        provideNestedStyle(Probes) { LabelToolTip.provide("nested") }
                    },
            ) {
                Label(text = "", modifier = SwingModifier.styleable(NestedProbe, SwingStyle))
            }
        }
        onNodeWithTag("container").assertIsOfType<JPanel>().assertProperty("container") { toolTipText }
        onNodeOfType<JLabel>().assertProperty("nested") { toolTipText }
    }

    // The style is rejected on the first attach, so the component is never in the tree for the harness to find.
    @Suppress("SwingNodeFactoryReusesComponent")
    @Test
    fun theKindlessStyleRejectsANonJComponentBeforeWritingProperties() = runComposeSwingTest {
        val target = object : Component() {}.apply { background = Color.BLUE }
        assertFailsWith<IllegalArgumentException> {
            setContent {
                SwingNode(factory = { target }, modifier = SwingModifier.styleable { background(Color.RED) })
            }
        }
        assertEquals(Color.BLUE, target.background)
    }

    @Test
    fun aRejectedKindlessStyleProvidesNothingToAnExistingChild() {
        // An apply-phase throw leaves the composition unusable, so the harness teardown fails on the dead slot table.
        // The outcomes are recorded inside the run, right after the rejection surfaces, and asserted outside it, so
        // only the teardown failure is absorbed.
        var targetBackground: Color? = null
        var childTip: String? = null
        var childTipAfter: String? = null
        var before: List<Unit> = emptyList()
        val resolutions = ArrayList<Unit>()
        assertFailsWith<ArrayIndexOutOfBoundsException> {
            runComposeSwingTest {
                var rejected by mutableStateOf(false)
                setContent {
                    SwingNode(
                        factory = {
                            object : Container() {
                                init {
                                    super.setBackground(Color.BLUE)
                                    targetBackground = background
                                }

                                override fun setBackground(color: Color?) {
                                    super.setBackground(color)
                                    targetBackground = background
                                }
                            }
                        },
                        modifier =
                            if (rejected) {
                                SwingModifier.styleable {
                                    background(Color.RED)
                                    provideNestedStyle(Probes) { LabelToolTip.provide("rejected") }
                                }
                            } else {
                                SwingModifier.styleable(PlainProbe) {}
                            },
                    ) {
                        Label(text = "", modifier = SwingModifier.styleable(NestedProbe) { resolutions += Unit })
                    }
                }
                val child = onNodeOfType<JLabel>().fetch()
                before = resolutions.toList()
                childTip = child.toolTipText

                rejected = true
                assertFailsWith<IllegalArgumentException> { awaitIdle() }

                childTipAfter = child.toolTipText
            }
        }
        assertEquals(Color.BLUE, targetBackground)
        assertEquals(childTip, childTipAfter, "the child receives no rejected nested style")
        assertEquals(before, resolutions, "a rejected provider must not provide or restyle its child")
    }

    @Test
    fun anExplicitKindStylesANonJComponent() = runComposeSwingTest {
        var target: Component? = null
        setContent {
            SwingNode(
                factory = { object : Component() {}.also { target = it } },
                modifier = SwingModifier.styleable(PlainProbe) { background(Color.RED) },
            )
        }
        assertEquals(Color.RED, target?.background)
    }

    @Test
    fun switchingANonJComponentFromAKindToTheKindlessStyleFails() {
        var target: Component? = null
        assertFailsWith<IllegalArgumentException> {
            runComposeSwingTest {
                var custom by mutableStateOf(true)
                setContent {
                    SwingNode(
                        factory = { object : Component() {}.apply { background = Color.RED } },
                        modifier =
                            if (custom) {
                                SwingModifier.styleable(PlainProbe) { background(Color.RED) }
                            } else {
                                SwingModifier.styleable { background(Color.BLUE) }
                            },
                    )
                }
                target = onRoot().onChild().fetch<Component>()
                custom = false
                awaitIdle()
            }
        }
        assertEquals(Color.RED, target?.background)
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
    fun styleableModifiersKeepOrderAndRestoreEarlierProperties() = runComposeSwingTest {
        var includeFirst by mutableStateOf(true)
        var includeOrdinary by mutableStateOf(true)
        var includeLast by mutableStateOf(true)
        val firstStyle =
            SwingStyle<ProbeScope> {
                ProbeFirst.provide("style A")
                ProbeSecond.provide("A only")
            }
        val lastStyle =
            SwingStyle<ProbeScope> {
                ProbeFirst.provide("style C")
                ProbeThird.provide("C only")
            }
        setContent {
            val modifier =
                (if (includeFirst) SwingModifier.styleable(PlainProbe, firstStyle) else SwingModifier)
                    .then(
                        if (includeOrdinary) {
                            SwingModifier.property(FirstDescriptor, "ordinary modifier")
                        } else {
                            SwingModifier
                        },
                    ).then(if (includeLast) SwingModifier.styleable(PlainProbe, lastStyle) else SwingModifier)
            SwingNode(factory = { StyleProbe("target") }, modifier = modifier)
        }
        onNodeOfType<StyleProbe>()
            .assertProperty("style C") { first }
            .assertProperty("A only") { second }
            .assertProperty("C only") { third }

        includeLast = false
        awaitIdle()
        onNodeOfType<StyleProbe>()
            .assertProperty("ordinary modifier") { first }
            .assertProperty("A only") { second }
            .assertProperty(PROBE_OWN_VALUE) { third }

        includeOrdinary = false
        awaitIdle()
        onNodeOfType<StyleProbe>().assertProperty("style A") { first }

        includeFirst = false
        awaitIdle()
        onNodeOfType<StyleProbe>()
            .assertProperty(PROBE_OWN_VALUE) { first }
            .assertProperty(PROBE_OWN_VALUE) { second }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("combinedStyles")
    fun aCombinedStyleRunsItsPartsInOrderAndAChangedPartRestyles(case: CombinedStyleCase) = runComposeSwingTest {
        var last by mutableStateOf("last")
        val leading =
            SwingStyle<ProbeScope> {
                ProbeFirst.provide("first")
                ProbeSecond.provide("first only")
            }
        setContent {
            val trailing = SwingStyle<ProbeScope> { ProbeFirst.provide(last) }
            SwingNode(
                factory = { StyleProbe() },
                modifier = SwingModifier.styleable(PlainProbe, case.combine(leading, trailing)),
            )
        }
        onNodeOfType<StyleProbe>()
            .assertProperty(case.expectedFirst("last")) { first }
            .assertProperty("first only") { second }

        last = "changed"
        awaitIdle()
        onNodeOfType<StyleProbe>()
            .assertProperty(case.expectedFirst("changed")) { first }
            .assertProperty("first only") { second }
    }

    @Test
    fun twoStylesBothApplyAfterAllComponentsOnce() = runComposeSwingTest {
        setContent {
            ProbeContainer(
                null,
                {
                    provideNestedStyle(AllComponents) {
                        ProbeThird.provide("all")
                        ProbeFourth.provide("all")
                    }
                },
            ) {
                SwingNode(
                    factory = { StyleProbe("leaf") },
                    modifier =
                        SwingModifier
                            .styleable(PlainProbe) {
                                ProbeFirst.provide("first")
                                ProbeThird.provide("first only")
                            }.styleable(PlainProbe) {
                                ProbeFirst.provide("second")
                                ProbeSecond.provide("second only")
                            },
                )
            }
        }
        onProbe("leaf")
            .assertProperty("second") { first }
            .assertProperty("second only") { second }
            .assertProperty("first only", "AllComponents runs before the first declaration only") { third }
            .assertProperty("all", "a kind that applies no key receives AllComponents") { fourth }
    }

    @ParameterizedTest(name = "removes declaration {0}")
    @ValueSource(ints = [0, 1, 2])
    fun removingAStyleDeclarationRestoresTheLastSurvivingWriter(removed: Int) = runComposeSwingTest {
        var absentNow: Int? by mutableStateOf(null)
        val sharedValues = listOf("style A", "style B", "style C")
        val ownValues = listOf("A only", "B only", "C only")
        val styles =
            listOf(ProbeSecond, ProbeThird, ProbeFourth).mapIndexed { index, own ->
                SwingStyle<ProbeScope> {
                    ProbeFirst.provide(sharedValues[index])
                    own.provide(ownValues[index])
                }
            }
        setContent {
            val declared = styles.filterIndexed { index, _ -> index != absentNow }
            SwingNode(
                factory = { StyleProbe() },
                modifier =
                    declared.fold<SwingStyle<ProbeScope>, SwingModifier>(SwingModifier) { modifier, style ->
                        modifier.styleable(PlainProbe, style)
                    },
            )
        }

        fun assertDeclared(absent: Int?) {
            val survivors = styles.indices.filter { it != absent }

            fun own(index: Int) = if (index == absent) PROBE_OWN_VALUE else ownValues[index]
            onNodeOfType<StyleProbe>()
                .assertProperty(sharedValues[survivors.last()]) { first }
                .assertProperty(own(0)) { second }
                .assertProperty(own(1)) { third }
                .assertProperty(own(2)) { fourth }
        }

        assertDeclared(absent = null)
        absentNow = removed
        awaitIdle()
        assertDeclared(absent = removed)
        absentNow = null
        awaitIdle()
        assertDeclared(absent = null)
    }

    @Test
    fun buttonModifierStyleAndTypedStyleApplyInOrder() = runComposeSwingTest {
        var typedBackground by mutableStateOf(false)
        setContent {
            Button(
                "button",
                onClick = {},
                modifier = SwingModifier.styleable { background(Color.RED) },
                style = {
                    toolTip("typed style")
                    if (typedBackground) background(Color.BLUE)
                },
            )
        }
        onNodeOfType<JButton>()
            .assertProperty("typed style") { toolTipText }
            .assertProperty(Color.RED) { background }
        typedBackground = true
        awaitIdle()
        onNodeOfType<JButton>().assertProperty(Color.BLUE) { background }
        typedBackground = false
        awaitIdle()
        onNodeOfType<JButton>().assertProperty(Color.RED) { background }
    }

    @Test
    fun aChangingStyleAndARepeatedOtherKeyRemainValidAcrossRecompositions() = runComposeSwingTest {
        var tip by mutableStateOf("first")
        setContent {
            val current = tip
            Label(
                text = "",
                modifier =
                    SwingModifier
                        .testTag("first")
                        .testTag("last")
                        .styleable(PlainProbe) { LabelToolTip.provide(current) },
            )
        }
        onNodeWithTag("last").assertIsOfType<JLabel>().assertProperty("first") { toolTipText }
        tip = "second"
        awaitIdle()
        onNodeWithTag("last").assertIsOfType<JLabel>().assertProperty("second") { toolTipText }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aNodeObservingStateStopsWhenItsStyleStopsSettingIt(inParentLayout: Boolean) = runComposeSwingTest {
        var present by mutableStateOf(true)
        val watched = mutableIntStateOf(0)
        var changes = 0
        var detaches = 0
        val observing =
            stylePropertyOf<Unit> {
                if (inParentLayout) {
                    ObservingLayoutElement(watched::intValue, { detaches++ }) { changes++ }
                } else {
                    ObservingElement(watched::intValue, { detaches++ }) { changes++ }
                }
            }
        setContent {
            SwingNode(factory = { JPanel(RecordingMeasurementLayout(FlowLayout())) }) {
                Label(
                    text = "",
                    modifier = SwingModifier.styleable(PlainProbe) { if (present) observing.provide(Unit) },
                )
            }
        }
        watched.intValue = 1
        awaitIdle()
        assertEquals(1, changes, "the node hears a change while the style sets it")

        present = false
        awaitIdle()
        assertEquals(1, detaches, "the node leaves with the value")

        watched.intValue = 2
        awaitIdle()
        assertEquals(1, changes, "a node that left hears no change")

        present = true
        awaitIdle()
        watched.intValue = 3
        awaitIdle()
        assertEquals(2, changes, "a value set again observes again")
    }

    @Test
    fun anUnstyledComponentOfAThirdPartyNestingKindRunsNoDefault() = runComposeSwingTest {
        var defaultRuns = 0
        val kind =
            nestingStyleKind<ProbeScope, Unit>(
                { base, _ -> object : ProbeScope, ComponentStyleScope by base {} },
            ) {
                defaultRuns++
                applyNestedStyle(Probes)
            }
        setContent {
            SwingNode(factory = { StyleProbe() }, modifier = SwingModifier.styleable(kind, SwingStyle))
        }
        assertEquals(0, defaultRuns, "nothing above provides, so the default is not run")
    }

    /** A way to combine two styles, and the first property it leaves for the second style's [String] value. */
    sealed class CombinedStyleCase(
        val combine: (SwingStyle<ProbeScope>, SwingStyle<ProbeScope>) -> SwingStyle<ProbeScope>,
        val expectedFirst: (String) -> String,
    ) {
        data object Then : CombinedStyleCase({ a, b -> a then b }, { it })

        data object EmptyPartsDropped : CombinedStyleCase(
            { a, b -> SwingStyle(SwingStyle, a, SwingStyle, b) then SwingStyle },
            { it },
        )

        data object ApplyAfterOwnWrite : CombinedStyleCase(
            { a, b ->
                SwingStyle {
                    apply(a)
                    ProbeFirst.provide(PROBE_OWN_VALUE)
                    apply(b)
                }
            },
            { it },
        )

        data object OwnWriteAfterApply : CombinedStyleCase(
            { a, b ->
                SwingStyle {
                    apply(a)
                    apply(b)
                    ProbeFirst.provide(PROBE_OWN_VALUE)
                }
            },
            { PROBE_OWN_VALUE },
        )
    }

    @ParameterizedTest
    @MethodSource("replayedStyles")
    fun aReplayWritesOnlyLaterEntriesThatHoldWhatTheElementHolds(
        declare: (SwingModifier) -> SwingModifier,
        background: Color,
        foreground: Color,
        laterStyleStands: Boolean,
    ) = runComposeSwingTest {
        setContent { Label("x", modifier = declare(SwingModifier.then(BackgroundWriter()))) }
        val label = onNodeOfType<JLabel>().fetch()
        awaitIdle()
        if (laterStyleStands) assertEquals(Color.BLUE, label.background, "the later style stands")
        label.background = Color.GREEN
        label.foreground = Color.GREEN

        label.putClientProperty("shared", "changed")

        assertEquals(background, label.background)
        assertEquals(foreground, label.foreground)
    }

    @Test
    fun aReplayedStyleAddsItsHeldPropertiesAndOverwritesToTheSharedFootprint() = runComposeSwingTest {
        val nameWrites = mutableListOf<String?>()
        val foregroundWrites = mutableListOf<Color?>()
        val opaqueWrites = mutableListOf<Boolean>()
        val toolTipWrites = mutableListOf<String?>()
        val modifier =
            NameWriter("modifier", mutableListOf(), rewriteOn = listOf("enabled"))
                .styleable {
                    StyledName.provide("styled")
                    StyledForegroundAndOpaque.provide(Color.RED)
                }.property(ComponentProperties.foreground, Color.BLUE)
                .property(Opaque, true)
                .property(ComponentProperties.toolTipText, "later")
        setContent {
            SwingNode(
                factory = {
                    object : JLabel() {
                        override fun setName(name: String?) {
                            nameWrites += name
                            super.setName(name)
                        }

                        override fun setForeground(fg: Color?) {
                            foregroundWrites += fg
                            super.setForeground(fg)
                        }

                        override fun setOpaque(isOpaque: Boolean) {
                            opaqueWrites += isOpaque
                            super.setOpaque(isOpaque)
                        }

                        override fun setToolTipText(text: String?) {
                            toolTipWrites += text
                            super.setToolTipText(text)
                        }
                    }
                },
                modifier = modifier,
            )
        }
        val child = onNodeOfType<JLabel>()
        child.assertProperty("styled") { name }
        child.assertProperty(Color.BLUE) { foreground }
        child.assertProperty(true) { isOpaque }
        nameWrites.clear()
        foregroundWrites.clear()
        opaqueWrites.clear()
        toolTipWrites.clear()

        child.fetch().isEnabled = false
        awaitIdle()

        child.assertProperty("styled") { name }
        child.assertProperty(Color.BLUE) { foreground }
        child.assertProperty(true) { isOpaque }
        assertEquals(listOf<String?>("modifier", "styled"), nameWrites)
        assertEquals(emptyList(), foregroundWrites)
        assertEquals(emptyList(), opaqueWrites)
        assertEquals(emptyList(), toolTipWrites)
    }

    companion object {
        @JvmStatic
        fun combinedStyles(): List<CombinedStyleCase> = listOf(
            CombinedStyleCase.Then,
            CombinedStyleCase.EmptyPartsDropped,
            CombinedStyleCase.ApplyAfterOwnWrite,
            CombinedStyleCase.OwnWriteAfterApply,
        )

        @JvmStatic
        fun replayedStyles(): List<Arguments> {
            fun row(
                name: String,
                background: Color,
                foreground: Color,
                laterStyleStands: Boolean = false,
                declare: (SwingModifier) -> SwingModifier,
            ) = Arguments.of(Named.of(name, declare), background, foreground, laterStyleStands)
            return listOf(
                row("laterStyleHoldsElementProperty", Color.BLUE, Color.GREEN, laterStyleStands = true) {
                    it.styleable(TestLabelKind) { background(Color.BLUE) }
                },
                row("laterStyleHoldsOtherProperty", Color.RED, Color.GREEN) {
                    it.styleable(TestLabelKind) { foreground(Color.BLUE) }
                },
                row("overlappingStyleWithCustomElement", Color.BLUE, Color.GREEN) {
                    it.styleable(TestLabelKind) {
                        background(Color.BLUE)
                        ForegroundProperty.provide(Color.RED)
                    }
                },
                row("unrelatedCustomElementHoldsLaterDeclaration", Color.BLUE, Color.GREEN) {
                    it
                        .styleable(TestLabelKind) {
                            background(Color.BLUE)
                            ForegroundProperty.provide(Color.RED)
                        }.then(ForegroundWriter())
                },
                row("styleReadsLocal", Color.BLUE, Color.GREEN) {
                    it.styleable(TestLabelKind) {
                        background(if (LocalShade.currentValue) Color.BLUE else Color.BLACK)
                        ForegroundProperty.provide(Color.RED)
                    }
                },
            )
        }

        @JvmStatic
        fun rejectedElements(): List<Arguments> = listOf(
            Arguments.of(Named.of("additive element", AdditiveElement)),
            Arguments.of(Named.of("component and parent layout element", DualRoleElement)),
        )
    }

    @TestFactory
    fun styleableRawSwing() = StyleableFixture.rawSwingTests()

    @TestFactory
    fun styleableCounts() = StyleableFixture.countTests()
}

private object AdditiveElement : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val additive: Boolean get() = true

    override fun create(): SwingModifier.ComponentNode<Component> = object : SwingModifier.ComponentNode<Component>() {}

    override fun update(node: SwingModifier.ComponentNode<Component>) = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = 1
}

private open class NodeOnlyElement : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): SwingModifier.ComponentNode<Component> = object : SwingModifier.ComponentNode<Component>() {}

    override fun update(node: SwingModifier.ComponentNode<Component>) = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = 1
}

private object DualRoleElement : NodeOnlyElement(), ParentLayoutElement {
    override val parentProtocol: ParentProtocol<*> = parentProtocolOf<Container>("dual role") { true }

    override val key: Any get() = NodeOnlyElement::class.java

    override val additive: Boolean get() = false

    override val inheritable: Boolean get() = false
}

private val LocalShade = compositionLocalOf { true }

private val ForegroundProperty = stylePropertyOf<Color> { ForegroundElement(it) }

private class ForegroundWriter : SwingModifier.NodeElement<JLabel, ForegroundWriter.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = setOf("foreground")

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.foreground = Color.RED
    }

    override fun equals(other: Any?): Boolean = other is ForegroundWriter

    override fun hashCode(): Int = ForegroundWriter::class.hashCode()

    class Node : SwingModifier.ComponentNode<JLabel>() {
        private var original: Color? = null

        override fun onAttach() {
            original = component.foreground
        }

        override fun onDetach() {
            component.foreground = original
        }
    }
}

private class ForegroundElement(
    private val color: Color,
) : SwingModifier.NodeElement<JLabel, ForegroundElement.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("color" to color)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = setOf("foreground")

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.foreground = color
    }

    override fun equals(other: Any?): Boolean = other is ForegroundElement && other.color == color

    override fun hashCode(): Int = color.hashCode()

    class Node : SwingModifier.ComponentNode<JLabel>() {
        private var original: Color? = null

        override fun onAttach() {
            original = component.foreground
        }

        override fun onDetach() {
            component.foreground = original
        }
    }
}

private class BackgroundWriter : SwingModifier.NodeElement<JLabel, BackgroundWriter.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val rewriteOn: List<String> get() = listOf("shared")

    override val heldProperties: Set<String> get() = setOf("background")

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.background = Color.RED
    }

    override fun equals(other: Any?): Boolean = other is BackgroundWriter

    override fun hashCode(): Int = BackgroundWriter::class.hashCode()

    class Node : SwingModifier.ComponentNode<JLabel>() {
        private var original: Color? = null

        override fun onAttach() {
            original = component.background
        }

        override fun onDetach() {
            component.background = original
        }
    }
}

/** A lightweight AWT component, which no Swing style can target. */
private class AwtOnlyComponent : Component()

private val NameProperty =
    ComponentPropertyDescriptor<JLabel, String?>(
        name = "name",
        read = { it.name },
        write = { label, value -> label.name = value },
    )

private val StyledName = stylePropertyOf(NameProperty)

private val StyledForegroundAndOpaque = stylePropertyOf(::ForegroundOpaqueWriter)

private data class ForegroundOpaqueWriter(
    private val color: Color,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val name: String get() = ComponentProperties.foreground.name

    override val declaredValues get() = mapOf("color" to color)

    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>>
        get() = listOf(ComponentProperties.foreground, Opaque)

    // The write sets opaque to the value a label starts with, so no read around it shows that it lands there.
    override val heldProperties: Set<String> get() = setOf(ComponentProperties.foreground.name, Opaque.name)

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        node.component.foreground = color
        node.component.isOpaque = false
    }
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
