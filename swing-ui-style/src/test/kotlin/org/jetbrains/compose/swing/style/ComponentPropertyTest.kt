// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.Declare
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.Name
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.PropertyNode
import org.jetbrains.compose.swing.style.ComponentPropertyFixtures.ReadName
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import javax.swing.JLabel
import javax.swing.border.Border
import javax.swing.border.EmptyBorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

private const val BORDER_NAME = "border"
private const val EARLIER_NAME = "earlier"
private val BorderProperty =
    ComponentPropertyDescriptor<JLabel, Border?>(BORDER_NAME, { it.border }) { label, value ->
        label.border = value
    }
private val EarlierNameWriter = stylePropertyOf<Unit> { Declare(listOf(ComponentProperty(Name, EARLIER_NAME)), false) }

class ComponentPropertyTest {
    @Test
    fun aSizeCompositeMakesTheWidthBelowUnknown() = runComposeSwingTest {
        root.layout = null
        lateinit var reader: PropertyNode
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier
                        .styleable { size(Dimension(30, 40)) } then
                        Declare(listOf(ComponentProperty(ComponentProperties.width, 50))) { reader = it },
            )
        }
        awaitIdle()
        assertNull(reader.below(ComponentProperties.width))
        onNodeOfType<JLabel>().assertProperty(50) { width }
    }

    @Test
    fun lookupReadsTheBorderDeclaredByAnEarlierStyle() = runComposeSwingTest {
        val borderInset = 2
        val overridingBorder = EmptyBorder(4, 4, 4, 4)
        lateinit var reader: PropertyNode
        var earlier: Border? = null
        setContent {
            SwingNode(
                factory = ::JLabel,
                modifier =
                    SwingModifier
                        .propertyChangeListener(BORDER_NAME) { event ->
                            if (earlier == null) earlier = assertIs<Border?>(event.newValue)
                        }.styleable { emptyBorder(borderInset) } then
                        Declare(listOf(ComponentProperty(BorderProperty, overridingBorder))) { reader = it },
            )
        }
        val label = onNodeOfType<JLabel>().fetch<JLabel>()
        assertSame(overridingBorder, label.border)
        assertEquals(borderInset, earlier?.getBorderInsets(label)?.top)
        assertSame(earlier, reader.below(BorderProperty))
    }

    @Test
    fun lookupDuringAStyleMoveUsesTheIncomingOrder() = runComposeSwingTest {
        val originalName = "original"
        var reversed by mutableStateOf(false)
        val values = mutableListOf<String?>()
        val reader = stylePropertyOf<Boolean> { ReadName(it) { value -> values += value } }
        setContent {
            val moved = reversed
            SwingNode(
                factory = { JLabel().apply { name = originalName } },
                modifier =
                    SwingModifier.styleable {
                        if (moved) reader.provide(true)
                        EarlierNameWriter.provide(Unit)
                        if (!moved) reader.provide(false)
                    },
            )
        }
        awaitIdle()
        assertEquals(listOf<String?>(EARLIER_NAME), values)

        reversed = true
        awaitIdle()
        assertEquals(listOf<String?>(EARLIER_NAME, originalName), values)
    }
}
