// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.DelegatingNode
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

/** Layouts settling at different times keep the precedence of their positions: the later declaration wins. */
class StyleLayoutPositionAcrossAnimationsTest {
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aLayoutThatSettlesLaterStillWinsByPosition(publishLocals: Boolean) = runComposeSwingTest {
        val slowMillis = 300
        val delegatorInset = 9
        val styleInset = 7
        var entered by mutableStateOf(false)
        val layout = InsetLayout()
        val delegator = stylePropertyOf<Int> { InsetDelegator(it) }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            // A declaration that stays keeps the style node, so the layouts below animate on entry.
                            if (publishLocals) foreground(Color.MAGENTA) else background(Color.CYAN)
                            if (entered) {
                                animate(tween(100, easing = LinearEasing)) { delegator.provide(delegatorInset) }
                                animate(tween(slowMillis, easing = LinearEasing)) { InsetProperty.provide(styleInset) }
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
        mainClock.advanceTimeBy((slowMillis / 3).milliseconds)
        label.assertProperty(
            delegatorInset,
            "the delegator has switched while the style layout still holds, and is the only declaration",
        ) { insetAmount(layout) }
        mainClock.advanceTimeBy((slowMillis * 2).milliseconds)
        awaitIdle()

        label.assertProperty(styleInset, "the later style layout wins once both have switched") { insetAmount(layout) }
    }

    private fun Component.insetAmount(layout: InsetLayout): Int = layout
        .elementsOf(this)
        .filterIsInstance<InsetNode>()
        .single()
        .amount
}

private data class InsetDelegator(
    val amount: Int,
) : SwingModifier.NodeElement<Component, InsetDelegatorNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val name: String get() = "insetDelegator"

    override fun create(): InsetDelegatorNode = InsetDelegatorNode()

    override fun update(node: InsetDelegatorNode) = node.declare(amount)
}

/** Declares an inset under the key of [Inset], as a delegate at its own position. */
private class InsetDelegatorNode : DelegatingNode<Component>() {
    private var inset: InsetNode? = null

    fun declare(amount: Int) {
        val node =
            inset ?: InsetNode(amount, Inset::class.java).also {
                inset = it
                delegate(it)
            }
        node.amount = amount
    }
}
