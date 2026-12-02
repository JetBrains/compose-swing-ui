// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Declare
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.PropertyNode
import org.jetbrains.compose.swing.modifier.ComponentPropertyFixtures.Width
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

private val width50 = ComponentProperty(Width, 50)

private class LabelSize(
    width: Int,
    height: Int,
    val text: String,
) : Dimension(width, height)

private val labelSize =
    ComponentPropertyDescriptor<JLabel, LabelSize>(
        name = "size",
        read = { LabelSize(it.width, it.height, it.text) },
        write = { label, size -> label.size = size },
    )

class GeometryCompositeOriginalTest {
    private fun label() = JLabel().apply { setBounds(3, 5, 0, 17) }

    @Test
    fun theSizeBelowTakesAHeldAxisOriginalBeforeAndAfterTheSizeAttaches() = runComposeSwingTest {
        root.layout = null
        var withSize by mutableStateOf(false)
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { label() },
                modifier =
                    Declare(emptyList()) { reader = it } then
                        (
                            SwingModifier.property(ComponentProperties.width, 300) then
                                if (withSize) {
                                    SwingModifier.property(
                                        ComponentProperties.size,
                                        Dimension(200, 100),
                                        alsoOverwrites = listOf(ComponentProperties.width, ComponentProperties.height),
                                    )
                                } else {
                                    SwingModifier
                                }
                        ),
            )
        }
        awaitIdle()
        assertEquals(Dimension(0, 17), reader.below(ComponentProperties.size))

        withSize = true
        awaitIdle()
        assertEquals(Dimension(0, 17), reader.below(ComponentProperties.size))
    }

    @Test
    fun theSizeBelowKeepsTheDescriptorValueTypeWhenAnAxisIsHeld() = runComposeSwingTest {
        root.layout = null
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { label().apply { text = "sample" } },
                modifier =
                    Declare(emptyList()) { reader = it } then
                        SwingModifier.property(ComponentProperties.width, 300),
            )
        }

        onNodeOfType<JLabel>().assertProperty(300) { width }
        val original = checkNotNull(reader.below(labelSize))
        assertEquals("sample", original.text)
        assertEquals(Dimension(0, 17), original)
    }

    @Test
    fun theLocationBelowTakesAHeldAxisOriginalBeforeAndAfterTheLocationAttaches() = runComposeSwingTest {
        root.layout = null
        var withLocation by mutableStateOf(false)
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { label() },
                modifier =
                    Declare(emptyList()) { reader = it } then
                        (
                            SwingModifier.property(ComponentProperties.x, 40) then
                                if (withLocation) {
                                    SwingModifier.property(
                                        ComponentProperties.location,
                                        Point(50, 60),
                                        alsoOverwrites = listOf(ComponentProperties.x, ComponentProperties.y),
                                    )
                                } else {
                                    SwingModifier
                                }
                        ),
            )
        }
        awaitIdle()
        assertEquals(Point(3, 5), reader.below(ComponentProperties.location))

        withLocation = true
        awaitIdle()
        assertEquals(Point(3, 5), reader.below(ComponentProperties.location))
    }

    @Test
    fun theBoundsBelowTakeEachHeldAxisOriginalAndTheLiveRestOfTheAxes() = runComposeSwingTest {
        root.layout = null
        var withBounds by mutableStateOf(false)
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { label() },
                modifier =
                    Declare(emptyList()) { reader = it } then
                        (
                            SwingModifier.property(ComponentProperties.y, 40) then
                                SwingModifier.property(ComponentProperties.height, 90) then
                                if (withBounds) {
                                    SwingModifier.property(
                                        ComponentProperties.bounds,
                                        Rectangle(50, 60, 70, 80),
                                        alsoOverwrites =
                                            listOf(
                                                ComponentProperties.x,
                                                ComponentProperties.y,
                                                ComponentProperties.width,
                                                ComponentProperties.height,
                                            ),
                                    )
                                } else {
                                    SwingModifier
                                }
                        ),
            )
        }
        awaitIdle()
        assertEquals(Rectangle(3, 5, 0, 17), reader.below(ComponentProperties.bounds))

        withBounds = true
        awaitIdle()
        assertEquals(Rectangle(3, 5, 0, 17), reader.below(ComponentProperties.bounds))
    }

    @Test
    fun anEarlierExplicitSizeStillWinsAndTheWidthBelowItStaysUnknown() = runComposeSwingTest {
        root.layout = null
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { label() },
                modifier =
                    SwingModifier.property(
                        ComponentProperties.size,
                        Dimension(30, 40),
                        alsoOverwrites = listOf(ComponentProperties.width, ComponentProperties.height),
                    ) then
                        Declare(listOf(width50)) { reader = it },
            )
        }
        awaitIdle()
        assertEquals(Dimension(30, 40), reader.below(ComponentProperties.size))
        assertNull(reader.below(Width))
    }

    @Test
    fun removingASizeAfterAWidthNeverWritesTheStaleCompositeAndEndsAtTheOriginal() = runComposeSwingTest {
        root.layout = null
        var declared by mutableStateOf(true)
        val sizes = mutableListOf<Dimension>()
        setContent {
            SwingNode(
                factory = {
                    object : JLabel() {
                        override fun setBounds(
                            x: Int,
                            y: Int,
                            width: Int,
                            height: Int,
                        ) {
                            super.setBounds(x, y, width, height)
                            sizes += Dimension(width, height)
                        }
                    }.apply { setBounds(3, 5, 0, 17) }
                },
                modifier =
                    if (declared) {
                        SwingModifier.property(ComponentProperties.width, 300) then
                            SwingModifier.property(
                                ComponentProperties.size,
                                Dimension(200, 100),
                                alsoOverwrites = listOf(ComponentProperties.width, ComponentProperties.height),
                            )
                    } else {
                        SwingModifier
                    },
            )
        }
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Dimension(200, 100), "the declared size reaches the label") { size }

        sizes.clear()
        declared = false
        awaitIdle()

        assertFalse(sizes.contains(Dimension(300, 17)), "the stale composite was written: $sizes")
        onNodeOfType<JLabel>().assertProperty(Dimension(0, 17), "the label returns to its original size") { size }
    }
}
