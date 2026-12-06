// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.components.style.iconTextGap
import org.jetbrains.compose.swing.core.OnDemandComposition
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.InsetProtocol
import org.jetbrains.compose.swing.node.MeasuredAnywhere
import org.jetbrains.compose.swing.node.MeasuringParent
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.VirtualSwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import java.awt.Component
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.milliseconds

/** Animation behavior when a restyle fails or is superseded. */
class StyleAnimationRetryAfterFailedRestyleTest {
    @Test
    fun anAnimatedRetryStartsFromTheValueTheFailedRestyleLeftOnScreen() = runComposeSwingTest {
        val leftByCompanion = 40
        var phase by mutableStateOf(0)
        setContent {
            LayeredPane {
                Label(
                    "positioned",
                    style = {
                        CompanionX.provide(if (phase == 0) 0 else leftByCompanion)
                        Guard.provide(phase)
                        when (phase) {
                            0 -> x(0)
                            1 -> x(MANY_STARS)
                            else -> animate(tween(RAMP_MILLIS, easing = LinearEasing)) { x(0) }
                        }
                    },
                )
            }
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>()
        label.assertProperty(0, "the settled style puts the label at its declared x") { x }

        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { phase = 1 }
            awaitIdle()
        }
        label.assertProperty(leftByCompanion, "the companion write landed before the guard failed") { x }

        mainClock.autoAdvance = false
        phase = 2
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)

