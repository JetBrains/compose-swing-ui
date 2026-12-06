// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.BorderFactory
import javax.swing.JLabel
import javax.swing.border.Border
import javax.swing.plaf.BorderUIResource
import kotlin.test.Test

/** What a declared border answers when the border it replaced or was replaced by is a look and feel's. */
class BorderRewriteTest {
    @Test
    fun aDeclaredBorderReplacesAUIResourceBorderThatTheHostClears() = runComposeSwingTest {
        val declared: Border = BorderUIResource.EmptyBorderUIResource(2, 2, 2, 2)
        setContent { Label("target", modifier = SwingModifier.styleable(TestNodeKind) { border(declared) }) }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(declared) { border }

        label.fetch().border = null

        label.assertProperty(declared, "clearing a UIResource border replays the declaration") { border }
    }

    @Test
    fun aHostBorderReplacingAUIResourceBorderStandsUntilTheDeclarationChanges() = runComposeSwingTest {
        var declared by mutableStateOf<Border>(BorderUIResource.EmptyBorderUIResource(2, 2, 2, 2))
        setContent { Label("target", modifier = SwingModifier.styleable(TestNodeKind) { border(declared) }) }
        val label = onNodeOfType<JLabel>()
        val host = BorderFactory.createLineBorder(Color.RED)

        label.fetch().border = host

        label.assertProperty(host, "a host border replacing a UIResource border is not replaced") { border }

        val next = BorderUIResource.EmptyBorderUIResource(3, 3, 3, 3)
        declared = next
        awaitIdle()

        label.assertProperty(next, "a changed declaration is written") { border }
    }
}
