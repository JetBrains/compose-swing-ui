// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.text.TextArea
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onParent
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Dimension
import java.util.stream.Stream
import javax.swing.JComponent
import javax.swing.JTextArea
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A fixed width declared on a wrapping text child, or on a container it fills, keeps its intrinsic heights at that
 * width, under a stock parent.
 */
class SizeIntrinsicHeightOfferTest {
    @ParameterizedTest
    @MethodSource("declarations")
    fun aDeclaredWidthReachesTheIntrinsicHeightsOfAColumnInAStockPanel(declaration: Declaration) =
        runComposeSwingTest {
            val prompt = "Add a dark mode toggle to the settings screen."
            // The width at which the whole text fits one line.
            val width = JTextArea(prompt).preferredSize.width
            setContent {
                val state = rememberDocumentState(prompt)
                Box {
                    Column(modifier = SwingModifier.fillMaxWidth()) {
                        Panel(PanelLayout.Border()) {
                            Column {
                                TextArea(
                                    state = state,
                                    modifier = declaration.modifier(this, width),
                                    lineWrap = true,
                                    wrapStyleWord = true,
                                )
                            }
                        }
                    }
                }
            }
            settleWithPaint()
            onNodeOfType<JTextArea>().assertProperty(
                declaration.placedWidth(width),
                "the text is placed at its declared width",
            ) { this.width }
            val wrappedHeight =
                JTextArea(prompt)
                    .apply {
                        lineWrap = true
                        wrapStyleWord = true
                        setSize(declaration.placedWidth(width), Short.MAX_VALUE.toInt())
                    }.preferredSize.height
            onNodeOfType<JTextArea>().assertProperty(
                wrappedHeight,
                "the text's height at the width it is placed at",
            ) { height }
            val panel = onNodeOfType<JTextArea>().onParent().onParent()
            panel.assertProperty(wrappedHeight, "the stock panel is allocated its child's height") { height }
            panel.assertProperty(
                wrappedHeight,
                "the maximum intrinsic height reads the text at the width it is placed at",
            ) { preferredSize.height }
            panel.assertProperty(
                wrappedHeight,
                "the minimum intrinsic height reads the text at the width it is placed at",
            ) { minimumSize.height }
        }

    @ParameterizedTest(name = "{0}, width declared on the {1}")
    @MethodSource("texts")
    fun aDeclaredWidthReachesTheHeightOfTheTextThatFillsIt(
        text: WrappingText,
        declaredOn: DeclaredOn,
    ) = runComposeSwingTest {
        var width by mutableIntStateOf(600)
        setContent {
            Box { with(declaredOn) { Content(text, width) } }
        }
        for (declared in listOf(150, 600)) {
            width = declared
            awaitIdle()
            val leaf = onNodeWithTag("text").fetch<JComponent>()
            assertEquals(declared, leaf.width, "$text is placed at the declared $declared")
            assertWrapped(leaf, "$text at $declared, in the validation that grants it")
        }
    }

    @ParameterizedTest
    @MethodSource("texts")
    fun aPropagatingHostReadsItsTextAtTheWidthItIsFirstLaidOutAt(
        text: WrappingText,
        declaredOn: DeclaredOn,
    ) = runComposeSwingTest {
        setContent {
            Box(SwingModifier.testTag("host"), propagateMinConstraints = true) {
                // Wider than the declared width: the host's natural width, which the harness root grants it.
                Box(SwingModifier.width(300))
                with(declaredOn) { Content(text, 150) }
            }
        }
        awaitIdle()
        val leaf = onNodeWithTag("text").fetch<JComponent>()
        assertWrapped(leaf, "$text, in the first validation")
        val host = onNodeWithTag("host")
        host.assertProperty(leaf.height, "the host is as tall as the text it holds") { height }
        // A stock parent asks for the minimum size before it lays the host out, while the host is invalid.
        host.assertProperty(leaf.minimumSize.height, "the host's minimum height reads the text as laid out") {
            invalidate()
            minimumSize.height
        }
        host.assertProperty(leaf.height, "the host's maximum intrinsic height reads the text as laid out") {
            invalidate()
            (this as ConstrainedPanel).maxIntrinsicHeight(this.width)
        }
    }

