// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.fixtures.style

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.fixtures.ComposableFixture
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.animate
import org.jetbrains.compose.swing.style.foreground
import org.jetbrains.compose.swing.style.styleable
import java.awt.Color
import javax.swing.JLabel

/** The text of the host label, shared by the composable and the raw Swing label. */
private const val HOST_TEXT = "Animated style"

/** The parameters [AnimatedStyleFixture] varies: the foreground color that the animated style moves to. */
public data class AnimatedStyleParameters(
    val color: Color,
)

/** A [Label] whose container style animates its foreground against a raw [JLabel] with the same final foreground. */
public object AnimatedStyleFixture : ComposableFixture<AnimatedStyleParameters, JLabel>(
    initial = AnimatedStyleParameters(color = Color.RED),
) {
    /** The single-change copies of [initial], one for each parameter. */
    override val alternatives: List<AnimatedStyleParameters> =
        listOf(
            initial.copy(color = Color.BLUE),
        )

    @Composable
    override fun Content(parameters: AnimatedStyleParameters): Unit = Content(parameters.color)

    /** Composes a [Label] whose container style animates its foreground to [color]. */
    @Composable
    public fun Content(color: Color) {
        Label(
            text = HOST_TEXT,
            modifier = SwingModifier.styleable { animate(tween(32)) { foreground(color) } },
        )
    }

    /** Builds a bare [JLabel] showing the host text, before any of the fixture's values are applied. */
    override fun createRawSwing(): JLabel = JLabel(HOST_TEXT)

    /** Sets the foreground of [component] to the target color, which is the end state the animation settles at. */
    override fun updateRawSwing(
        component: JLabel,
        parameters: AnimatedStyleParameters,
    ) {
        component.foreground = parameters.color
    }
}
