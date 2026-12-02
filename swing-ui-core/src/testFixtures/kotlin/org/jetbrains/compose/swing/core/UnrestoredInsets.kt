// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.core

import org.jetbrains.compose.swing.modifier.SwingModifier
import javax.swing.BorderFactory
import javax.swing.JComponent
import kotlin.test.assertContains
import kotlin.test.assertFailsWith

private const val BOTTOM_INSET = 3
private const val RIGHT_INSET = 4

/** Runs [gate] and asserts it fails with the restore check's report of an [UnrestoredInsets]. */
inline fun assertReportsTheUnrestoredInsets(gate: () -> Unit) {
    val message = assertFailsWith<AssertionError>(block = gate).message.orEmpty()
    assertContains(message, "departing unrestoredInsets declaration")
    assertContains(message, "insets: found <")
    assertContains(message, "left <java.awt.Insets[top=1,left=2,bottom=3,right=4]>")
}

/**
 * A declaration that writes the component's border and, on removal, leaves what it wrote in place - the
 * defect the restore check exists to catch. The check compares the insets the border yields. It carries
 * nothing, so one declaration of it is equal to every other.
 */
class UnrestoredInsets : SwingModifier.NodeElement<JComponent, UnrestoredInsets.Node>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java

    override val name: String get() = "unrestoredInsets"

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.border = BorderFactory.createEmptyBorder(1, 2, BOTTOM_INSET, RIGHT_INSET)
    }

    override fun equals(other: Any?): Boolean = other is UnrestoredInsets

    override fun hashCode(): Int = javaClass.hashCode()

    /**
     * The node that hands [UnrestoredInsets] the component it writes to. It holds no state beyond that
     * component, so a test can read the border left on the component after the declaration is removed.
     */
    class Node : SwingModifier.ComponentNode<JComponent>()
}
