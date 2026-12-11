// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class StyleKindScopeTest {
    @Test
    fun everyResolveBuildsTheKindScopeAgain() = runComposeSwingTest {
        val color = mutableStateOf("a")
        var scopesBuilt = 0
        val state = Any()
        val stateKind =
            SwingStyleKind<ComponentStyleScope, Any>({ base, _ ->
                scopesBuilt++
                base
            })
        setContent {
            val style = remember { SwingStyle<ComponentStyleScope> { ProbeFirst.provide(color.value) } }
            SwingNode(
                factory = { StyleProbe("probe") },
                modifier = SwingModifier.styleable(stateKind, state, style),
            )
        }
        onProbe("probe").assertProperty("a") { first }
        val built = scopesBuilt
        color.value = "b"
        awaitIdle()
        onProbe("probe").assertProperty("b") { first }
        assertEquals(built + 1, scopesBuilt, "a restyle builds its scope again and keeps none between resolves")
    }
}
