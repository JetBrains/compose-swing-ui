// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.MenuNode
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import kotlin.test.Test
import kotlin.test.assertEquals

class MenuNodeStyleTest {
    @Test
    fun aMenuNodeAppliesItsStyleAfterUpdatesAndWithAnEmptyUpdate() = runComposeSwingTest {
        var color by mutableStateOf(Color.BLUE)
        lateinit var parent: CompositionContext
        setContent { parent = rememberCompositionContext() }
        val popup = JPopupMenu()
        val mount =
            popup.setContent(parent) {
                MenuNode(
                    factory = { JMenuItem("With update") },
                    modifier = SwingModifier.styleable { background(color) },
                    update = { set(Unit) { background = Color.RED } },
                )
                MenuNode(
                    factory = { JMenuItem("Without update") },
                    modifier = SwingModifier.styleable { background(Color.BLUE) },
                )
            }
        try {
            awaitIdle()
            assertEquals(listOf(Color.BLUE, Color.BLUE), popup.components.map { it.background })

            color = Color.GREEN
            awaitIdle()
            assertEquals(listOf(Color.GREEN, Color.BLUE), popup.components.map { it.background })
        } finally {
            mount.dispose()
        }
    }
}
