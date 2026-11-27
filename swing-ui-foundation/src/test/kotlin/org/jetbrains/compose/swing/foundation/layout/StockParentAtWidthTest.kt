// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream
import javax.swing.JComponent
import kotlin.math.roundToInt

/**
 * A stock parent reads a container's size before it lays the container out, and the policy returns a result at a width
 * the layout does not grant. The stock child whose preferences it reads is sized to that width and not laid out there,
 * so one validation settles.
 */
class StockParentAtWidthTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("containers")
    fun aStockParentsPreferencesReadAtAWidthTheLayoutDoesNotGrantSettleInOneValidation(
        name: String,
        case: AtWidthCase,
    ) = case.assertSettles(name)

    companion object {
        @JvmStatic
        fun containers(): Stream<Arguments> =
            (
                constrainedPanel() + stockContainers() + boxesWithChildModifier() + heightReadingPolicies() +
                    widthFollowingLeafHeight()
            ).map { (name, case) -> Arguments.of(name, case) }
                .stream()

        private fun constrainedPanel() =
            mapOf(
                "ConstrainedPanel" to
                    HoldingCase({
                        ConstrainedContentHost(modifier = SwingModifier.placed()) { Leaf() }
                    }, sizeProblems = heightsAround(leafFillsContainer = true)),
            )

        private fun stockContainers() =
            mapOf<String, ContainerContent>(
                "Box" to FillingBox,
                "Column" to {
                    Column(modifier = SwingModifier.placed()) { Leaf(LeafPlacement.FillWidth) }
                },
                "Row with a weighted child" to {
                    Row(modifier = SwingModifier.placed()) {
                        Leaf(LeafPlacement.Weight)
                        Label("|")
                    }
                },
            ).mapValues { (_, container) -> HoldingCase(container) }

        private fun boxesWithChildModifier() =
            mapOf(
                "Box with widthIn" to boxHolding(LeafPlacement.WidthIn),
                "Box with requiredWidthIn" to boxHolding(LeafPlacement.RequiredWidthIn),
                "Box with padding" to boxHolding(LeafPlacement.Padding, heightsAround(padding = 16)),
                "Box with aspectRatio" to
                    boxHolding(
                        LeafPlacement.FilledAspectRatio,
                        heightsAround(leafHeight = { (it.width / 2f).roundToInt() }),
                    ),
            )

        private fun boxHolding(
            placement: LeafPlacement,
            sizeProblems: (container: JComponent, leaf: JComponent) -> List<String> = heightsAround(),
        ) = HoldingCase({ Box(modifier = SwingModifier.placed()) { Leaf(placement) } }, sizeProblems)

        private fun heightReadingPolicies() =
            mapOf<String, ContainerContent>(
                "a policy reading preferences narrower than it lays out" to {
                    Layout(
                        content = { Leaf() },
                        modifier = SwingModifier.placed(),
                        measurePolicy = heightReading { maxIntrinsicHeight(it.narrower()) },
                    )
                },
                "a policy reading a baseline narrower than it lays out" to {
                    Layout(
                        content = { Leaf() },
                        modifier = SwingModifier.placed(),
                        measurePolicy =
                            heightReading {
                                intrinsicPlaceable(it.narrower(), 100)?.get(FirstBaseline)
                                maxIntrinsicHeight(it)
                            },
                    )
                },
            ).mapValues { (_, container) -> HoldingCase(container) }

        private fun widthFollowingLeafHeight() =
            mapOf(
                "Column with an aspect-ratio leaf" to
                    WidthFollowingCase {
                        Column(modifier = SwingModifier.placed()) { Leaf(LeafPlacement.FilledAspectRatio) }
                    },
            )
    }
}

/** A container the stock parent test narrows, and what it asserts about it. */
sealed interface AtWidthCase {
    fun assertSettles(name: String)
}

/** A container, and the heights its container and stock leaf take once a validation has settled. */
private class HoldingCase(
    val container: ContainerContent,
    val sizeProblems: (container: JComponent, leaf: JComponent) -> List<String> = heightsAround(),
) : AtWidthCase {
    override fun assertSettles(name: String) =
        assertPreferencesSettle(mapOf(name to container), sizeProblems = sizeProblems)
}

/** A container whose preferred width follows a leaf's height at an unbounded width. */
private class WidthFollowingCase(
    val container: ContainerContent,
) : AtWidthCase {
    override fun assertSettles(name: String) =
        assertPreferencesSettle(emptyMap(), widthFromLeafHeight = mapOf(name to container))
}

/**
 * The container prefers the [leafHeight] of the leaf it holds, plus [padding], and the leaf is no taller than that
 * unless [leafFillsContainer]: a leaf left taller keeps the height of a width it was only asked about.
 */
private fun heightsAround(
    padding: Int = 0,
    leafFillsContainer: Boolean = false,
    leafHeight: (leaf: JComponent) -> Int = { it.preferredSize.height },
): (container: JComponent, leaf: JComponent) -> List<String> =
    { container, leaf ->
        val expected = leafHeight(leaf)
        buildList {
            if (container.preferredSize.height != expected + padding) {
                add("the container prefers ${container.preferredSize.height} around a leaf that takes $expected")
            }
            if (!leafFillsContainer && leaf.height > expected) add("the leaf is ${leaf.height} tall, over $expected")
        }
    }

/**
 * A policy that places its single child at its own size, and whose maximum intrinsic height is [read]'s result for
 * the width it is asked at.
 */
private fun heightReading(read: IntrinsicMeasurable.(width: Int) -> Int): MeasurePolicy =
    object : MeasurePolicy {
        override fun MeasureScope.measure(
            measurables: List<Measurable>,
            constraints: Constraints,
        ): MeasureResult {
            val placeable = measurables.single().measure(Constraints())
            return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }

        override fun IntrinsicMeasureScope.maxIntrinsicWidth(
            measurables: List<IntrinsicMeasurable>,
            height: Int,
        ): Int = measurables.single().maxIntrinsicWidth(height)

        override fun IntrinsicMeasureScope.maxIntrinsicHeight(
            measurables: List<IntrinsicMeasurable>,
            width: Int,
        ): Int = measurables.single().read(width)
    }
