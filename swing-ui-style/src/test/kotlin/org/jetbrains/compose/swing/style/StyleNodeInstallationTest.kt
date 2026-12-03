// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.style.Labels
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.UIManager
import kotlin.test.Test
import kotlin.test.assertEquals

class StyleNodeInstallationTest {
    @Test
    fun aProviderAddedAndRemovedStylesAndRestoresEachLabelBelowIt() = runComposeSwingTest {
        var providing by mutableStateOf(false)
        var color by mutableStateOf(Color.RED)
        val backgroundWrites = mutableListOf<Any?>()
        setContent {
            Panel(style = { if (providing) provideNestedStyle(Labels) { background(color) } }) {
                Label(
                    "first",
                    modifier = SwingModifier.propertyChangeListener("background") { backgroundWrites += it.newValue },
                )
                Label("second")
            }
        }
        val original = UIManager.getColor("Label.background")
        val texts = listOf("first", "second")

        fun assertLabels(
            background: Color,
            message: String,
        ) = texts.forEach { text -> onNodeWithText(text).assertProperty(background, message) { this.background } }

        assertLabels(original, "no provider leaves each label unstyled")

        providing = true
        awaitIdle()
        assertLabels(Color.RED, "a provider styles each label below it")

        color = Color.BLUE
        awaitIdle()
        assertLabels(Color.BLUE, "a state the provided style reads resolves it again")

        providing = false
        awaitIdle()
        assertLabels(original, "removing the provider restores each label")

        backgroundWrites.clear()
        color = Color.GREEN
        awaitIdle()
        assertEquals(emptyList(), backgroundWrites, "a state the removed style read writes nothing")
        assertLabels(original, "and leaves each label restored")

        providing = true
        awaitIdle()
        assertLabels(Color.GREEN, "adding it again styles with the current state")
    }
}
