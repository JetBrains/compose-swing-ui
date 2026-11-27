// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.assertPixelColor
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.foundation.fixtures.layout.ZIndexFixture
import org.jetbrains.compose.swing.foundation.graphics.Brush
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.opaque
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.test.screenshot.captureToImage
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.TestFactory
import java.awt.Color
import java.awt.Component
import java.awt.GraphicsEnvironment
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The z-index a policy places a child with decides where that child stands among its siblings: which one
 * paints on top and which one a mouse event at a shared point reaches. A layout modifier's own z-index
 * adds to it.
 */
class PlacementZIndexTest {
    @Test
    fun aChildPlacedAtAHigherZIndexPaintsOnTopAndTakesThePress() =
        runComposeSwingTest {
            setContent {
                Layout(
                    content = {
                        FilledPanel(Color.RED, SwingModifier.testTag("lifted"))
                        FilledPanel(Color.BLUE)
                    },
                    measurePolicy = overlapping { index -> if (index == 0) 1f else 0f },
                    modifier = SwingModifier.containerTag().styleable(containerStyle(CHILD_WIDTH, CHILD_HEIGHT)),
                )
            }

            val container = onNodeWithTag(CONTAINER_TAG)
            container.captureToImage().assertPixelColor(
                Color.RED,
                CHILD_WIDTH / 2,
                CHILD_HEIGHT / 2,
                "the child placed at the larger zIndex must paint over the one declared after it",
            )
            assertEquals(
                onNodeWithTag("lifted").fetch<Component>(),
                SwingUtilities.getDeepestComponentAt(container.fetch<Component>(), CHILD_WIDTH / 2, CHILD_HEIGHT / 2),
                "a press where the children overlap must reach the child placed at the larger zIndex",
            )
        }

    @Test
    fun aChildPlacedRelativeAtAHigherZIndexTakesThePress() =
        runComposeSwingTest {
            setContent {
                Layout(
                    content = {
                        FilledPanel(Color.RED, SwingModifier.testTag("lifted"))
                        FilledPanel(Color.BLUE)
                    },
                    measurePolicy = overlapping(relative = true) { index -> if (index == 0) 1f else 0f },
                    modifier = SwingModifier.containerTag().styleable(containerStyle(CHILD_WIDTH, CHILD_HEIGHT)),
                )
            }

            val container = onNodeWithTag(CONTAINER_TAG).fetch<Component>()
            assertEquals(
                onNodeWithTag("lifted").fetch<Component>(),
                SwingUtilities.getDeepestComponentAt(container, CHILD_WIDTH / 2, CHILD_HEIGHT / 2),
                "a press where the children overlap must reach the child placed relative at the larger zIndex",
            )
        }

    @Test
    fun aLayoutNodePlacingWithALayerAddsItsZIndex() =
        runComposeSwingTest {
            setContent {
                Layout(
                    content = {
                        Box(
                            modifier =
                                SwingModifier
                                    .testTag("lifted")
                                    .then(ZIndexLayerElement(zIndex = 1f))
                                    .background(Brush.of(Color.RED)),
                        )
                        Box(modifier = SwingModifier.background(Brush.of(Color.BLUE)))
                    },
                    measurePolicy = overlapping { 0f },
                    modifier = SwingModifier.containerTag().styleable(containerStyle(CHILD_WIDTH, CHILD_HEIGHT)),
                )
            }

            val container = onNodeWithTag(CONTAINER_TAG)
            container.captureToImage().assertPixelColor(
                Color.RED,
                CHILD_WIDTH / 2,
                CHILD_HEIGHT / 2,
                "the child a layer lifts must paint over the one declared after it",
            )
            assertEquals(
                onNodeWithTag("lifted").fetch<Component>(),
                SwingUtilities.getDeepestComponentAt(container.fetch<Component>(), CHILD_WIDTH / 2, CHILD_HEIGHT / 2),
                "a press where the children overlap must reach the child a layer lifts",
            )
        }

    @Test
    fun aChildItsContainerPlacesWithALayerAtAHigherZIndexPaintsOnTopAndTakesThePress() =
        runComposeSwingTest {
            setContent {
                Layout(
                    content = {
                        Box(modifier = SwingModifier.testTag("lifted").background(Brush.of(Color.RED)))
                        Box(modifier = SwingModifier.background(Brush.of(Color.BLUE)))
                    },
                    measurePolicy = overlapping(layered = true) { index -> if (index == 0) 1f else 0f },
                    modifier = SwingModifier.containerTag().styleable(containerStyle(CHILD_WIDTH, CHILD_HEIGHT)),
                )
            }

            val container = onNodeWithTag(CONTAINER_TAG)
            container.captureToImage().assertPixelColor(
                Color.RED,
                CHILD_WIDTH / 2,
                CHILD_HEIGHT / 2,
                "the child placed with a layer at the larger zIndex must paint over the one declared after it",
            )
            assertEquals(
                onNodeWithTag("lifted").fetch<Component>(),
                SwingUtilities.getDeepestComponentAt(container.fetch<Component>(), CHILD_WIDTH / 2, CHILD_HEIGHT / 2),
                "a press where the children overlap must reach the child placed with a layer at the larger zIndex",
            )
        }

    @Test
    fun aLayoutModifiersZIndexAddsToTheOneItsContainerPlacesWith() =
        runComposeSwingTest {
            setContent {
                Layout(
                    content = {
                        Label("child a", modifier = SwingModifier.zIndex(0.6f))
                        Label("child b")
                    },
                    measurePolicy = overlapping { index -> if (index == 0) 0.6f else 1f },
                    modifier = SwingModifier.containerTag().styleable(containerStyle(CHILD_WIDTH, CHILD_HEIGHT)),
                )
            }

            assertEquals(
                listOf("child b", "child a"),
                stackedChildren<JLabel>().map { it.text },
                "0.6 placed plus 0.6 declared must lift child a over child b placed at 1.0",
            )
        }

