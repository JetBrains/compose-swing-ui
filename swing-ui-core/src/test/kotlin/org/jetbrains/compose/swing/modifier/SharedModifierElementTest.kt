// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test

private const val SHARED_CLIENT_PROPERTY_KEY = "shared"

/**
 * One modifier value handed to several components: each keeps its own applied state, follows the
 * shared declaration on every change, and is restored on its own when the declaration leaves.
 */
class SharedModifierElementTest {
    private val opaque =
        ComponentPropertyDescriptor<JLabel, Boolean>(
            "opaque",
            { it.isOpaque },
            { label, value -> label.isOpaque = value },
        )

    @Test
    fun oneModifierInstanceDrivesEveryComponentItIsGivenTo() = runComposeSwingTest {
        var shown by mutableStateOf(true)
        setContent {
            // One instance on purpose: rebuilt each pass with no per-node state, so the multi-node report is expected.
            @Suppress("RememberedSwingModifier")
            val gated = SwingModifier.property(opaque, shown).clientProperty(SHARED_CLIENT_PROPERTY_KEY, "value")
            Label(text = "a", modifier = SwingModifier.name("a") then gated)
            Label(text = "b", modifier = SwingModifier.name("b") then gated)
            Label(text = "c", modifier = SwingModifier.name("c") then gated)
        }

        for (id in listOf("a", "b", "c")) {
            onNodeWithName(id).assertIsOfType<JLabel>().apply {
                assertProperty(true, "$id starts opaque") { isOpaque }
                assertProperty("value", "$id took the shared client property") {
                    getClientProperty(SHARED_CLIENT_PROPERTY_KEY)
                }
            }
        }

        shown = false
        awaitIdle()

        for (id in listOf("a", "b", "c")) {
            onNodeWithName(id).assertProperty(false, "$id followed the shared change") { isOpaque }
        }

        shown = true
        awaitIdle()

        for (id in listOf("a", "b", "c")) {
            onNodeWithName(id).assertProperty(true, "$id followed the shared change back") { isOpaque }
        }
    }

    @Test
    fun aSharedElementLeavingTheChainRestoresEveryComponentThatCarriedIt() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        setContent {
            val shared = SwingModifier.clientProperty(SHARED_CLIENT_PROPERTY_KEY, "value")
            Label(text = "a", modifier = SwingModifier.name("a").let { if (styled) it then shared else it })
            Label(text = "b", modifier = SwingModifier.name("b").let { if (styled) it then shared else it })
        }

        for (id in listOf("a", "b")) {
            onNodeWithName(id)
                .assertIsOfType<JLabel>()
                .assertProperty("value", "$id took the shared client property") {
                    getClientProperty(SHARED_CLIENT_PROPERTY_KEY)
                }
        }

        styled = false
        awaitIdle()

        for (id in listOf("a", "b")) {
            onNodeWithName(id).assertIsOfType<JLabel>().assertProperty(
                null,
                "$id is restored to the client property it had before the shared element",
            ) {
                getClientProperty(SHARED_CLIENT_PROPERTY_KEY)
            }
        }
    }
}
