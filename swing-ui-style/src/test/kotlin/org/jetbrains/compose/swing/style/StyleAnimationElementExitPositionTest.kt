// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** An element-backed declaration that exits keeps its place among the style's elements. */
class StyleAnimationElementExitPositionTest {
    @Test
    fun anExitingElementKeepsItsPositionSoUnchangedSiblingsAreNotReattached() = runComposeSwingTest {
        var withFirst by mutableStateOf(true)
        val events = mutableListOf<String>()
        val record: (String) -> Unit = { events += it }
        val first = stylePropertyOf<SwingModifier.NodeElement<*, *>> { it }
        val second = stylePropertyOf<SwingModifier.NodeElement<*, *>> { it }
        setContent {
            Label(
                "styled",
                style = {
                    if (withFirst) {
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                            first.provide(FirstNamingElement(record))
                        }
                    }
                    second.provide(SecondNamingElement(record))
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("second", "the later declaration wins the name") { name }
        assertEquals(listOf("first attached", "second attached"), events)
        events.clear()

        mainClock.autoAdvance = false
        withFirst = false
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 4).milliseconds)
        assertEquals(emptyList(), events, "the unchanged sibling is neither detached nor attached again")
        label.assertProperty("second", "the exit does not take precedence over the later declaration") { name }
    }

    /** A style keeps one element per class, so each tag has a class of its own. */
    private open class NamingElement(
        val tag: String,
        val record: (String) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
        override fun equals(other: Any?): Boolean =
            other != null && other.javaClass == javaClass && (other as NamingElement).tag == tag

        override fun hashCode(): Int = tag.hashCode()

        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val declaredValues: Map<String, Any?> get() = mapOf("tag" to tag)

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

    private class FirstNamingElement(
        record: (String) -> Unit,
    ) : NamingElement("first", record)

    private class SecondNamingElement(
        record: (String) -> Unit,
    ) : NamingElement("second", record)
}