    @ParameterizedTest(name = "{0} in {1}, propagateMinConstraints = {2}, width declared on the {3}")
    @MethodSource("hosts")
    fun aDeclaredWidthReachesTheHeightOfTheTextThatFillsItUnderAWidthSettingParent(
        text: WrappingText,
        slot: String,
        propagateMinConstraints: Boolean,
        declaredOn: DeclaredOn,
    ) = runComposeSwingTest {
        var width by mutableIntStateOf(600)
        setContent {
            WidthSettingSlots.getValue(slot)(600) {
                Box(SwingModifier.placed().testTag("host"), propagateMinConstraints = propagateMinConstraints) {
                    with(declaredOn) { Content(text, width) }
                }
            }
        }
        width = 150
        awaitIdle()
        val leaf = onNodeWithTag("text").fetch<JComponent>()
        // The parent sets the host 600 wide. A host that propagates its minimum width holds its child to that width,
        // and a plain Box between them stops it.
        val heldByHost = propagateMinConstraints && declaredOn != DeclaredOn.ContainerInAPlainBox
        assertEquals(if (heldByHost) 600 else 150, leaf.width, "$text is placed at the width measure gives it")
        assertWrapped(leaf, "$text, in the validation that grants its width")
        val host = onNodeWithTag("host")
        host.assertProperty(leaf.height, "the host is as tall as the text it holds") { height }
        // A stock parent that asks for a height at a width asks before it lays the host out, while the host is invalid.
        host.assertProperty(leaf.height, "the host's maximum intrinsic height reads the text as laid out") {
            invalidate()
            (this as ConstrainedPanel).maxIntrinsicHeight(this.width)
        }
        host.assertProperty(leaf.minimumSize.height, "the host's minimum intrinsic height reads the text as laid out") {
            invalidate()
            (this as ConstrainedPanel).minIntrinsicHeight(this.width)
        }
    }

    @ParameterizedTest
    @MethodSource("texts")
    fun aPolicyThatDelegatesWithACopyOfItsChildrenReadsTheTextAtTheWidthItLaysItOutAt(
        text: WrappingText,
        declaredOn: DeclaredOn,
    ) = runComposeSwingTest {
        setContent {
            WidthSettingSlots.getValue("BorderLayout NORTH")(600) {
                Layout(CopyingPropagatingPolicy(), SwingModifier.placed().testTag("host")) {
                    with(declaredOn) { Content(text, 150) }
                }
            }
        }
        awaitIdle()
        val leaf = onNodeWithTag("text").fetch<JComponent>()
        assertWrapped(leaf, "$text, in the validation that grants its width")
        onNodeWithTag("host").assertProperty(leaf.height, "the host is as tall as the text it holds") { height }
    }

    @ParameterizedTest
    @MethodSource("texts")
    fun aLooseAssignedSizeReadsTheTextAtTheWidthItLaysItOutAt(
        text: WrappingText,
        declaredOn: DeclaredOn,
    ) = runComposeSwingTest {
        setContent {
            WidthSettingSlots.getValue("BorderLayout NORTH")(600) {
                Layout(LooseAssignedSizePolicy(), SwingModifier.placed().testTag("host")) {
                    with(declaredOn) { Content(text, 150) }
                }
            }
        }
        awaitIdle()
        val leaf = onNodeWithTag("text").fetch<JComponent>()
        assertWrapped(leaf, "$text, in the validation that grants its width")
        val host = onNodeWithTag("host")
        host.assertProperty(leaf.height, "the host is as tall as the text it holds") { height }
        host.assertProperty(leaf.height, "the host's maximum intrinsic height reads the text as laid out") {
            invalidate()
            (this as ConstrainedPanel).maxIntrinsicHeight(this.width)
        }
        host.assertProperty(leaf.minimumSize.height, "the host's minimum intrinsic height reads the text as laid out") {
            invalidate()
            (this as ConstrainedPanel).minIntrinsicHeight(this.width)
        }
    }

