// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.MeasuringParent
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class FailedRestyleReleaseTest {
    @Test
    fun aRestyleRefusedForItsTargetStillReleasesTheDroppedPropertyOnTheNextValidRestyle() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        setContent {
            SwingNode(
                factory = { JLabel().apply { background = Color.BLUE } },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        when (phase) {
                            0 -> background(Color.RED)
                            1 -> ButtonOnlyProperty.provide(Unit)
                            else -> Unit
                        }
                    },
            )
        }
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }

        phase = 1
        assertFailsWith<IllegalStateException> { awaitIdle() }
        phase = 2
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
    }

    @Test
    fun aRestyleWhoseLayoutDeclarationFailsStillReleasesItsPropertyOnTheNextValidRestyle() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        val failure = IllegalArgumentException("Layout update failed")
        val failing = stylePropertyOf<Unit> { FailingLayout(failure) }
        setContent {
            SwingNode(factory = { JPanel(InsetLayout()) }) {
                SwingNode(
                    factory = { JLabel().apply { background = Color.BLUE } },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            if (phase == 1) {
                                background(Color.RED)
                                failing.provide(Unit)
                            }
                        },
                )
            }
        }
        awaitIdle()

        phase = 1
        assertSame(failure, assertFailsWith<IllegalArgumentException> { awaitIdle() })
        phase = 2
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
    }

    private class FailingLayout(
        private val failure: IllegalArgumentException,
    ) : ParentLayoutNodeElement<FailingLayout.Node>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("failure" to failure)

        override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

        override fun create(): Node = Node()

        override fun update(node: Node): Unit = throw failure

        override fun equals(other: Any?): Boolean = other is FailingLayout && failure === other.failure

        override fun hashCode(): Int = System.identityHashCode(failure)

        class Node : ParentLayoutNode() {
            override val parentProtocol: ParentProtocol<*> get() = MeasuringParent
        }
    }

    private class ButtonOnly : SwingModifier.NodeElement<JButton, ButtonOnly.Node>() {
        override val targetType: Class<JButton> get() = JButton::class.java

        override val key: Any get() = "buttonOnly"

        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node()

        override fun update(node: Node) = Unit

        override fun equals(other: Any?): Boolean = other is ButtonOnly

        override fun hashCode(): Int = ButtonOnly::class.hashCode()

        class Node : SwingModifier.ComponentNode<JButton>()
    }

    private companion object {
        val ButtonOnlyProperty = stylePropertyOf<Unit> { ButtonOnly() }
    }
}
