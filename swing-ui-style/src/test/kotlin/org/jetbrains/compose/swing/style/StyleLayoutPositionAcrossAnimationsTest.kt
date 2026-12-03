// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.time.Duration.Companion.milliseconds

/** A layout replacement keeps the position of the layout it replaces, so a delegator entering earlier stays ahead. */
class StyleLayoutPositionAcrossAnimationsTest {
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aLayoutThatSettlesLaterKeepsItsReservedPosition(publishLocals: Boolean) = runComposeSwingTest {
        val slowMillis = 300
        val delegatorInset = 9
        var entered by mutableStateOf(false)
        val layout = InsetLayout()
        val delegator = stylePropertyOf<Int> { InsetDelegator(it) }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            if (publishLocals) foreground(Color.MAGENTA)
                            if (entered) {
                                animate(tween(100)) { delegator.provide(delegatorInset) }
                                animate(tween(slowMillis)) { InsetProperty.provide(7) }
                            }
                        },
                )
            }
        }
        val label = onNodeWithText("styled")
        awaitIdle()

        mainClock.autoAdvance = false
        entered = true
        awaitIdle()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((slowMillis * 2).milliseconds)
        awaitIdle()

        label.assertProperty(
            delegatorInset,
            "the entering delegator keeps its position ahead of the style layout",
        ) {
            layout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .amount
        }
    }
}

private data class InsetDelegator(
    val amount: Int,
) : SwingModifier.NodeElement<Component, InsetDelegatorNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val name: String get() = "insetDelegator"

    override val heldProperties: Set<String> get() = emptySet()

    override fun create(): InsetDelegatorNode = InsetDelegatorNode()

    override fun update(node: InsetDelegatorNode) = node.declare(listOf(Inset(amount)))
}

private class InsetDelegatorNode : DelegatingNode<Component>() {
    fun declare(layout: List<ParentLayoutElement>) = declareLayoutElements(layout)
}