    @Test
    fun aHeightReadOffersTheMinimumWidthOfTheAssignedSizeLayout() =
        runComposeSwingTest {
            setContent { Layout(OfferReportingPolicy(), SwingModifier.testTag("host")) {} }
            awaitIdle()
            onNodeWithTag("host").assertProperty(listOf(240, 0), "the offers of reads at 240 and unbounded") {
                val panel = this as ConstrainedPanel
                listOf(panel.maxIntrinsicHeight(240), panel.maxIntrinsicHeight(Constraints.Infinity))
            }
        }

    @Test
    fun aNegativeOfferedMinimumFailsTheHeightRead() =
        runComposeSwingTest {
            setContent { Layout(NegativeOfferPolicy(), SwingModifier.testTag("host")) {} }
            awaitIdle()
            val failure =
                assertFailsWith<IllegalStateException> {
                    onNodeWithTag("host").assertProperty(0) { (this as ConstrainedPanel).maxIntrinsicHeight(240) }
                }
            assertContains(failure.message.orEmpty(), "must be nonnegative")
        }

    @ParameterizedTest
    @MethodSource("texts")
    fun aHostAtAnUnboundedWidthAnswersItsPreferredHeightAsItsHeightForThatWidth(
        text: WrappingText,
        declaredOn: DeclaredOn,
    ) = runComposeSwingTest {
        setContent {
            Box {
                Layout(UnboundedWidthPolicy(), SwingModifier.testTag("host")) {
                    with(declaredOn) { Content(text, 150) }
                }
                Box { text(SwingModifier.width(150).testTag("reference")) }
            }
        }
        awaitIdle()
        val reference = onNodeWithTag("reference").fetch<JComponent>()
        assertWrapped(reference, "$text, the reference at 150")
        val host = onNodeWithTag("host")
        host.assertProperty(reference.height, "$text: the preferred height is the wrapped height at 150") {
            invalidate()
            preferredSize.height
        }
        host.assertProperty(reference.height, "$text: the maximum intrinsic height at the unbounded width") {
            invalidate()
            (this as ConstrainedPanel).maxIntrinsicHeight(Constraints.Infinity)
        }
    }

    @ParameterizedTest
    @MethodSource("texts")
    fun aMinimumAboveTheAssignedWidthReadsAsTheWidth(
        text: WrappingText,
        declaredOn: DeclaredOn,
    ) = runComposeSwingTest {
        setContent {
            WidthSettingSlots.getValue("BorderLayout NORTH")(600) {
                Layout(OverstatedMinimumPolicy(), SwingModifier.placed().testTag("host")) {
                    with(declaredOn) { Content(text, 150) }
                }
            }
        }
        awaitIdle()
        val leaf = onNodeWithTag("text").fetch<JComponent>()
        assertWrapped(leaf, "$text, in the validation that grants its width")
        val host = onNodeWithTag("host")
        host.assertProperty(leaf.height, "the host's maximum intrinsic height reads the text as laid out") {
            invalidate()
            (this as ConstrainedPanel).maxIntrinsicHeight(this.width)
        }
        host.assertProperty(leaf.minimumSize.height, "the host's minimum intrinsic height reads the text as laid out") {
            invalidate()
            (this as ConstrainedPanel).minIntrinsicHeight(this.width)
        }
    }

    /** Where the declared width sits between the host and the text that fills it. */
    enum class DeclaredOn {
        Text,
        Container,
        ContainerInAPlainBox,
        ;

        @Composable
        fun ConstrainedScope.Content(
            text: WrappingText,
            width: Int,
            modifier: SwingModifier = SwingModifier,
        ) {
            when (this@DeclaredOn) {
                Text -> {
                    text(modifier.width(width).fillMaxWidth().testTag("text"))
                }

                Container -> {
                    Box(modifier.width(width)) { text(SwingModifier.fillMaxWidth().testTag("text")) }
                }

                ContainerInAPlainBox -> {
                    Box(modifier) {
                        Box(SwingModifier.width(width)) { text(SwingModifier.fillMaxWidth().testTag("text")) }
                    }
                }
            }
        }
    }

