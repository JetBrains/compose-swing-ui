// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.assertPixelColor
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.composed
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.test.screenshot.captureToImage
import java.awt.Color
import javax.swing.JLabel
import javax.swing.JScrollPane
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** A [composed] entry beside properties a node's style declares applies and leaves on its own. */
class ComposedModifierStyleTest {
    @Test
    fun aPropertyAFactoryReturnsIsPaintedAndLeavesWithTheEntry() = runComposeSwingTest {
        var declared by mutableStateOf(false)
        setContent {
            val base = SwingModifier.testTag("composed")
            Label(
                "",
                modifier = if (declared) base.composed { property(OpaqueDescriptor, true) } else base,
                style = {
                    preferredSize(32, 32)
                    background(Color.RED)
                },
            )
        }
        val undecorated = onNodeWithTag("composed").captureToImage().getRGB(16, 16)

        declared = true
        awaitIdle()
        onNodeWithTag("composed").captureToImage().assertPixelColor(Color.RED, 16, 16)

        declared = false
        awaitIdle()
        assertEquals(
            undecorated,
            onNodeWithTag("composed").captureToImage().getRGB(16, 16),
            "the opacity the entry declared is restored once the entry leaves the modifier",
        )
    }

    @Test
    fun aScrollPaneTakesARegionDeclaredThroughAFactory() = runComposeSwingTest {
        val tag = "pane"
        setContent {
            ScrollPane(modifier = SwingModifier.testTag(tag)) {
                Label("", modifier = SwingModifier.composed { rowHeader() }, style = { preferredSize(32, 32) })
            }
        }

        assertSame(
            onNodeOfType<JLabel>().fetch(),
            onNodeWithTag(tag).fetch<JScrollPane>().rowHeader?.view,
            "the label the factory declares a row header is the pane's row header",
        )
    }
}
