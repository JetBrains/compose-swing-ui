// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Canvas
import java.awt.Color
import java.awt.Component
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** When a kindless style on a component that is not a `JComponent` is rejected. */
class KindlessStyleOrderTest {
    @Test
    fun aKindlessStyleOnACanvasIsRejectedBeforeAnEarlierModifierNodeIsCreated() = runComposeSwingTest {
        val created = mutableListOf<String>()
        val backgroundChanges = mutableListOf<Color?>()
        assertFailsWith<IllegalArgumentException> {
            setContent {
                SwingNode(
                    factory = {
                        object : Canvas() {
                            init {
                                super.setBackground(Color.BLUE)
                            }

                            override fun setBackground(color: Color?) {
                                backgroundChanges += color
                                super.setBackground(color)
                            }
                        }
                    },
                    modifier = SwingModifier.then(RecordCreationElement(created)).styleable { background(Color.RED) },
                )
            }
        }
        assertEquals(emptyList(), created, "no node was created before the rejection")
        assertEquals(emptyList(), backgroundChanges, "no background change occurred before refusal")
    }

    private class RecordCreationElement(
        private val created: MutableList<String>,
    ) : SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
        override val targetType: Class<Component> get() = Component::class.java

        override val name: String get() = "recorder"

        override fun create(): SwingModifier.ComponentNode<Component> {
            created += "created"
            return SwingModifier.ComponentNode()
        }

        override fun update(node: SwingModifier.ComponentNode<Component>) = Unit

        override fun equals(other: Any?): Boolean = other is RecordCreationElement

        override fun hashCode(): Int = 1
    }
}