    /**
     * A z-index read only while placing restacks the children when it changes, with no recomposition: the
     * container and its ancestors stay valid, and only the bounds of the child that moved are repainted.
     */
    @Test
    fun aZIndexReadWhilePlacingRestacksWithoutRecomposingOrInvalidating() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            var lifted by mutableFloatStateOf(0f)
            var compositions = 0
            setWindowContent {
                SideEffect { compositions++ }
                Box { InsetOverlappingChildren { index -> if (index == 0) lifted else 0f } }
            }
            val container = onWindowWithTitle(WINDOW_TITLE).onNodeWithTag(CONTAINER_TAG).fetch<JComponent>()
            val (first, second) = container.components.reversed()
            assertTrue(container.isValidUpToTheValidateRoot(), "the realized container must start valid")
            val compositionsBefore = compositions

            lifted = 1f
            Snapshot.sendApplyNotifications()

            assertEquals(listOf(first, second), container.components.toList(), "the lifted child must stand on top")
            assertEquals(compositionsBefore, compositions, "a restack must not recompose")
            assertTrue(container.isValidUpToTheValidateRoot(), "a restack must invalidate nothing")
            assertEquals(
                first.bounds,
                container.dirtyRegion(),
                "a restack must repaint only the bounds of the child that moved",
            )
        }

    /** Placing the children again at the z-indices they already stand at leaves the stack and the screen alone. */
    @Test
    fun aPlacementReplayAtUnchangedZIndicesRestacksNothing() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            // Every write notifies, so writing the value it holds replays the placement that reads it.
            var lifted by mutableStateOf(1f, neverEqualPolicy())
            setWindowContent {
                Box { InsetOverlappingChildren { index -> if (index == 0) lifted else 0f } }
            }
            val container = onWindowWithTitle(WINDOW_TITLE).onNodeWithTag(CONTAINER_TAG).fetch<JComponent>()
            val stacked = container.components.toList()

            lifted = 1f
            Snapshot.sendApplyNotifications()

            assertEquals(stacked, container.components.toList(), "an unchanged zIndex must keep the stack")
            assertTrue(container.isValidUpToTheValidateRoot(), "a replay must invalidate nothing")
            assertTrue(container.dirtyRegion().isEmpty, "a replay at unchanged bounds and zIndex must repaint nothing")
        }

    @TestFactory
    fun zIndexCounts() = ZIndexFixture.countTests()
}

/**
 * The container under test, larger than its two children and holding both of them overlapping, away from
 * its origin, at the z-index [zIndexOf] names for each declaration index.
 */
@Composable
private fun InsetOverlappingChildren(zIndexOf: (Int) -> Float) {
    Layout(
        content = {
            SizedChild(0)
            SizedChild(1)
        },
        measurePolicy = overlapping(10, zIndexOf = zIndexOf),
        modifier = SwingModifier.containerTag().styleable(containerStyle(CHILD_WIDTH + 20, CHILD_HEIGHT + 20)),
    )
}

/** A child filling its whole area with [color], at the fixture child's size, declaring [modifier]. */
@Composable
private fun FilledPanel(
    color: Color,
    modifier: SwingModifier = SwingModifier,
) {
    Panel(
        PanelLayout.Flow(),
        modifier = modifier,
        style = {
            opaque(true)
            background(color)
            preferredSize(CHILD_WIDTH, CHILD_HEIGHT)
        },
    ) {}
}

/** Places its content with an empty layer at the reported [zIndex], to pin a layer's contribution to the stack. */
private data class ZIndexLayerElement(
    private val zIndex: Float,
) : LayoutModifierNodeElement<ZIndexLayerNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("zIndex" to zIndex)

    override fun create(): ZIndexLayerNode = ZIndexLayerNode(zIndex)

    override fun update(node: ZIndexLayerNode) = Unit
}

private class ZIndexLayerNode(
    private val zIndex: Float,
) : LayoutModifierNode() {
    override val name: String get() = "zIndexLayer"

    override val declaredValues: Map<String, Any?> get() = emptyMap()

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) { placeable.placeWithLayer(0, 0, zIndex, layerBlock = {}) }
    }
}

/**
 * Places every child at [inset] from the container's origin, from its leading edge where [relative], each at the
 * z-index [zIndexOf] names for its declaration index, with an empty layer where [layered], in a container leaving
 * [inset] around them.
 */
private fun overlapping(
    inset: Int = 0,
    relative: Boolean = false,
    layered: Boolean = false,
    zIndexOf: (Int) -> Float,
): MeasurePolicy =
    MeasurePolicy { measurables, _ ->
        val placeables =
            measurables.map {
                it.measure(
                    Constraints(CHILD_WIDTH, CHILD_WIDTH, CHILD_HEIGHT, CHILD_HEIGHT),
                )
            }
        layout(CHILD_WIDTH + 2 * inset, CHILD_HEIGHT + 2 * inset) {
            placeables.forEachIndexed { index, placeable ->
                if (layered) {
                    placeable.placeWithLayer(inset, inset, zIndexOf(index)) {}
                } else if (relative) {
                    placeable.placeRelative(inset, inset, zIndexOf(index))
                } else {
                    placeable.place(inset, inset, zIndexOf(index))
                }
            }
        }
    }
