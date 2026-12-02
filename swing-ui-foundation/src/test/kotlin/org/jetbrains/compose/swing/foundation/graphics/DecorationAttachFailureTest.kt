// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.graphics

import androidx.compose.runtime.Recomposer
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.reportedUncaught
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import java.awt.Component
import java.awt.Graphics2D
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class DecorationAttachFailureTest {
    @Test
    fun aRefusedDecorationNodeThrowsDuringApplyWithoutReporting() =
        runSwingTest {
            val parent = Recomposer(coroutineContext)
            val node = Step()
            try {
                val reported =
                    reportedUncaught {
                        val failure =
                            assertFailsWith<IllegalStateException> {
                                JPanel().setContent(parent = parent) {
                                    Button("", onClick = {}, modifier = SwingModifier.then(Element(node)))
                                }
                            }
                        assertContains(failure.message.orEmpty(), "requires a ${Decoratable::class.java.name} target")
                        assertFalse(node.isAttached)
                    }
                assertEquals(emptyList(), reported)
            } finally {
                parent.cancel()
            }
        }

    private class Element<N : SwingModifier.ComponentNode<Component>>(
        private val node: N,
    ) : SwingModifier.NodeElement<Component, N>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("node" to node)

        override val targetType: Class<Component> get() = Component::class.java

        override fun create(): N = node

        override fun update(node: N) = Unit

        override fun equals(other: Any?): Boolean = this === other

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    private class Step : DecorationModifierNode<Component>() {
        override fun paint(
            graphics: Graphics2D,
            width: Int,
            height: Int,
            content: (Graphics2D, Int, Int) -> Unit,
        ) = content(graphics, width, height)
    }
}
