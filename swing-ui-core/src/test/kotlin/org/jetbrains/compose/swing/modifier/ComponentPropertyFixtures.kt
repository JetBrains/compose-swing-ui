// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import javax.swing.JLabel

internal object ComponentPropertyFixtures {
    class LabelWithClientProperty : JLabel() {
        var clientProperty = "bean"
    }

    data class ReadName(
        val moved: Boolean,
        val read: (String?) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, PropertyNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "ReadName"
        override val heldProperties: Set<String> get() = emptySet()
        override val declaredValues: Map<String, Any?> get() = emptyMap()

        override fun create(): PropertyNode = PropertyNode()

        override fun update(node: PropertyNode) {
            read(node.below(Name))
        }
    }

    data class ManualName(
        val value: String,
        val properties: List<ComponentProperty<*>> = emptyList(),
        val text: String? = null,
        val onKey: () -> Unit = {},
    ) : SwingModifier.NodeElement<JLabel, PropertyNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val key: Class<*> get() = javaClass.also { onKey() }
        override val name: String get() = "name"
        override val heldProperties: Set<String> get() = if (text == null) setOf(name) else setOf(name, "text")
        override val declaredValues: Map<String, String>
            get() = text?.let { mapOf(name to value, "text" to it) } ?: mapOf(name to value)

        override fun create(): PropertyNode = PropertyNode(restoresName = true, restoresText = text != null)

        override fun update(node: PropertyNode) {
            node.component.name = value
            text?.let { node.component.text = it }
            if (properties.isNotEmpty()) node.replace(properties)
        }
    }

    data class Declare(
        val properties: List<ComponentProperty<*>>,
        override val additive: Boolean = true,
        val onUpdated: (PropertyNode) -> Unit = {},
    ) : SwingModifier.NodeElement<JLabel, PropertyNode>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val name: String get() = "Declare"
        override val heldProperties: Set<String> get() = emptySet()
        override val declaredValues: Map<String, Any?> get() = properties.associate { it.descriptor.name to it.value }

        override fun create(): PropertyNode = PropertyNode()

        override fun update(node: PropertyNode) {
            node.replace(properties)
            onUpdated(node)
        }
    }

    class PropertyNode(
        private val restoresName: Boolean = false,
        private val restoresText: Boolean = false,
    ) : SwingModifier.ComponentNode<JLabel>() {
        private var originalName: String? = null
        private var originalText: String? = null

        override fun onAttach() {
            if (restoresName) originalName = component.name
            if (restoresText) originalText = component.text
        }

        override fun onDetach() {
            if (restoresName) component.name = originalName
            if (restoresText) component.text = originalText
        }

        fun replace(properties: List<ComponentProperty<*>>) = declareProperties(properties)

        fun <V> below(descriptor: ComponentPropertyDescriptor<*, V>): V? = propertyValueBelow(descriptor)
    }

    val Name = ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }) { c, v -> c.name = v }
    val OtherName = ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }) { c, v -> c.name = v }
    val Text = ComponentPropertyDescriptor<JLabel, String?>("text", { it.text }) { c, v -> c.text = v }
    val ToolTipText =
        ComponentPropertyDescriptor<JLabel, String?>("toolTipText", { it.toolTipText }) { c, v -> c.toolTipText = v }
    val NameAndText =
        ComponentPropertyDescriptor<JLabel, String?>("text", { it.text }) { c, v ->
            c.name = v
            c.text = v
        }
    val Width = ComponentPropertyDescriptor<JLabel, Int>("width", { it.width }) { c, v -> c.setSize(v, c.height) }
}
