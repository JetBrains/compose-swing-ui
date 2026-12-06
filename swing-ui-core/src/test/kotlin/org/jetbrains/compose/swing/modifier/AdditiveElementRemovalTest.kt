// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import kotlin.test.Test

class AdditiveElementRemovalTest {
    @Test
    fun removingTheAdditiveWriterLeavesTheCurrentKeyedName() = runComposeSwingTest {
        var earlier by mutableStateOf("A1")
        var later by mutableStateOf("B1")
        var includeAdditive by mutableStateOf(true)
        setContent {
            val additive = if (includeAdditive) SwingModifier.additiveName("W1") else SwingModifier
            Label(
                "A W B",
                modifier =
                    SwingModifier
                        .property(NameDeclarationA, "A1")
                        .then(additive)
                        .property(NameDeclarationB, later),
            )
            Label("A W", modifier = SwingModifier.property(NameDeclarationA, earlier).then(additive))
        }
        val withLater = onNodeWithText("A W B")
        val withoutLater = onNodeWithText("A W")
        withLater.assertProperty("B1") { name }
        withoutLater.assertProperty("W1") { name }

        later = "B3"
        earlier = "A2"
        awaitIdle()
        withLater.assertProperty("B3") { name }

        includeAdditive = false
        awaitIdle()

        withLater.assertProperty("B3") { name }
        withoutLater.assertProperty("A2") { name }
    }
}
