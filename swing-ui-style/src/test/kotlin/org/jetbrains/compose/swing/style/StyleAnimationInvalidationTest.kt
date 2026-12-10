// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.assertAskedForLayout
import org.jetbrains.compose.swing.assertAskedForNoLayout
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.style.margin
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.withRecordedRepaints
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Insets
import javax.swing.JComponent
import javax.swing.JTextField
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class StyleAnimationInvalidationTest {
    @Test
    fun aBackgroundFrameRepaintsAPlainAwtComponentAndLeavesItsAncestorsValid() = runComposeSwingTest {
        var dark by mutableStateOf(false)
        setContent {
            Panel {
                SwingNode(
                    factory = { PlainBox() },
                    modifier =
                        SwingModifier.styleable(PlainBoxKind) {
                            animate(tween(RAMP_MILLIS)) { background(if (dark) Color.BLACK else Color.WHITE) }
                        },
                )
            }
        }
        val boxNode = onNodeOfType<PlainBox>()
        mainClock.autoAdvance = false
        dark = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        boxNode.fetch().validateFromTheTop()

        val frame =
            withRecordedRepaints {
                mainClock.advanceTimeByFrame()
                it
            }
        boxNode.assertProperty(false, "the frame wrote a color on the way") { background == Color.WHITE }
        boxNode.assertProperty(false, "the frame has not reached the target") { background == Color.BLACK }
        boxNode.assertProperty(
            true,
            "a background frame must ask the container to repaint the component's bounds",
        ) {
            bounds in frame.dirtyRegionsOf(parent as JComponent)
        }
        boxNode.assertProperty(true) {
            frame.assertAskedForNoLayout(parent as JComponent, "a background frame")
            true
        }
        boxNode.assertProperty(true, "a background frame invalidates nothing") {
            withAncestors().all { it.isValid }
        }
    }

    @Test
    fun aFontSizeFrameLaysOutAPlainAwtComponentAgain() = runComposeSwingTest {
        var big by mutableStateOf(false)
        setContent {
            Panel {
                SwingNode(
                    factory = { PlainBox() },
                    modifier =
                        SwingModifier.styleable(PlainBoxKind) {
                            animate(
                                tween(RAMP_MILLIS, easing = LinearEasing),
                            ) { font(if (big) Font(Font.DIALOG, Font.PLAIN, 120) else SmallFont) }
                        },
                )
            }
        }
        val box = onNodeOfType<PlainBox>()
        mainClock.autoAdvance = false
        big = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        box.fetch().validateFromTheTop()

        var before = 0
        box.assertProperty(true) {
            before = invalidations
            true
        }
        mainClock.advanceTimeByFrame()
        box.assertProperty(true, "a font size frame invalidates the component to lay it out again") {
            invalidations > before
        }

        // The font settles back and the hierarchy is laid out again, so the leaving style finds what it found.
        big = false
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        box.fetch().validateFromTheTop()
    }

    @Test
    fun aMarginFrameRevalidatesATextField() = runComposeSwingTest {
        var wide by mutableStateOf(false)
        setContent {
            Panel {
                TextField(
                    rememberDocumentState("padded"),
                    style = {
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                            margin(if (wide) Insets(WIDE, WIDE, WIDE, WIDE) else Insets(0, 0, 0, 0))
                        }
                    },
                )
            }
        }
        val field = onNodeOfType<JTextField>()
        mainClock.autoAdvance = false
        wide = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        field.fetch().validateFromTheTop()

        val frame =
            withRecordedRepaints {
                mainClock.advanceTimeByFrame()
                it
            }
        field.assertProperty(true) {
            frame.assertAskedForLayout(this, "a margin frame")
            true
        }
    }
}

/** A lightweight AWT component, which Swing's own setters do not repaint or revalidate; it is as tall as its font. */
private class PlainBox : Component() {
    var invalidations = 0
        private set

    override fun invalidate() {
        invalidations++
        super.invalidate()
    }

    override fun getPreferredSize(): Dimension = Dimension(20, font.size)
}

/** The style kind of [PlainBox], which is not a [JComponent]. */
private val PlainBoxKind =
    SwingStyleKind<ComponentStyleScope, Unit>({ base, _ -> object : ComponentStyleScope by base {} })

/** This component and every container above it. */
private fun Component.withAncestors(): Sequence<Component> = generateSequence(this) { it.parent }

/** Lays out the whole hierarchy this component stands in, so a frame's invalidation shows on its own. */
private fun Component.validateFromTheTop() {
    withAncestors().last().validate()
    assertTrue(withAncestors().all { it.isValid }, "the hierarchy is laid out before the frame")
}
