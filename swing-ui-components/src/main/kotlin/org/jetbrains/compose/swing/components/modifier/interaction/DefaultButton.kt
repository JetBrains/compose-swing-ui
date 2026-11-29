// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("InteractionModifierKt")

package org.jetbrains.compose.swing.components.modifier.interaction

import org.jetbrains.compose.swing.modifier.SwingModifier
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import javax.swing.JButton
import javax.swing.JRootPane
import javax.swing.SwingUtilities

/**
 * Makes this button the default button of the window it is in - the one the look and feel's
 * activation keystroke, Enter in the look and feels the JDK ships, activates wherever the focus sits,
 * as long as the button is an enabled descendant of the root pane at that moment. A component that
 * consumes the activation event itself, a text pane among them, keeps it. The association follows the
 * button when it moves to another window, and is released when [default] is `false` or the modifier
 * leaves. Requires a `JButton` target.
 *
 * @param default whether this button is the window's default button.
 * @return this chain with the default-button association declared on it.
 * @see javax.swing.JRootPane.setDefaultButton
 */
public fun SwingModifier.defaultButton(default: Boolean = true): SwingModifier = this then DefaultButtonElement(default)

private class DefaultButtonElement(
    private val default: Boolean,
) : SwingModifier.NodeElement<JButton, DefaultButtonElement.Node>() {
    override val name: String get() = "defaultButton"

    override val declaredValues: Map<String, Any?> get() = mapOf("defaultButton" to default)
    override val targetType: Class<JButton> get() = JButton::class.java

    override fun create(): Node = Node()

    override fun update(node: Node) = node.apply(default)

    override fun equals(other: Any?): Boolean = other is DefaultButtonElement && default == other.default

    override fun hashCode(): Int = default.hashCode()

    class Node :
        SwingModifier.ComponentNode<JButton>(),
        HierarchyListener {
        /** Whether this node is registered as a hierarchy listener on its button. */
        private var listening = false

        /** The root pane this button is currently the default of, to release. */
        private var madeDefaultOn: JRootPane? = null

        /**
         * Listens only while [default] is true. The button reaches its root pane only once its ancestors are added,
         * after the update that declared the flag, and a parent change anywhere above it reaches the button, so
         * that event re-resolves the root pane.
         */
        fun apply(default: Boolean) {
            if (default) {
                if (!listening) component.addHierarchyListener(this)
                listening = true
                makeDefault()
            } else {
                stopListening()
                release()
            }
        }

        /**
         * A dispatch under way still calls a listener removed during it, so an earlier listener may have detached
         * this node before its turn.
         */
        override fun hierarchyChanged(event: HierarchyEvent) {
            if (!listening || !isAttached) return
            if (event.changeFlags and HierarchyEvent.PARENT_CHANGED.toLong() != 0L) makeDefault()
        }

        private fun makeDefault() {
            val rootPane = SwingUtilities.getRootPane(component)
            if (rootPane == null) {
                release()
                return
            }
            if (madeDefaultOn !== rootPane) release()
            report { rootPane.defaultButton = component }
            madeDefaultOn = rootPane
        }

        private fun stopListening() {
            if (listening) component.removeHierarchyListener(this)
            listening = false
        }

        private fun release() {
            val rootPane = madeDefaultOn ?: return
            if (rootPane.defaultButton === component) report { rootPane.defaultButton = null }
            madeDefaultOn = null
        }

        override fun onDetach() {
            stopListening()
            release()
        }
    }
}
