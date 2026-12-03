// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.components.style.Labels
import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.SwingRecomposer
import org.jetbrains.compose.swing.core.awaitUntil
import org.jetbrains.compose.swing.modifier.ModifierInfo
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.tooling.composedNode
import org.jetbrains.compose.swing.tooling.isDebugInspectorInfoEnabled
import java.awt.Color
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

private const val CHAIN_LABEL_TAG = "chain-label"

/**
 * Whether a component carries the style node of the style module, seen through the chain its node answers
 * with: the style node stands in it as the `styleable` element exactly while the node is installed.
 */
class StyleSlotInstallationTest {
    @AfterTest
    fun turnInspectionOff() = runSwingTest { isDebugInspectorInfoEnabled = false }

    @Test
    fun aComponentDeclaredWithNoModifierUnderNoPublisherInstallsNoStyleNode() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent { Label(text = "hello") }

        onNodeOfType<JLabel>().assertProperty(
            false,
            "a modifier-free label under no publisher installs no style node",
        ) { holdsStyleNode() }
    }

    @Test
    fun aProviderAddedAndRemovedInstallsAndUninstallsTheStyleNodeOfEachLabelBelowIt() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        var providing by mutableStateOf(false)
        setContent {
            Panel(style = { if (providing) provideNestedStyle(Labels) { background(Color.RED) } }) {
                Label("first")
                Label("second")
            }
        }
        val texts = listOf("first", "second")
        texts.forEach { text ->
            onNodeWithText(text)
                .assertIsOfType<JLabel>()
                .assertProperty(false, "no provider installs no style node") { holdsStyleNode() }
        }

        providing = true
        awaitIdle()
        texts.forEach { text ->
            onNodeWithText(text)
                .assertIsOfType<JLabel>()
                .assertProperty(true, "a provider installs one") { holdsStyleNode() }
        }

        providing = false
        awaitIdle()
        texts.forEach { text ->
            onNodeWithText(text)
                .assertIsOfType<JLabel>()
                .assertProperty(false, "removing the provider uninstalls it") { holdsStyleNode() }
        }

        providing = true
        awaitIdle()
        texts.forEach { text ->
            onNodeWithText(text)
                .assertIsOfType<JLabel>()
                .assertProperty(true, "and adding it again installs it again") { holdsStyleNode() }
        }
    }

    @Test
    fun unstyledComponentsOfOneKindShareTheirStyleSlot() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent {
            Panel(style = { provideNestedStyle(Labels) { background(Color.RED) } }) {
                Label(text = "first")
                Label(text = "second")
            }
        }

        val first = onNodeWithText("first").fetch<JLabel>().inspectedElements().last()
        onNodeWithText("second").assertIsOfType<JLabel>().assertProperty(
            true,
            "labels declaring no style stand under one style declaration",
        ) { inspectedElements().last() === first }
    }

    @Test
    fun aProvidedStyleAddsNoElementToTheChain() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        setContent {
            Panel(style = { provideNestedStyle(Labels) { background(Color.RED) } }) {
                Label("hello", modifier = SwingModifier.testTag(CHAIN_LABEL_TAG).name("greeting"))
            }
        }

        onNodeWithTag(CHAIN_LABEL_TAG).assertIsOfType<JLabel>().apply {
            assertProperty(Color.RED, "the provided style reaches the label") { background }
            assertProperty(
                listOf("testTag", "name", "styleable"),
                "the chain is the caller's modifier and the style slot; a provided style adds nothing to it",
            ) { inspectedElements().map { it.name } }
        }
    }

    @Test
    fun aStyledComponentReportsItsStyleAsTheLastElementOfItsChain() = runComposeSwingTest {
        isDebugInspectorInfoEnabled = true
        val style = SwingStyle<LabelStyleScope> { background(Color.RED) }
        setContent { Label("hello", modifier = SwingModifier.testTag(CHAIN_LABEL_TAG), style = style) }

        onNodeWithTag(CHAIN_LABEL_TAG).assertIsOfType<JLabel>().apply {
            assertProperty(
                listOf("testTag", "styleable"),
                "the style stands after the modifier as one element; the properties it sets are not elements",
            ) { inspectedElements().map { it.name } }
            assertProperty(true, "the style element reports the style the caller passed") {
                inspectedElements().last().declaredValues["style"] === style
            }
            assertProperty(Color.RED) { background }
        }
    }

    @Test
    fun aStyleBearingChainAttachedWholeReportsEachDeclarationUnderAnIdentityOfItsOwn() = runSwingTest {
        val diagnostics = RecordingDiagnostics()
        var declared by mutableStateOf(true)
        mounted(
            diagnostics,
            {
                Label(
                    "target",
                    modifier = if (declared) SwingModifier.name("declared") else SwingModifier,
                    style = { if (declared) background(Color.RED) },
                )
            },
        ) {
            assertEquals(3, diagnostics.declared.size, "the name, the wrapper and the property are each declared once")
            assertEquals(3, diagnostics.declared.toSet().size)
            val components = diagnostics.declared.mapTo(HashSet()) { it.component }
            assertEquals(1, components.size)
            assertEquals(setOf("name", "styleable", "background"), diagnostics.modifiers.map { it.name }.toSet())

            val leaving =
                diagnostics.declared
                    .filterIndexed { index, _ -> diagnostics.modifiers[index].name != "styleable" }
                    .toSet()

            declared = false
            awaitUntil("the name and the property are restored") { diagnostics.restored.size == 2 }
            assertEquals(leaving, diagnostics.restored.toSet())
        }
    }
}

private fun JComponent.holdsStyleNode(): Boolean = inspectedElements().any { it.name == "styleable" }

/** The modifier's entries that describe themselves, in declaration order. */
private fun JComponent.inspectedElements(): List<SwingModifier.InspectableElement> {
    val node = assertNotNull(composedNode(), "no composition declared $this")
    return node.modifier.foldIn(mutableListOf()) { elements, element ->
        elements.apply { if (element is SwingModifier.InspectableElement) add(element) }
    }
}

/** Mounts [content] over a recomposer that reports to [diagnostics], runs [body], and disposes both. */
private suspend fun mounted(
    diagnostics: SwingCompositionDiagnostics,
    content: @Composable () -> Unit,
    body: suspend () -> Unit,
) {
    val recomposer = SwingRecomposer.create(JPanel(), effectContext = diagnostics)
    val handle = JPanel().setContent(parent = recomposer.compositionContext, content = content)
    try {
        body()
    } finally {
        handle.dispose()
        recomposer.dispose()
    }
}

/** Records every declaration the composition reports, with the element each write was made for. */
private class RecordingDiagnostics : SwingCompositionDiagnostics {
    val declared = mutableListOf<ModifierInfo>()
    val modifiers = mutableListOf<SwingModifier.NodeElement<*, *>>()
    val restored = mutableListOf<ModifierInfo>()

    override fun declaring(
        info: ModifierInfo,
        write: () -> Unit,
    ) {
        declared += info
        modifiers += info.modifier
        write()
    }

    override fun restoring(
        info: ModifierInfo,
        restore: () -> Unit,
    ) {
        restored += info
        restore()
    }
}
