// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.modifier.DeclaredNodesListener
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** A node re-declared in the pass that removes an animated entry reads the color shown then. */
class StyleAnimationExitHandsListenerTest {
    private class ListeningLabel :
        JLabel(),
        DeclaredNodesListener {
        override fun onDeclaredNodesChanged(
            componentNode: SwingComponentNode<*>,
            nodes: List<SwingModifier.Node>,
        ) = Unit
    }

    /** An additive element whose node derives its data from the background it finds. */
    private class BackgroundReader(
        private val version: Int,
        private val reads: MutableList<Color?>,
    ) : SwingModifier.NodeElement<JLabel, BackgroundReader.Node>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("version" to version, "reads" to reads)

        override val targetType: Class<JLabel> get() = JLabel::class.java

        override val additive: Boolean get() = true

        override val heldProperties: Set<String> get() = setOf("background")

        override fun create(): Node = Node()

        override fun update(node: Node) {
            node.read = node.component.background
            reads += node.read
        }

        override fun equals(other: Any?): Boolean = other is BackgroundReader && other.version == version

        override fun hashCode(): Int = version

        class Node : SwingModifier.ComponentNode<JLabel>() {
            var read: Color? = null

            override val shouldAutoInvalidate: Boolean get() = true
        }
    }

    @Test
    fun aNodeRedeclaredInTheRemovalPassOfAnExitDerivesItsDataOnceFromTheShownColor() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        var version by mutableStateOf(0)
        val reads = ArrayList<Color?>()
        setContent {
            SwingNode(
                factory = { ListeningLabel().apply { background = Color.WHITE } },
                modifier =
                    SwingModifier
                        .styleable(SwatchKind) {
                            animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                                if (declared) background(Color.BLACK)
                            }
                        }.then(BackgroundReader(version, reads)),
            )
        }
        val label = onNodeOfType<ListeningLabel>()
        awaitIdle()
        label.assertProperty(Color.BLACK, "the declared color is shown once the entry settles") { background }

        mainClock.autoAdvance = false
        reads.clear()
        declared = false
        version++
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)

        label.assertProperty(Color.WHITE, "the exit restores the original color") { background }
        assertEquals(
            Color.BLACK,
            reads.firstOrNull(),
            "the node's first read in the removal pass is the color the exit shows",
        )
    }
}
