// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertFalse

/** A label that starts at bounds 3, 5, 0, 17 and records every bounds write that reaches it. */
private class RecordingLabel : JLabel() {
    val writes = mutableListOf<Rectangle>()

    init {
        setBounds(3, 5, 0, 17)
    }

    override fun setBounds(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
    ) {
        super.setBounds(x, y, width, height)
        writes += Rectangle(x, y, width, height)
    }
}

private val originalBounds = Rectangle(3, 5, 0, 17)

/**
 * The built-in size, location and bounds properties against the axis properties they are made of: whichever of
 * the two is declared later stands, and nothing of either remains once both leave.
 */
class GeometryCompositeOriginalTest {
    private fun SwingModifier.inOrder(
        wholeFirst: Boolean,
        axes: SwingModifier,
    ) = if (wholeFirst) this then axes else axes then this

    @ParameterizedTest(name = "{0}")
    @MethodSource("overlaps")
    fun theLaterDeclarationOfAWholeAndItsAxesStands(case: GeometryOverlap) = runComposeSwingTest {
        root.layout = null
        setContent {
            SwingNode(
                factory = { RecordingLabel() },
                modifier = case.geometry.whole().inOrder(case.wholeFirst, case.geometry.axes()),
            )
        }

        onNodeOfType<RecordingLabel>().assertProperty(case.expected) { bounds }
    }

    @Test
    fun axesDeclaredAloneAreIndependentOfEachOther() = runComposeSwingTest {
        root.layout = null
        setContent {
            SwingNode(
                factory = { RecordingLabel() },
                modifier =
                    SwingModifier.property(ComponentProperties.x, 40) then
                        SwingModifier.property(ComponentProperties.y, 60) then
                        SwingModifier.property(ComponentProperties.width, 300) then
                        SwingModifier.property(ComponentProperties.height, 90),
            )
        }

        onNodeOfType<RecordingLabel>().assertProperty(Rectangle(40, 60, 300, 90)) { bounds }
    }

    @ParameterizedTest(name = "whole first: {0}")
    @ValueSource(booleans = [false, true])
    fun changingAnEarlierDeclarationLeavesTheLaterOneKept(wholeFirst: Boolean) = runComposeSwingTest {
        root.layout = null
        var wholeSize by mutableStateOf(Dimension(200, 100))
        var width by mutableStateOf(300)
        setContent {
            SwingNode(
                factory = { RecordingLabel() },
                modifier =
                    SwingModifier
                        .property(ComponentProperties.size, wholeSize)
                        .inOrder(
                            wholeFirst,
                            SwingModifier.property(ComponentProperties.width, width),
                        ),
            )
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty(if (wholeFirst) Rectangle(3, 5, 300, 100) else Rectangle(3, 5, 200, 100)) { bounds }

        if (wholeFirst) wholeSize = Dimension(210, 110) else width = 400
        awaitIdle()

        label.assertProperty(if (wholeFirst) Rectangle(3, 5, 300, 110) else Rectangle(3, 5, 200, 100)) { bounds }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("overlaps")
    fun removingTheWholeAndItsAxesReturnsTheOriginalWithoutRewritingADeclaredValue(case: GeometryOverlap) =
        runComposeSwingTest {
            root.layout = null
            var present by mutableStateOf(true)
            setContent {
                SwingNode(
                    factory = { RecordingLabel() },
                    modifier =
                        if (present) {
                            case.geometry.whole().inOrder(case.wholeFirst, case.geometry.axes())
                        } else {
                            SwingModifier
                        },
                )
            }
            val label = onNodeOfType<RecordingLabel>()
            label.assertProperty(case.expected) { bounds }

            label.fetch().writes.clear()
            present = false
            awaitIdle()

            label.assertProperty(originalBounds, "the label returns to its original bounds") { bounds }
            assertFalse(
                label.fetch().writes.contains(case.expected),
                "a declared value was written again: ${label.fetch().writes}",
            )
        }

    class GeometryOverlap(
        val geometry: Geometry,
        val wholeFirst: Boolean,
        val expected: Rectangle,
    ) {
        override fun toString(): String = "${geometry.name.lowercase()}, whole first: $wholeFirst"
    }

    enum class Geometry(
        val whole: () -> SwingModifier,
        val axes: () -> SwingModifier,
    ) {
        SIZE(
            { SwingModifier.property(ComponentProperties.size, Dimension(200, 100)) },
            { SwingModifier.property(ComponentProperties.width, 300) },
        ),
        LOCATION(
            { SwingModifier.property(ComponentProperties.location, Point(50, 60)) },
            { SwingModifier.property(ComponentProperties.x, 40) },
        ),
        BOUNDS(
            { SwingModifier.property(ComponentProperties.bounds, Rectangle(50, 60, 70, 80)) },
            {
                SwingModifier
                    .property(ComponentProperties.y, 40)
                    .property(ComponentProperties.height, 90)
            },
        ),
    }

    companion object {
        @JvmStatic
        fun overlaps(): List<GeometryOverlap> = listOf(
            GeometryOverlap(Geometry.SIZE, true, Rectangle(3, 5, 300, 100)),
            GeometryOverlap(Geometry.SIZE, false, Rectangle(3, 5, 200, 100)),
            GeometryOverlap(Geometry.LOCATION, true, Rectangle(40, 60, 0, 17)),
            GeometryOverlap(Geometry.LOCATION, false, Rectangle(50, 60, 0, 17)),
            GeometryOverlap(Geometry.BOUNDS, true, Rectangle(50, 40, 70, 90)),
            GeometryOverlap(Geometry.BOUNDS, false, Rectangle(50, 60, 70, 80)),
        )
    }
}
