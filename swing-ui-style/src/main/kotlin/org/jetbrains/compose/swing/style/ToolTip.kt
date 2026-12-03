// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import org.jetbrains.annotations.Nls
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.invalidateProperties
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.ToolTipManager

/**
 * Sets the tooltip for the whole component.
 * `null` clears it.
 *
 * The last `toolTip` declaration wins across both overloads.
 * Use the per-location overload for a tooltip that depends on the pointer's location.
 * `ToolTipManager` controls when the tooltip appears and how long it stays.
 *
 * @param text the tooltip for the whole component.
 * @see javax.swing.JComponent.setToolTipText
 */
public fun SwingComponentStyleScope.toolTip(text: @Nls String?): Unit =
    ToolTipProperty.provide(ToolTipElement(text = text, textAt = null))

/**
 * Sets the tooltip for the pointer's location.
 * [text] returns `null` where no tooltip is available.
 *
 * [text] receives the pointer's [MouseEvent] before the tooltip appears, and its answer becomes the
 * component's tooltip text, so keep it free of side effects.
 * It runs on every pointer move, so keep it inexpensive.
 * These tooltips work even when the component has no plain tooltip text.
 * The tooltip timer starts from the first pointer move over a place that has a tooltip.
 *
 * @param text returns the tooltip at the event's location.
 *   It runs on the event dispatch thread and must not block.
 * @see javax.swing.JComponent.setToolTipText
 */
public fun SwingComponentStyleScope.toolTip(text: (event: MouseEvent) -> @Nls String?): Unit =
    ToolTipProperty.provide(ToolTipElement(text = null, textAt = text))

/**
 * Keeps a component under `ToolTipManager` while a per-location declaration stands. It overwrites the tooltip
 * text, so it is written after every write of the text, which Swing answers with a null text by unregistering
 * the component. Leaving restores the registration Swing's own text write would give.
 */
private val ToolTipRegistrationProperty =
    ComponentPropertyDescriptor<JComponent, Boolean>(
        name = "toolTipRegistration",
        read = { false },
        write = { component, registered ->
            when {
                registered -> ToolTipManager.sharedInstance().registerComponent(component)
                component.toolTipText == null -> ToolTipManager.sharedInstance().unregisterComponent(component)
            }
        },
        alsoOverwrites = listOf(ComponentProperties.toolTipText),
    )

internal val ToolTipProperty = stylePropertyOf { element: ToolTipElement -> element }

/**
 * Backs both tooltip forms with one slot, so the last declaration owns it (see [toolTip]).
 * Exactly one of [text] and [textAt] is set - the constant written straight onto the component, or the
 * lambda asked for the tooltip under the pointer, read from the node's field so a fresh lambda each
 * recomposition is fine.
 *
 * Two elements are equal when they declare the same [text] and hold the *same* [textAt] - identity,
 * because a lambda is what it captures, and a fresh one each recomposition may answer differently.
 */
internal class ToolTipElement(
    private val text: @Nls String?,
    private val textAt: ((event: MouseEvent) -> @Nls String?)?,
) : SwingModifier.NodeElement<JComponent, ToolTipElement.Node>() {
    override val name: String get() = "toolTip"

    override val declaredValues: Map<String, Any?> get() = mapOf("text" to text)
    override val targetType: Class<JComponent> get() = JComponent::class.java

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.apply(text, textAt)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ToolTipElement) return false
        if (textAt !== other.textAt) return false
        return text == other.text
    }

    override fun hashCode(): Int = 31 * (text?.hashCode() ?: 0) + System.identityHashCode(textAt)

    /**
     * The node backing [ToolTipElement]: it writes a constant tooltip onto the component, and for a
     * per-location declaration follows the pointer, publishing the tooltip of the place under it.
     */
    class Node :
        SwingModifier.ComponentNode<JComponent>(),
        PropertyModifierNode {
        private var textAt: ((event: MouseEvent) -> @Nls String?)? = null
        private var text: @Nls String? = null
        private var following = false
        private var pointerText: @Nls String? = null

        // Publishes the tooltip of the place under the pointer as the component's tooltip text.
        private val pointer =
            object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent): Unit = publish(e)

                override fun mouseMoved(e: MouseEvent): Unit = publish(e)

                private fun publish(e: MouseEvent) {
                    val text = textAt?.invoke(e)
                    pointerText = text
                    // The pointer travels a place far more often than it leaves it.
                    if (text != component.toolTipText) invalidateProperties()
                }
            }

        override fun ComponentPropertyScope.applyProperties() {
            set(ComponentProperties.toolTipText, if (following) pointerText else text)
            if (following) set(ToolTipRegistrationProperty, true)
        }

        /** Applies the declared form, constant or per location. */
        fun apply(
            text: @Nls String?,
            textAt: ((event: MouseEvent) -> @Nls String?)?,
        ) {
            this.text = text
            this.textAt = textAt
            if (textAt == null) {
                stopFollowing()
            } else if (!following) {
                follow()
            }
        }

        override fun onDetach() {
            stopFollowing()
        }

        private fun follow() {
            following = true
            component.addMouseListener(pointer)
            component.addMouseMotionListener(pointer)
        }

        private fun stopFollowing() {
            if (!following) return
            following = false
            pointerText = null
            component.removeMouseListener(pointer)
            component.removeMouseMotionListener(pointer)
        }
    }
}
