// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.animation

import androidx.compose.runtime.key
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.Holder
import org.jetbrains.compose.swing.foundation.layout.assertStockContainerLaysTextOutOnceAtANarrowerWidth
import org.jetbrains.compose.swing.modifier.SwingModifier
import kotlin.test.Test

/**
 * Stock containers holding wrapping text inside animated containers, which a measure that runs before the text reflows
 * must not lay out more than once; see [assertStockContainerLaysTextOutOnceAtANarrowerWidth].
 */
class AnimatedStockContainerResizeTest {
    @Test
    fun `text in a stock container is laid out once at a narrower width when a measure runs before it reflows`() =
        assertStockContainerLaysTextOutOnceAtANarrowerWidth(
            mapOf<String, Holder>(
                "AnimatedVisibility" to { content ->
                    Box(modifier = SwingModifier.placed()) {
                        AnimatedVisibility(visible = true) { Box { content() } }
                    }
                },
                "AnimatedContent" to { content ->
                    Box(modifier = SwingModifier.placed()) {
                        AnimatedContent(targetState = true) { state ->
                            Box { key(state) { content() } }
                        }
                    }
                },
                "Box with animateContentSize" to { content ->
                    Box(modifier = SwingModifier.placed()) {
                        Box(modifier = SwingModifier.animateContentSize()) { content() }
                    }
                },
                "Column with animateContentSize" to { content ->
                    Box(modifier = SwingModifier.placed()) {
                        Column(modifier = SwingModifier.animateContentSize()) { content() }
                    }
                },
            ),
        )
}
