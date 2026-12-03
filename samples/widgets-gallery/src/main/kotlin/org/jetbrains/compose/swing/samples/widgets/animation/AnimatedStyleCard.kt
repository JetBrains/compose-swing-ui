// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.samples.widgets.animation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.ToggleButton
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.foundation.layout.ColumnScope
import org.jetbrains.compose.swing.samples.widgets.ExampleCard
import org.jetbrains.compose.swing.samples.widgets.WrappedCaption
import org.jetbrains.compose.swing.style.animate
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.foreground
import org.jetbrains.compose.swing.style.opaque
import org.jetbrains.compose.swing.style.preferredSize
import java.awt.Dimension

// animate in a style moves each property its block writes to the new value instead of writing it at
// once. The first Label's foreground is written in both states, so every change eases between two
// colors. The second Label's background is written only while the alert is on: when the declaration
// leaves, the property eases back to the value the Label held before. `opaque` has no interpolation, so
// inside the block it would switch only at half of the animation and the Label would paint no background
// while it eases in; it is written plainly, in both states, outside the block.
@Composable
internal fun ColumnScope.AnimatedStyleCard() {
    ExampleCard("animate in a style (colors that ease, and ease back)") {
        var alert by remember { mutableStateOf(false) }

        WrappedCaption(
            "Switch the alert: the first label's text color eases between two colors, and the second " +
                "label's highlight eases in, then eases back to the background it started with when the " +
                "alert is switched off.",
        )
        Panel {
            Label(
                text = "Build status",
                style = {
                    animate(tween(durationMillis = STYLE_MILLIS)) {
                        foreground(if (alert) rampStart else rampEnd)
                    }
                },
            )
            Label(
                text = "Highlight",
                style = {
                    preferredSize(Dimension(140, 36))
                    opaque(true)
                    if (alert) {
                        animate(tween(durationMillis = STYLE_MILLIS)) {
                            background(rampEnd)
                        }
                    }
                },
            )
        }
        Panel {
            ToggleButton(text = "Alert", selected = alert, onSelectedChange = { alert = it })
        }
    }
}

/** How long the style animations of [AnimatedStyleCard] take, in both directions. */
private const val STYLE_MILLIS = 500
