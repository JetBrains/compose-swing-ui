// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.CheckBox
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.core.SwingRecomposer
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.singleWidget
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

class ObservedSettleTest {
    @Test
    fun aMirrorReportSettlesAfterTheRemainingCallbacks() = runSwingTest {
        val host = JPanel()
        val recomposer = SwingRecomposer.create(host)
        val fire = mutableStateOf(false)
        var caption by mutableStateOf("before")
        var captionDuringDrain: String? = null
        var clicked = false
        val outer =
            ObservedCallbackElement {
                if (fire.value && !clicked) {
                    clicked = true
                    (component as JPanel)
                        .components
                        .filterIsInstance<JCheckBox>()
                        .single()
                        .doClick(0)
                }
            }
        val inner =
            ObservedCallbackElement {
                if (fire.value) captionDuringDrain = (component as JLabel).text
            }
        try {
            val content =
                host.setContent(parent = recomposer.compositionContext) {
                    Panel(modifier = SwingModifier then outer) {
                        CheckBox(text = "change", checked = false, onCheckedChange = { caption = "after" })
                        Label(caption, modifier = SwingModifier then inner)
                    }
                }
            try {
                Snapshot.withMutableSnapshot { fire.value = true }

                assertEquals("before", captionDuringDrain)
                val panel = singleWidget(host, JPanel::class.java)
                assertEquals(
                    "after",
                    panel.components
                        .filterIsInstance<JLabel>()
                        .single()
                        .text,
                )
            } finally {
                content.dispose()
            }
        } finally {
            recomposer.dispose()
        }
    }
}
