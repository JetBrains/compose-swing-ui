// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test

internal class ComponentStyleSettersTest {
    @Test
    fun multipleStyleSettingsAllApply() = runComposeSwingTest {
        setContent {
            Label(
                "X",
                style = {
                    foreground(Color.RED)
                    background(Color.BLUE)
                    opaque(true)
                },
            )
        }
        onNodeOfType<JLabel>().apply {
            assertProperty(Color.RED, "the foreground setter should apply") { foreground }
            assertProperty(Color.BLUE, "the background setter should apply") { background }
            assertProperty(true, "the opaque setter should apply") { isOpaque }
        }
    }

    @Test
    fun repeatedStyleSettingStillLastWins() = runComposeSwingTest {
        setContent {
            Label(
                "X",
                style = {
                    background(Color.RED)
                    background(Color.BLUE)
                },
            )
        }
        // Repeated setters keep last-wins semantics: the later background wins.
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
    }
}
