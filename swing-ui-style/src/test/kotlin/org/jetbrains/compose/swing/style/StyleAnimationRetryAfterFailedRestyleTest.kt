// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.components.style.iconTextGap
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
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
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** Animation behavior when a restyle fails or is superseded. */
class StyleAnimationRetryAfterFailedRestyleTest {
    @Test
    fun anAnimatedRetryStartsFromTheValueTheFailedRestyleLeftOnScreen() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        setContent {
            LayeredPane {
                Label(
                    "positioned",
                    style = {
                        when (phase) {
                            0 -> x(0)
                            1 -> x(MANY_STARS)
                            else -> animate(tween(RAMP_MILLIS, easing = LinearEasing)) { x(0) }
                        }
                        Guard.provide(phase)
                    },
                )
            }
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>()
        label.assertProperty(0, "the first style puts the label at its declared x") { x }

        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { phase = 1 }
            awaitIdle()
        }
        label.assertProperty(MANY_STARS, "the x write landed before the guard failed") { x }

        mainClock.autoAdvance = false
        phase = 2
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)

        label.assertProperty(true, "the retry animates from the shown x toward 0 instead of snapping to 0") {
            x in 1 until MANY_STARS
        }
    }

    @Test
    fun aRefusedRestyleWritesNothingAndTheNextValidRestyleSetsItsTargetWithoutAnimation() = runComposeSwingTest {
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
        label.assertProperty(Color.RED, "the refused restyle writes nothing") { foreground }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(Color.RED, "no animation runs after the refusal") { foreground }

        Snapshot.withMutableSnapshot { phase = 2 }
        awaitIdle()

        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aRefusedLayoutRestyleRecoversThroughTheNextValidDeclaration() = runComposeSwingTest {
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

        Snapshot.withMutableSnapshot { restyle = false }
        awaitIdle()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(0, "the valid declaration settles the gap at its target") { iconTextGap }
    }

    @Test
    fun aRefusedRestyleWritesNothingAndStopsTheRunningAnimationWhereItWas() = runComposeSwingTest {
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
        val shown = label.fetch().foreground
        assertTrue(shown != Color.RED && shown != Color.BLUE, "the tween is in progress")

        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { provideButtonOnly = true }
            awaitIdle()
        }
        label.assertProperty(shown, "the refused restyle writes nothing") { foreground }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(shown, "the stopped animation writes no further frame") { foreground }

        Snapshot.withMutableSnapshot { provideButtonOnly = false }
        awaitIdle()

        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aValidLayoutAppliesAfterARefusedPlainLayout() = runComposeSwingTest {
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
                            2 -> layoutProperty.provide(accepted)
                            else -> Unit
                        }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(emptyList()) { layout.elementsOf(this) }

        mainClock.autoAdvance = false
        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { phase = 1 }
            awaitIdle()
        }
        label.assertProperty(emptyList()) { layout.elementsOf(this) }

        Snapshot.withMutableSnapshot { phase = 2 }
        awaitIdle()

        label.assertProperty(listOf(accepted)) { layout.elementsOf(this) }
    }

    @Test
    fun anUnchangedSiblingLayoutDoesNotRepublishTheOldValueBeforeTheNextValidDeclaration() = runComposeSwingTest {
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
                            else -> layoutProperty.provide(accepted)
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
    fun aRefusedCombinedLayoutRecoversThroughTheNextValidDeclaration() = runComposeSwingTest {
        var restyle by mutableStateOf(false)
        val group = LayoutMark("group", MeasuringParent)
        val first = group.copy(tag = "first", key = "first")
        val second = group.copy(tag = "second", key = "second")
        val rejected = listOf(group, first, second)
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
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                VirtualSwingNode(group) {
                    val modifier =
                        SwingModifier
                            .styleable {
                                animate(tween(RAMP_MILLIS)) { foreground(if (restyle) Color.BLUE else Color.RED) }
                                if (restyle) layoutProperty.provide(first)
                            }.styleable {
                                animate(tween(RAMP_MILLIS)) { background(if (restyle) Color.WHITE else Color.BLACK) }
                                if (restyle) layoutProperty.provide(second)
                            }
                    SwingNode(factory = ::JLabel, modifier = modifier)
                }
            }
        }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        label.assertProperty(listOf(group)) { layout.elementsOf(this) }
        label.assertProperty(Color.RED) { foreground }
        label.assertProperty(Color.BLACK) { background }

        mainClock.autoAdvance = false
        val failure =
            assertFailsWith<IllegalStateException> {
                Snapshot.withMutableSnapshot { restyle = true }
                awaitIdle()
            }
        assertSame(refusal, generateSequence<Throwable>(failure) { it.cause }.last())

        Snapshot.withMutableSnapshot { restyle = false }
        awaitIdle()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(listOf(group)) { layout.elementsOf(this) }
        label.assertProperty(Color.RED) { foreground }
        label.assertProperty(Color.BLACK) { background }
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
        override val targetType: Class<JButton> get() = JButton::class.java

        override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit
    }

    private companion object {
        val ButtonOnlyProperty = stylePropertyOf<Unit> { ButtonOnly }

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
