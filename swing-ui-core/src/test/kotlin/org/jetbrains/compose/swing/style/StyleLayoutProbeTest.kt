// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StyleLayoutProbeTest {
    @Test
    fun aStyleAfterADormantDeclarationStillDeclaresItsLayoutToTheParent() = runComposeSwingTest {
        var amount by mutableStateOf(7)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val value = amount
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier =
                        SwingModifier
                            .styleable(SwingStyle)
                            .styleable(PlainProbe) { InsetProperty.provide(value) },
                )
            }
        }
        awaitIdle()

        onNodeWithText("styled").assertProperty(7) { layout.insetOf(this) }

        amount = 9
        awaitIdle()

        onNodeWithText("styled").assertProperty(9) { layout.insetOf(this) }
    }

    @Test
    fun aReusedComponentWithdrawsItsLayoutNodesFromTheParentAndRevalidatesIt() = runComposeSwingTest {
        var reused by mutableStateOf(false)
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                ReusableContent(reused) {
                    SwingNode(
                        factory = { JLabel("child") },
                        modifier = if (reused) SwingModifier else Inset(5),
                    )
                }
            }
        }
        awaitIdle()

        val child = onNodeWithText("child")
        child.assertProperty(5) { layout.insetOf(this) }
        val originalLabel = layout.declarations.last().component
        child.assertProperty(true) { this === originalLabel }
        val invalidations = layout.invalidations.size

        reused = true
        awaitIdle()

        val reusedChild = onNodeWithText("child")
        assertEquals(0, layout.elementsOf(originalLabel).size, "the departed label's layout nodes are withdrawn")
        reusedChild.assertProperty(emptyList<ParentLayoutNode>()) {
            layout.elementsOf(this).filterIsInstance<ParentLayoutNode>()
        }
        assertTrue(layout.invalidations.size > invalidations, "the parent is revalidated")
        reusedChild.assertProperty(0) { layout.elementsOf(this).size }
    }
}

private fun InsetLayout.insetOf(label: Component): Int = elementsOf(label).filterIsInstance<InsetNode>().single().amount