        label.assertProperty(true, "the retry animates from the shown x toward 0 instead of snapping to 0") {
            x in 1 until leftByCompanion
        }
    }

    @Test
    fun aValidRestyleAfterARefusedStyleSetsItsTargetWithoutAnimation() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        setContent {
            Label(
                "swatch",
                style = {
                    if (phase == 0) {
                        foreground(Color.RED)
                    } else {
                        animate(tween(RAMP_MILLIS)) { foreground(Color.BLUE) }
                        if (phase == 1) ButtonOnlyProperty.provide(Unit)
                    }
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.RED) { foreground }

        mainClock.autoAdvance = false
        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { phase = 1 }
            awaitIdle()
        }
        label.assertProperty(Color.RED) { foreground }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(Color.RED) { foreground }

        Snapshot.withMutableSnapshot { phase = 2 }
        awaitIdle()

        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aRefusedLayoutOnlyRestyleDoesNotAnimate() = runComposeSwingTest {
        var restyle by mutableStateOf(false)
        val layoutProperty = stylePropertyOf<Unit> { MeasuredAnywhere }
        val refusal = IllegalStateException("The measuring parent refused the declaration")
        val layout =
            object : RecordingMeasurementLayout() {
                override fun declareComponentLayout(
                    component: Component,
                    parentData: Any?,
                    elements: List<ParentLayoutElement>,
                ) {
                    if (MeasuredAnywhere in elements) throw refusal
                    super.declareComponentLayout(component, parentData, elements)
                }
            }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                Label(
                    "styled",
                    style = {
                        if (restyle) {
                            animate(tween(RAMP_MILLIS, easing = LinearEasing)) { iconTextGap(100) }
                            layoutProperty.provide(Unit)
                        } else {
                            iconTextGap(0)
                        }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(0) { iconTextGap }

        mainClock.autoAdvance = false
        val failure =
            assertFailsWith<IllegalStateException> {
                Snapshot.withMutableSnapshot { restyle = true }
                awaitIdle()
            }
        assertSame(refusal, failure)
        label.assertProperty(0) { iconTextGap }

        val end = mainClock.currentTime + (RAMP_MILLIS * 2).milliseconds
        while (mainClock.currentTime < end) {
            mainClock.advanceTimeByFrame()
            label.assertProperty(0) { iconTextGap }
        }
    }

    @Test
    fun aRefusedRestyleStopsTheRunningAnimationAtTheShownValue() = runComposeSwingTest {
        var target by mutableStateOf(Color.RED)
        var provideButtonOnly by mutableStateOf(false)
        val spec = tween<Float>(RAMP_MILLIS, easing = LinearEasing)
        setContent {
            Label(
                "swatch",
                style = {
                    animate(spec) { foreground(target) }
                    if (provideButtonOnly) ButtonOnlyProperty.provide(Unit)
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.RED) { foreground }

        mainClock.autoAdvance = false
        target = Color.BLUE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        var shown: Color? = null
        label.assertProperty(true, "the tween is in progress") {
            val current = foreground
            shown = current
            current != Color.RED && current != Color.BLUE
        }

        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { provideButtonOnly = true }
            awaitIdle()
        }
        label.assertProperty(shown) { foreground }
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(shown) { foreground }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(shown) { foreground }

        Snapshot.withMutableSnapshot { provideButtonOnly = false }
        awaitIdle()

        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aValidAnimatedLayoutAppliesAfterARefusedPlainLayout() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        val layout = RecordingMeasurementLayout()
        val refused = LayoutMark("refused", InsetProtocol)
        val accepted = LayoutMark("accepted", MeasuringParent)
        val layoutProperty = stylePropertyOf<LayoutMark> { it }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                Label(
                    "styled",
                    style = {
                        when (phase) {
                            1 -> layoutProperty.provide(refused)
                            2 -> animate(tween(RAMP_MILLIS)) { layoutProperty.provide(accepted) }
                            else -> Unit
                        }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(emptyList(), layout.elementsOf(label))

        mainClock.autoAdvance = false
        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { phase = 1 }
            awaitIdle()
        }
        assertEquals(emptyList(), layout.elementsOf(label))

        Snapshot.withMutableSnapshot { phase = 2 }
        awaitIdle()

        assertEquals(listOf(accepted), layout.elementsOf(label))
    }

    @Test
    fun anUnchangedSiblingLayoutDoesNotRepublishTheOldValueBeforeAnAnimatedRetry() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        val initial = LayoutMark("initial", MeasuringParent)
        val rejected = LayoutMark("rejected", MeasuringParent)
        val accepted = LayoutMark("accepted", MeasuringParent)
        val refusal = IllegalStateException("layout refused")
        val layoutProperty = stylePropertyOf<LayoutMark> { it }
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
            SwingNode(factory = { JPanel(layout) }) {
                Label(
                    "styled",
                    modifier = SwingModifier.styleable { foreground(if (phase == 2) Color.BLUE else Color.RED) },
                    style = {
                        when (phase) {
                            0 -> layoutProperty.provide(initial)
                            1 -> layoutProperty.provide(rejected)
                            else -> animate(tween(RAMP_MILLIS)) { layoutProperty.provide(accepted) }
                        }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(listOf(initial)) { layout.elementsOf(this) }
        layout.declarations.clear()

        mainClock.autoAdvance = false
        val failure =
            assertFailsWith<IllegalStateException> {
                Snapshot.withMutableSnapshot { phase = 1 }
                awaitIdle()
            }
        assertSame(refusal, failure)

        Snapshot.withMutableSnapshot { phase = 2 }
        awaitIdle()

        label.assertProperty(listOf(accepted)) { layout.elementsOf(this) }
        assertEquals(listOf(listOf(rejected), listOf(accepted)), layout.declarations.map { it.elements })
    }

    @Test
    fun aRefusedCombinedLayoutDiscardsBothSiblingAnimations() = runComposeSwingTest {
        var restyle by mutableStateOf(false)
        val group = LayoutMark("group", MeasuringParent)
        val updatedGroup = group.copy(tag = "updated group")
        val first = group.copy(tag = "first", key = "first")
        val second = group.copy(tag = "second", key = "second")
        val rejected = listOf(updatedGroup, first, second)
        val refusal = IllegalStateException("combined layout refused")
        val layoutProperty = stylePropertyOf<LayoutMark> { it }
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
        lateinit var parentContext: CompositionContext
        setContent { parentContext = rememberCompositionContext() }
        val composition =
            OnDemandComposition(parentContext) {
                val next = restyle
                SwingNode(factory = { JPanel(layout) }) {
                    VirtualSwingNode(if (next) updatedGroup else group) {
                        val modifier =
                            SwingModifier
                                .styleable {
                                    animate(tween(RAMP_MILLIS)) { foreground(if (next) Color.BLUE else Color.RED) }
                                    if (next) layoutProperty.provide(first)
                                }.styleable {
                                    animate(tween(RAMP_MILLIS)) { background(if (next) Color.WHITE else Color.BLACK) }
                                    if (next) layoutProperty.provide(second)
                                }
                        SwingNode(factory = ::JLabel, modifier = modifier)
                    }
                }
            }
        try {
            val panel = composition.recompose {} as JPanel
            val label = panel.components.single() as JLabel
            assertEquals(listOf(group), layout.elementsOf(label))
            assertEquals(Color.RED, label.foreground)
            assertEquals(Color.BLACK, label.background)

            mainClock.autoAdvance = false
            val failure = assertFailsWith<IllegalStateException> { composition.recompose { restyle = true } }
            assertSame(refusal, generateSequence<Throwable>(failure) { it.cause }.last())
            assertEquals(listOf(group), layout.elementsOf(label))
            assertEquals(Color.RED, label.foreground)
            assertEquals(Color.BLACK, label.background)

            mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
            assertEquals(Color.RED, label.foreground)
            assertEquals(Color.BLACK, label.background)
        } finally {
            composition.dispose()
        }
    }

    @Test
    fun aDelegateRemovedByARefusalStaysDetachedThroughAnAnimatedRetry() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        val events = mutableListOf<String>()
        val record: (String) -> Unit = { events += it }
        val delegateProperty = stylePropertyOf<SwingModifier.NodeElement<*, *>> { it }
        setContent {
            Label(
                "styled",
                style = {
                    when (phase) {
                        0 -> {
                            delegateProperty.provide(TrackingDelegate("first", record))
                        }

                        1 -> {
                            delegateProperty.provide(ButtonOnly)
                        }

                        else -> {
                            animate(tween(RAMP_MILLIS)) {
                                delegateProperty.provide(TrackingDelegate("retry", record))
                            }
                        }
                    }
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("first") { name }
        assertEquals(listOf("first attached"), events)

        mainClock.autoAdvance = false
        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { phase = 1 }
            awaitIdle()
        }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(null) { name }
        assertEquals(listOf("first attached", "first detached"), events)

        Snapshot.withMutableSnapshot { phase = 2 }
        awaitIdle()
        label.assertProperty("retry") { name }

        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty("retry") { name }
        assertEquals(listOf("first attached", "first detached", "retry attached"), events)
    }

    @Test
    fun aRestyleSupersededInTheSamePassKeepsTheRunningAnimation() = runComposeSwingTest {
        var target by mutableStateOf(Color.RED)
        var trigger by mutableStateOf(false)
        val resolvedTargets = mutableListOf<Color>()
        val triggerProperty =
            ComponentPropertyDescriptor<JPanel, Boolean>(
                "trigger",
                read = { false },
                write = { _, value ->
                    if (value) {
                        Snapshot.withMutableSnapshot { target = Color.GREEN }
                        Snapshot.withMutableSnapshot { target = Color.BLUE }
                    }
                },
            )
        val style =
            SwingStyle<LabelStyleScope> {
                val color = target
                resolvedTargets += color
                animate(tween(RAMP_MILLIS, easing = LinearEasing)) { foreground(color) }
            }
        setContent {
            SwingNode(factory = ::JPanel, modifier = SwingModifier.property(triggerProperty, trigger)) {
                Label("swatch", style = style)
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.RED) { foreground }

        mainClock.autoAdvance = false
        target = Color.BLUE
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        var shown: Color? = null
        label.assertProperty(true, "the tween is in progress") {
            val current = foreground
            shown = current
            current != Color.RED && current != Color.BLUE
        }
        resolvedTargets.clear()

        trigger = true
        mainClock.advanceTimeByFrame()
        awaitIdle()

        assertEquals(listOf(Color.BLUE), resolvedTargets)
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the tween continues through another intermediate color") {
            val next = foreground
            next != shown && next != Color.BLUE
        }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        mainClock.advanceTimeByFrame()
        label.assertProperty(Color.BLUE, "the tween reaches its target on the original schedule") { foreground }
    }

    private data class LayoutMark(
        val tag: String,
        override val parentProtocol: ParentProtocol<*>,
        override val key: Any = LayoutMark::class.java,
    ) : ParentLayoutElement {
        override val declaredValues: Map<String, Any?> get() = mapOf("tag" to tag, "protocol" to parentProtocol)
    }

    private data class TrackingDelegate(
        val tag: String,
        val record: (String) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override val key: Any get() = "tracked"
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "name"
        override val declaredValues: Map<String, Any?> get() = mapOf(name to tag)

        override fun create(): SwingModifier.ComponentNode<JLabel> = object : SwingModifier.ComponentNode<JLabel>() {
            private var originalName: String? = null

            override fun onAttach() {
                originalName = component.name
                record("$tag attached")
            }

            override fun onDetach() {
                component.name = originalName
                record("$tag detached")
            }
        }

        override fun update(node: SwingModifier.ComponentNode<JLabel>) {
            node.component.name = tag
        }
    }

    private data object ButtonOnly : SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
        override val key: Any get() = "tracked"
        override val targetType: Class<JButton> get() = JButton::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit
    }

    private companion object {
        val ButtonOnlyProperty = stylePropertyOf<Unit> { ButtonOnly }

        val CompanionX =
            stylePropertyOf(
                ComponentPropertyDescriptor<Component, Int>(
                    "companionX",
                    read = { it.x },
                    write = { component, value -> component.setLocation(value, component.y) },
                ),
            )

        val Guard =
            stylePropertyOf(
                ComponentPropertyDescriptor<Component, Int>(
                    "guard",
                    read = { 0 },
                    write = { _, value -> check(value != 1) { "The guard refused phase $value" } },
                ),
            )
    }
}
