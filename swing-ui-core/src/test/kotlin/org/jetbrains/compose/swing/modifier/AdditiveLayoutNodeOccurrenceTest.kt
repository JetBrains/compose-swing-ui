// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.TestMeasurementParentProtocol
import org.jetbrains.compose.swing.node.attachedChild
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Design 3.1 matches additive layout-node elements of one class by occurrence, so reversing two of them with
 * keys a and b gives the first standing node the new first element and the second node the new second one. The
 * pass is a direct modifier diff, the same entry the other node fixtures use; no composition is involved.
 */
class AdditiveLayoutNodeOccurrenceTest {
    @Test
    fun reversingTwoAdditiveLayoutNodeElementsOfOneClassMatchesThemByOccurrence() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JPanel())
        val log = ArrayList<String>()
        child.applyModifierDiff(SwingModifier.then(ProbeLayout("a", log)).then(ProbeLayout("b", log)))
        assertEquals(listOf("create a", "create b", "node0 update a", "node1 update b"), log)
        log.clear()

        child.applyModifierDiff(SwingModifier.then(ProbeLayout("b", log)).then(ProbeLayout("a", log)))

        // Occurrence 0 (node 0) takes "b" and occurrence 1 (node 1) takes "a"; neither node is created or detached.
        assertEquals(listOf("node0 update b", "node1 update a"), log)
        owner.dispose()
    }
}

private class ProbeLayout(
    private val tag: String,
    private val log: MutableList<String>,
) : ParentLayoutNodeElement<ProbeLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("tag" to tag)

    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol

    override val key: Any get() = tag

    override val additive: Boolean get() = true

    override fun create(): ProbeLayoutNode =
        ProbeLayoutNode("node${log.count { it.startsWith("create") }}").also { log += "create $tag" }

    override fun update(node: ProbeLayoutNode) {
        log += "${node.id} update $tag"
    }

    override fun equals(other: Any?): Boolean = other is ProbeLayout && other.tag == tag

    override fun hashCode(): Int = tag.hashCode()
}

private class ProbeLayoutNode(
    val id: String,
) : ParentLayoutNode() {
    override val parentProtocol: ParentProtocol<*> get() = TestMeasurementParentProtocol
}