    class Declaration(
        val modifier: ConstrainedScope.(Int) -> SwingModifier,
        val placedWidth: (textWidth: Int) -> Int,
    )

    private companion object {
        @JvmStatic
        fun texts(): Stream<Arguments> =
            WrappingText.entries.flatMap { text -> DeclaredOn.entries.map { Arguments.of(text, it) } }.stream()

        @JvmStatic
        fun hosts(): Stream<Arguments> =
            WrappingText.entries
                .flatMap { text ->
                    WidthSettingSlots.keys.flatMap { slot ->
                        listOf(true, false).flatMap { propagate ->
                            DeclaredOn.entries.map { Arguments.of(text, slot, propagate, it) }
                        }
                    }
                }.stream()

        @JvmStatic
        fun declarations(): Stream<Arguments> =
            Stream
                .of(
                    Named.of("width", Declaration({ SwingModifier.width(it) }, { it })),
                    Named.of("widthIn(min)", Declaration({ SwingModifier.widthIn(min = it) }, { it })),
                    Named.of(
                        "requiredWidthIn(max)",
                        Declaration({ SwingModifier.requiredWidthIn(max = it / 4) }, { it / 4 }),
                    ),
                ).map { Arguments.of(it) }
    }
}

private val propagatingBoxPolicy =
    MeasurePolicy { measurables, constraints ->
        val placeable = measurables.single().measure(constraints)
        layout(constraints.constrainWidth(placeable.width), constraints.constrainHeight(placeable.height)) {
            placeable.place(0, 0)
        }
    }

/** Reads its children's preferred sizes through another policy and a copy of the list. */
private class CopyingPropagatingPolicy : MeasurePolicy by propagatingBoxPolicy {
    override fun IntrinsicMeasureScope.preferredSize(
        measurables: List<IntrinsicMeasurable>,
        assignedWidth: Int?,
    ): Dimension = with(propagatingBoxPolicy) { preferredSize(measurables.toList(), assignedWidth) }
}

/** Measures like a propagating [Box], and lays its child out at the assigned size under a loose width. */
private class LooseAssignedSizePolicy : MeasurePolicy by propagatingBoxPolicy {
    override fun MeasureScope.measureAtAssignedSize(
        measurables: List<Measurable>,
        width: Int,
        height: Int,
    ): MeasureResult {
        val placeable =
            measurables.single().measure(Constraints(maxWidth = width, minHeight = height, maxHeight = height))
        return layout(width, height) { placeable.place(0, 0) }
    }

    override fun offeredMinWidthAtAssignedWidth(width: Int): Int = 0
}

/** Measures like a propagating [Box], and offers a minimum width of twice the assigned width. */
private class OverstatedMinimumPolicy : MeasurePolicy by propagatingBoxPolicy {
    override fun offeredMinWidthAtAssignedWidth(width: Int): Int = width * 2
}

/** Has no children, and answers each height read with the minimum width the read offers. */
private class OfferReportingPolicy : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult = layout(constraints.minWidth, constraints.minHeight) {}

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int = offeredMinWidth
}

/** Answers like [OfferReportingPolicy], and states a negative minimum at 240. */
private class NegativeOfferPolicy : MeasurePolicy by OfferReportingPolicy() {
    override fun offeredMinWidthAtAssignedWidth(width: Int): Int = if (width == 240) -1 else width
}

/** Holds one child, has no natural width of its own, and offers its child the minimum width it is offered. */
private class UnboundedWidthPolicy : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurables.single().measure(constraints)
        return layout(constraints.constrainWidth(placeable.width), constraints.constrainHeight(placeable.height)) {
            placeable.place(0, 0)
        }
    }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int = Constraints.Infinity

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int = measurables.maxOf { it.withOfferedMinWidth(offeredMinWidth).maxIntrinsicHeight(width) }
}
