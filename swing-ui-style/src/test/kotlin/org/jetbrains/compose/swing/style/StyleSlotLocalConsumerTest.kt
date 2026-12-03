// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.invalidateProperties
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onChild
import org.jetbrains.compose.swing.test.interaction.performEvent
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Rectangle
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

class StyleSlotLocalConsumerTest {
    @Test
    fun aStyleTooltipRefreshPreservesALaterDirectTooltip() = runComposeSwingTest {
        val tooltip = stylePropertyOf<Unit> { MouseToolTipElement }
        setContent {
            Label(
                text = "",
                modifier =
                    SwingModifier
                        .styleable(PlainProbe) { tooltip.provide(Unit) }
                        .property(ComponentProperties.toolTipText, "later"),
            )
        }
        onNodeOfType<JLabel>().assertProperty("later") { toolTipText }

        onNodeOfType<JLabel>().performEvent { MouseEvent(it, MouseEvent.MOUSE_MOVED, 0L, 0, 1, 1, 0, false) }
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("later") { toolTipText }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("localKinds")
    fun styleElementFollowsLocalOnce(local: ProvidableCompositionLocal<String>) = runComposeSwingTest {
        var value by mutableStateOf("first")
        val names = mutableListOf<String?>()
        val property = stylePropertyOf { read: CompositionLocal<String> -> SlotLocalNameElement(read) }
        val style = SwingStyle<ProbeScope> { property.provide(local) }
        setContent {
            CompositionLocalProvider(local provides value) {
                SwingNode(
                    factory = {
                        object : JLabel() {
                            override fun setName(name: String?) {
                                names += name
                                super.setName(name)
                            }
                        }
                    },
                    modifier = SwingModifier.styleable(PlainProbe, style),
                )
            }
        }
        onNodeOfType<JLabel>().assertProperty("first") { name }
        names.clear()

        value = "second"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("second") { name }
        assertEquals(listOf<String?>("second"), names)
    }

    @Test
    fun styleReadsLocalBehindConsumer() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val style = SwingStyle<ProbeScope> { ProbeFirst.provide(LocalValue.currentValue) }
        setContent {
            CompositionLocalProvider(LocalValue provides value) {
                SwingNode(
                    factory = { StyleProbe("probe") },
                    modifier = (SwingModifier then SlotLocalNameElement()).styleable(PlainProbe, style),
                )
            }
        }
        onProbe("probe").assertProperty("first") { first }

        value = "second"
        awaitIdle()
        onProbe("probe").assertProperty("second") { first }
    }

    @Test
    fun layoutLocalChangeRepaintsParent() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val repaints = mutableListOf<Rectangle>()
        val layoutProperty = stylePropertyOf<Unit> { LocalReadingLayoutElement }
        setContent {
            CompositionLocalProvider(LocalValue provides value) {
                SwingNode(
                    factory = {
                        object : JPanel(RecordingMeasurementLayout(FlowLayout())) {
                            override fun repaint(
                                tm: Long,
                                x: Int,
                                y: Int,
                                width: Int,
                                height: Int,
                            ) {
                                repaints += Rectangle(x, y, width, height)
                                super.repaint(tm, x, y, width, height)
                            }
                        }
                    },
                ) {
                    Label("styled", modifier = SwingModifier.styleable(PlainProbe) { layoutProperty.provide(Unit) })
                }
            }
        }
        onRoot().onChild().assertProperty(true, "the parent has an area to repaint") {
            width > 0 && height > 0
        }
        repaints.clear()

        value = "second"
        awaitIdle()

        onRoot().onChild().assertProperty(true, "the parent repaints its whole area") {
            repaints.contains(Rectangle(0, 0, width, height))
        }
    }

    companion object {
        @JvmStatic
        fun localKinds(): List<Arguments> = listOf(
            Arguments.of(Named.of("a dynamic local", compositionLocalOf { "default" })),
            Arguments.of(Named.of("a static local", staticCompositionLocalOf { "default" })),
        )
    }
}

private class LocalReadingLayoutNode :
    ParentLayoutNode(),
    CompositionLocalConsumerModifierNode {
    override val key: Any get() = LocalReadingLayoutElement::class.java

    override val parentProtocol: ParentProtocol<*> get() = MeasuringParent
}

private object LocalReadingLayoutElement : ParentLayoutNodeElement<LocalReadingLayoutNode>() {
    override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

    override fun create(): LocalReadingLayoutNode = LocalReadingLayoutNode()

    override fun update(node: LocalReadingLayoutNode): Unit = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class SlotLocalNameElement(
    private val local: CompositionLocal<String>? = null,
) : SwingModifier.NodeElement<Component, SlotLocalNameElement.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("local" to local)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): Node = Node(local)

    override fun update(node: Node) {
        node.local = local
    }

    override fun equals(other: Any?): Boolean = other is SlotLocalNameElement && local === other.local

    override fun hashCode(): Int = System.identityHashCode(local)

    class Node(
        var local: CompositionLocal<String>?,
    ) : SwingModifier.ComponentNode<Component>(),
        CompositionLocalConsumerModifierNode,
        PropertyModifierNode {
        override fun ComponentPropertyScope.applyProperties() {
            local?.let { set(NameDescriptor, currentValueOf(it)) }
        }
    }
}

private val NameDescriptor =
    ComponentPropertyDescriptor<Component, String?>("name", { it.name }, { component, name -> component.name = name })

private val LocalValue = staticCompositionLocalOf { "default" }

private object MouseToolTipElement : SwingModifier.NodeElement<JLabel, MouseToolTipElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = "toolTip"

    override fun create(): Node = Node()

    override fun update(node: Node): Unit = Unit

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)

    class Node :
        SwingModifier.ComponentNode<JLabel>(),
        CompositionLocalConsumerModifierNode,
        PropertyModifierNode {
        private var text = "initial"
        private val pointer =
            object : MouseAdapter() {
                override fun mouseMoved(event: MouseEvent) {
                    text = "styled"
                    this@Node.invalidateProperties()
                }
            }

        override fun ComponentPropertyScope.applyProperties() {
            set(ComponentProperties.toolTipText, text)
        }

        override fun onAttach() {
            component.addMouseMotionListener(pointer)
        }

        override fun onDetach() {
            component.removeMouseMotionListener(pointer)
        }
    }
}
