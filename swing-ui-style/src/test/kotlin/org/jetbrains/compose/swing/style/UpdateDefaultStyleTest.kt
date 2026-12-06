// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import kotlin.test.Test

internal class UpdateDefaultStyleTest {
    @Test
    fun aChangedKindDefaultKeepsTheCallersUnchangedBackground() = runComposeSwingTest {
        var default by mutableStateOf(Color.RED)
        setContent {
            val kind = remember { probeKind { background(default) } }
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable(
                        kind,
                        remember { SwingStyle<ProbeScope> { background(Color.BLUE) } },
                    ),
            )
        }
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }

        default = Color.GREEN
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(
            Color.BLUE,
            "the caller's style wins over a changed default",
        ) { background }
    }

    @Test
    fun removingTheCallersStyleShowsTheLatestKindDefault() = runComposeSwingTest {
        var default by mutableStateOf(Color.RED)
        var styled by mutableStateOf(true)
        setContent {
            val kind = remember { probeKind { background(default) } }
            val callerStyle = remember { SwingStyle<ProbeScope> { background(Color.BLUE) } }
            SwingNode(
                factory = { JLabel() },
                modifier = SwingModifier.styleable(kind, if (styled) callerStyle else SwingStyle),
            )
        }
        awaitIdle()
        default = Color.GREEN
        awaitIdle()

        styled = false
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(Color.GREEN, "the kind's default shows once the caller's style is gone") {
            background
        }
    }
}
