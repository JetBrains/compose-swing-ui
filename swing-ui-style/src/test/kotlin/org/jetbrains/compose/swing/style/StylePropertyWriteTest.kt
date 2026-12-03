// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Component
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

class StylePropertyWriteTest {
    @Test
    fun clientPropertiesOfDifferentKeysInOneStyleBothReachTheComponent() = runComposeSwingTest {
        setContent {
            Label(
                "label",
                style = {
                    StyledClientA.provide("one")
                    StyledClientB.provide("two")
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("one") { getClientProperty("a") }
        label.assertProperty("two") { getClientProperty("b") }
    }

    @Test
    fun removingALaterOverrideWritesTheStyleNameAndChangedForegroundOnce() = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val writes = mutableListOf<String>()
        setContent {
            val color = if (changed) Color.BLUE else Color.RED
            val styled =
                SwingModifier.styleable {
                    StyledNameProperty.provide("style")
                    foreground(color)
                }
            SwingNode(
                factory = { recordingLabel(writes).apply { name = "initial" } },
                modifier = if (changed) styled else styled.property(NameDescriptor, "override"),
            )
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("override") { name }
        label.assertProperty(Color.RED) { foreground }
        writes.clear()

        changed = true
        awaitIdle()

        assertEquals(listOf("name=style", "foreground=${Color.BLUE}"), writes)
        label.assertProperty("style") { name }
        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun removingAnEarlierWriterWritesOnlyTheChangedForeground() = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val writes = mutableListOf<String>()
        setContent {
            val earlier = if (changed) SwingModifier else SwingModifier.property(NameDescriptor, "earlier")
            val color = if (changed) Color.BLUE else Color.RED
            SwingNode(
                factory = { recordingLabel(writes) },
                modifier =
                    earlier.styleable {
                        StyledNameProperty.provide("styled")
                        foreground(color)
                    },
            )
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("styled") { name }
        label.assertProperty(Color.RED) { foreground }
        writes.clear()

        changed = true
        awaitIdle()

        assertEquals(listOf("foreground=${Color.BLUE}"), writes)
        label.assertProperty("styled") { name }
        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aChangedStaticLocalWritesEachChangedSlotOnceWithItsWinner() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val writes = mutableListOf<String>()
        val style =
            SwingStyle<ContainerStyleScope> {
                foreground(if (LocalName.currentValue == "second") Color.BLUE else Color.RED)
                StyledLocalNameProperty.provide(Unit)
            }
        setContent {
            CompositionLocalProvider(LocalName provides value) {
                SwingNode(
                    factory = { recordingLabel(writes) },
                    modifier = SwingModifier.styleable(style) then LocalNameElement("direct", LocalName),
                )
            }
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("direct:first") { name }
        writes.clear()

        value = "second"
        awaitIdle()

        assertEquals(setOf("foreground=${Color.BLUE}", "name=direct:second"), writes.toSet())
        assertEquals(2, writes.size, "each changed slot is written once")
        label.assertProperty("direct:second") { name }
    }

    @Test
    fun anInheritedLocalWritesTheWinnerOnceAcrossANestedComposition() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val inheritedName = compositionLocalOf { "default" }
        val writes = mutableListOf<String>()
        val styledName = stylePropertyOf<Unit> { LocalNameElement("style", inheritedName) }
        val style = SwingStyle<ContainerStyleScope> { styledName.provide(Unit) }
        lateinit var parentContext: CompositionContext
        setContent {
            CompositionLocalProvider(inheritedName provides value) {
                parentContext = rememberCompositionContext()
            }
        }

        val handle =
            JPanel().setContent(parent = parentContext) {
                SwingNode(
                    factory = { recordingLabel(writes) },
                    modifier = SwingModifier.styleable(style) then LocalNameElement("direct", inheritedName),
                )
            }
        try {
            awaitIdle()
            val label = onNodeOfType<RecordingLabel>()
            label.assertProperty("direct:first") { name }
            writes.clear()

            value = "second"
            awaitIdle()

            assertEquals(listOf("name=direct:second"), writes)
            label.assertProperty("direct:second") { name }
        } finally {
            handle.dispose()
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aShadowedStyleChangeWritesNothingAfterTheFinalMountWrite(readInComposition: Boolean) = runComposeSwingTest {
        val writes = mutableListOf<String>()
        var color by mutableStateOf(Color.RED)
        val observed = SwingStyle<SwingComponentStyleScope> { foreground(color) }
        setContent {
            val earlier =
                if (readInComposition) {
                    val declared = color
                    SwingStyle { foreground(declared) }
                } else {
                    observed
                }
            SwingNode(
                factory =
                    {
                        RecordingLabel().apply {
                            foreground = Color.GREEN
                            onWrite = writes::add
                        }
                    },
                modifier =
                    SwingModifier.styleable(earlier) then
                        SwingModifier.property(ComponentProperties.foreground, Color.BLUE),
            )
        }

        assertEquals(listOf("foreground=${Color.BLUE}"), writes)
        writes.clear()
        color = Color.ORANGE
        awaitIdle()

        assertEquals(emptyList(), writes)
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { foreground }
    }
}

private val LocalName = staticCompositionLocalOf { "default" }

private val NameDescriptor =
    ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }, { label, value -> label.name = value })

private val StyledNameProperty = stylePropertyOf(NameDescriptor)
private val StyledLocalNameProperty = stylePropertyOf<Unit> { LocalNameElement("style", LocalName) }

private fun recordingLabel(writes: MutableList<String>) = RecordingLabel().also { it.onWrite = writes::add }

private class RecordingLabel : JLabel() {
    // Null while the constructor installs the look-and-feel colors, so those writes are not recorded.
    var onWrite: ((String) -> Unit)? = null

    override fun setName(name: String?) {
        super.setName(name)
        onWrite?.invoke("name=$name")
    }

    override fun setForeground(foreground: Color?) {
        super.setForeground(foreground)
        onWrite?.invoke("foreground=$foreground")
    }
}

/** Contributes `"$source:<value of local>"` to the component name. */
private class LocalNameElement(
    private val source: String,
    private val local: CompositionLocal<String>,
) : SwingModifier.NodeElement<Component, LocalNameElement.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val name: String get() = source

    override val declaredValues: Map<String, CompositionLocal<String>> get() = mapOf("local" to local)

    override fun create(): Node = Node(source, local)

    override fun update(node: Node) = Unit

    override fun equals(other: Any?): Boolean =
        other is LocalNameElement && source == other.source && local === other.local

    override fun hashCode(): Int = 31 * source.hashCode() + System.identityHashCode(local)

    class Node(
        private val source: String,
        private val local: CompositionLocal<String>,
    ) : SwingModifier.ComponentNode<Component>(),
        PropertyModifierNode,
        CompositionLocalConsumerModifierNode {
        override fun ComponentPropertyScope.applyProperties() {
            set(NameDescriptor, "$source:${currentValueOf(local)}")
        }
    }
}

private val StyledClientA =
    stylePropertyOf<String> { value ->
        val modifier = SwingModifier.clientProperty("a", value)
        checkNotNull(modifier.foldIn<SwingModifier.Element?>(null) { _, element -> element })
    }

private val StyledClientB =
    stylePropertyOf<String> { value ->
        val modifier = SwingModifier.clientProperty("b", value)
        checkNotNull(modifier.foldIn<SwingModifier.Element?>(null) { _, element -> element })
    }
