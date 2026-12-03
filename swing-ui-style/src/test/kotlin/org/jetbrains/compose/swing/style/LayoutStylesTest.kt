// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onChild
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.withRecordedRepaints
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.awt.BorderLayout
import java.awt.Component
import java.awt.ComponentOrientation
import javax.swing.JLabel
import javax.swing.JLayeredPane
import javax.swing.JPanel
import kotlin.test.Test

class LayoutStylesTest {
    @TestFactory
    fun eachSetterWritesRewritesAndRestores(): List<DynamicTest> = setterCaseTests(setterCases())

    @Test
    fun aLabelTakesTheOrientationItsContainerSets() = runComposeSwingTest {
        var orientation: ComponentOrientation? by mutableStateOf(ComponentOrientation.RIGHT_TO_LEFT)
        setContent {
            Panel(style = { orientation?.let { componentOrientation(it) } }) { Label("inherits") }
        }
        onNodeOfType<JLabel>().assertProperty(ComponentOrientation.RIGHT_TO_LEFT) { componentOrientation }

        orientation = ComponentOrientation.LEFT_TO_RIGHT
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(ComponentOrientation.LEFT_TO_RIGHT, "a changed value reaches the label") {
            componentOrientation
        }

        orientation = null
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(ComponentOrientation.UNKNOWN, "the label gives back its own once unset") {
            componentOrientation
        }
    }

    @Test
    fun togglingComponentOrientationRequestsRelayoutAndSwapsLineStartLineEndEdges() = runComposeSwingTest {
        var rtl by mutableStateOf(false)

        setContent {
            SwingNode(
                factory = {
                    JPanel(BorderLayout()).also {
                        it.add(JLabel("leading").apply { name = "leading" }, BorderLayout.LINE_START)
                        it.add(JLabel("trailing").apply { name = "trailing" }, BorderLayout.LINE_END)
                    }
                },
                modifier =
                    SwingModifier.styleable {
                        componentOrientation(
                            if (rtl) ComponentOrientation.RIGHT_TO_LEFT else ComponentOrientation.LEFT_TO_RIGHT,
                        )
                    },
            )
        }

        val panel = onRoot().onChild().assertIsOfType<JPanel>()
        panel.assertProperty(true, "Under LTR, LINE_START should sit left of LINE_END.") {
            components.single { it.name == "leading" }.x < components.single { it.name == "trailing" }.x
        }

        withRecordedRepaints { recorded ->
            rtl = true
            awaitIdle()
            panel.assertProperty(true, "Toggling componentOrientation must request a layout pass.") {
                this in recorded.relayouts
            }
        }

        panel.assertProperty(true, "After toggling to RTL, LINE_START should sit right of LINE_END.") {
            components.single { it.name == "leading" }.x > components.single { it.name == "trailing" }.x
        }
    }
}

private fun setterCases(): List<SetterCase> = listOf(
    layoutCase("enabled", first = false, second = true, read = { it.isEnabled }) { enabled(it) },
    layoutCase("focusable", first = false, second = true, read = { it.isFocusable }) { focusable(it) },
    layoutCase("visible", first = false, second = true, read = { it.isVisible }) { visible(it) },
    layoutCase(
        "componentOrientation",
        ComponentOrientation.RIGHT_TO_LEFT,
        ComponentOrientation.LEFT_TO_RIGHT,
        { it.componentOrientation },
    ) { componentOrientation(it) },
)

internal inline fun <reified V : Any> layoutCase(
    name: String,
    first: V,
    second: V,
    noinline read: (Component) -> Any?,
    noinline set: ComponentStyleScope.(V) -> Unit,
): SetterCase = SetterCase(name, first, second, { onNodeWithTag(name).assertIsOfType<JLabel>() }, read) { value ->
    LayeredPane {
        Label(
            text = name,
            modifier = SwingModifier.testTag(name).layer(JLayeredPane.DEFAULT_LAYER),
            style = { (value() as V?)?.let { set(it) } },
        )
    }
}
