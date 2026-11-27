// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.onChild
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JToolBar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * What a container under test is declared with: the name element it carries, unless [declaredName] is null.
 *
 * Equal scopes hold equal names, so a recomposition that leaves the name alone skips the content composed in it.
 */
@Immutable
class DeclaredNameScope internal constructor(
    private val declaredName: String?,
) {
    fun SwingModifier.named(): SwingModifier = declaredName?.let { name(it) } ?: this

    override fun equals(other: Any?): Boolean = other is DeclaredNameScope && other.declaredName == declaredName

    override fun hashCode(): Int = declaredName.hashCode()
}

/**
 * A container's `modifier` is composition state like any other: the property an element carries
 * reaches the container on the composition that declares it, follows a later value, and is handed
 * back to what the container held on its own once the element is dropped.
 *
 * Each test drives one container through those steps with a name element, reading the name
 * off the live component.
 */
class LayoutModifierReactivityTest {
    /**
     * Declares [container] with a name element, then asserts the component [target] resolves
     * reports the declared name, follows a second one, and reports none once the element is dropped.
     */
    private suspend fun ComposeSwingTest.assertTheModifierIsFollowed(
        subject: String,
        target: ComposeSwingTest.() -> JComponent = { onRoot().onChild().fetch<JComponent>() },
        container: @Composable DeclaredNameScope.() -> Unit,
    ) {
        var declared by mutableStateOf<String?>("first")
        setContent { DeclaredNameScope(declared).container() }

        assertEquals("first", target().name, "$subject: the declared name")

        declared = "second"
        awaitIdle()
        assertEquals("second", target().name, "$subject: the name after the element changed")

        declared = null
        awaitIdle()
        assertNull(target().name, "$subject: the name after the element was dropped")
    }

    @TestFactory
    fun containersFollowTheirModifier(): List<DynamicTest> =
        listOf<Pair<String, @Composable DeclaredNameScope.() -> Unit>>(
            "PanelLayout.Border" to {
                Panel(PanelLayout.Border(), modifier = SwingModifier.named()) { Label("child", SwingModifier.center()) }
            },
            "Box" to {
                Panel(PanelLayout.Box(), modifier = SwingModifier.named()) { Label("child") }
            },
            "Row" to {
                Panel(PanelLayout.Box(axis = BoxLayout.X_AXIS), modifier = SwingModifier.named()) { Label("child") }
            },
            "PanelLayout.Card" to {
                Panel(PanelLayout.Card(selectedCard = "only"), modifier = SwingModifier.named()) {
                    Label("child", SwingModifier.card("only"))
                }
            },
            "PanelLayout.Flow" to {
                Panel(PanelLayout.Flow(), modifier = SwingModifier.named()) { Label("child") }
            },
            "PanelLayout.GridBag" to {
                Panel(PanelLayout.GridBag, modifier = SwingModifier.named()) { Label("child", SwingModifier.item()) }
            },
            "PanelLayout.Grid" to {
                Panel(PanelLayout.Grid(), modifier = SwingModifier.named()) { Label("child") }
            },
            "ScrollPane" to {
                ScrollPane(modifier = SwingModifier.named()) { Viewport { Label("child") } }
            },
            "SplitPane" to {
                SplitPane(modifier = SwingModifier.named()) {
                    Label("A", SwingModifier.first())
                    Label("B", SwingModifier.second())
                }
            },
            "TabbedPane" to {
                TabbedPane(
                    selectedIndex = 0,
                    onSelectedIndexChange = {},
                    modifier = SwingModifier.named(),
                ) { Label("child", SwingModifier.tab("General")) }
            },
            "ToolBar" to {
                ToolBar(modifier = SwingModifier.named(), floatable = false) { Label("child") }
            },
        ).map { (subject, container) ->
            dynamicTest(subject) {
                runComposeSwingTest { assertTheModifierIsFollowed(subject, container = container) }
            }
        }

    @Test
    fun aToolBarSeparatorFollowsItsModifier() = runComposeSwingTest {
        assertTheModifierIsFollowed(
            subject = "ToolBarSeparator",
            target = { onNodeOfType<JToolBar.Separator>().fetch() },
        ) {
            ToolBar(floatable = false) { ToolBarSeparator(modifier = SwingModifier.named()) }
        }
    }
}
