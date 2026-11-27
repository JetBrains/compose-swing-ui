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
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.additiveName
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

class StyleDeclarationOrderTest {
    @Test
    fun removingALaterOverrideReplaysTheCustomStyleNameBeforeItsChangedForeground() = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val writes = mutableListOf<String>()
        val styledName = stylePropertyOf<Unit> { LocalNameWriter("style") }
        val styledForeground = stylePropertyOf(::StyledForeground)
        setContent {
            val color = if (changed) Color.BLUE else Color.RED
            val modifier =
                SwingModifier.styleable {
                    styledName.provide(Unit)
                    styledForeground.provide(color)
                }
            SwingNode(
                factory = { recordingLabel(writes).apply { name = "initial" } },
                modifier = if (changed) modifier else modifier.additiveName("override"),
            )
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("override") { name }
        label.assertProperty(Color.RED) { foreground }
        writes.clear()

        changed = true
        awaitIdle()

        assertEquals(listOf("name=initial", "name=style:default", "foreground=${Color.BLUE}"), writes)
        label.assertProperty("style:default") { name }
        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun removingAnEarlierWriterReplaysTheStyleNameBeforeItsChangedForeground() = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val writes = mutableListOf<String>()
        val styledName = stylePropertyOf(NameDescriptor)
        setContent {
            val earlier = if (changed) SwingModifier else SwingModifier.additiveName("additive")
            val color = if (changed) Color.BLUE else Color.RED
            SwingNode(
                factory = { recordingLabel(writes) },
                modifier =
                    earlier.styleable {
                        styledName.provide("styled")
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

        assertEquals(listOf("name=styled", "foreground=${Color.BLUE}"), writes.takeLast(2))
        label.assertProperty("styled") { name }
        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aChangedStaticLocalWritesTheStyleElementBeforeTheDirectAdditiveElementOnceEach() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val writes = mutableListOf<String>()
        val styledName = stylePropertyOf<Unit> { LocalNameWriter("style") }
        val style = SwingStyle<ContainerStyleScope> { styledName.provide(Unit) }
        val modifier = SwingModifier.styleable(style) then LocalNameWriter("direct", additive = true)
        setContent {
            CompositionLocalProvider(LocalName provides value) {
                SwingNode(factory = { recordingLabel(writes) }, modifier = modifier)
            }
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("direct:first") { name }
        writes.clear()

        value = "second"
        awaitIdle()

        assertEquals(listOf("name=style:second", "name=direct:second"), writes)
        label.assertProperty("direct:second") { name }
    }

    @Test
    fun aChangedStaticLocalResolvesTheStyleBeforeItsLocalConsumerAndLaterWriters() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val writes = mutableListOf<String>()
        val styledForeground = stylePropertyOf(TestForegroundDescriptor)
        val localName = stylePropertyOf<Unit> { LocalNameWriter("element") }
        val style =
            SwingStyle<ContainerStyleScope> {
                styledForeground.provide(if (LocalName.currentValue == "second") Color.BLUE else Color.RED)
                localName.provide(Unit)
            }
        val modifier = SwingModifier.styleable(style) then LocalNameWriter("direct", additive = true)
        setContent {
            CompositionLocalProvider(LocalName provides value) {
                SwingNode(factory = { recordingLabel(writes) }, modifier = modifier)
            }
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("direct:first") { name }
        writes.clear()

        value = "second"
        awaitIdle()

        assertEquals(listOf("foreground=${Color.BLUE}", "name=element:second", "name=direct:second"), writes)
        label.assertProperty("direct:second") { name }
    }

    @Test
    fun anInheritedLocalReplaysWritersInDeclarationOrderAcrossANestedComposition() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val inheritedName = compositionLocalOf { "default" }
        val writes = mutableListOf<String>()
        val styledName = stylePropertyOf<Unit> { LocalNameWriter("style", local = inheritedName) }
        val style = SwingStyle<ContainerStyleScope> { styledName.provide(Unit) }
        val modifier =
            SwingModifier.styleable(style) then LocalNameWriter("direct", additive = true, local = inheritedName)
        lateinit var parentContext: CompositionContext
        setContent {
            CompositionLocalProvider(inheritedName provides value) {
                parentContext = rememberCompositionContext()
            }
        }

        val handle =
            JPanel().setContent(parent = parentContext) {
                SwingNode(factory = { recordingLabel(writes) }, modifier = modifier)
            }
        try {
            awaitIdle()
            val label = onNodeOfType<RecordingLabel>()
            label.assertProperty("direct:first") { name }
            writes.clear()

            value = "second"
            awaitIdle()

            assertEquals(listOf("name=style:second", "name=direct:second"), writes)
            label.assertProperty("direct:second") { name }
        } finally {
            handle.dispose()
        }
    }
}

private val LocalName = staticCompositionLocalOf { "default" }

private val NameDescriptor =
    ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }, { label, value -> label.name = value })

private val TestForegroundDescriptor =
    ComponentPropertyDescriptor<JLabel, Color?>(
        "foreground",
        { label -> if (label.isForegroundSet) label.foreground else null },
        { label, value -> label.foreground = value },
    )

private data class StyledForeground(
    private val color: Color,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = TestForegroundDescriptor.name

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(TestForegroundDescriptor)

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        node.component.foreground = color
    }
}

private data class LocalNameWriter(
    private val source: String,
    override val additive: Boolean = false,
    private val local: CompositionLocal<String> = LocalName,
) : SwingModifier.NodeElement<JLabel, LocalNameWriter.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = NameDescriptor.name

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(NameDescriptor)

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.name = "$source:${node.currentValueOf(local)}"
    }

    class Node :
        SwingModifier.ComponentNode<JLabel>(),
        CompositionLocalConsumerModifierNode
}

private fun recordingLabel(writes: MutableList<String>) = RecordingLabel().also { it.onWrite = writes::add }

private class RecordingLabel : JLabel() {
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
