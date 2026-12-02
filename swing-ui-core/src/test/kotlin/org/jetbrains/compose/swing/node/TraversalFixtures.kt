// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import java.awt.Component
import java.util.Objects

internal sealed class TraversalNode(
    label: String,
    final override val traverseKey: String,
) : SwingModifier.ComponentNode<Component>(),
    TraversableNode {
    var label by mutableStateOf(label)
    var attached: (TraversalNode) -> Unit = {}
    var detached: (TraversalNode) -> Unit = {}

    override fun onAttach() = attached(this)

    override fun onDetach() = detached(this)

    override fun toString(): String = label
}

internal class ClassOneNode(
    label: String,
    key: String,
) : TraversalNode(label, key)

internal class ClassTwoNode(
    label: String,
    key: String,
) : TraversalNode(label, key)

internal class ClassThreeNode(
    label: String,
    key: String,
) : TraversalNode(label, key)

private open class TraversalElement(
    private val label: String,
    private val traversalKey: String,
    private val nodeClass: Class<out TraversalNode>,
    private val created: (TraversalNode) -> Unit,
) : SwingModifier.NodeElement<Component, TraversalNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, Any?>
        get() = mapOf("label" to label, "key" to traversalKey, "nodeClass" to nodeClass)

    override fun create(): TraversalNode = when (nodeClass) {
        ClassOneNode::class.java -> ClassOneNode(label, traversalKey)
        ClassTwoNode::class.java -> ClassTwoNode(label, traversalKey)
        else -> ClassThreeNode(label, traversalKey)
    }.also(created)

    override fun update(node: TraversalNode) {
        node.label = label
        created(node)
    }

    override fun equals(other: Any?): Boolean {
        if (other !is TraversalElement || javaClass != other.javaClass) return false
        return label == other.label && traversalKey == other.traversalKey && nodeClass == other.nodeClass
    }

    override fun hashCode(): Int = Objects.hash(javaClass, label, traversalKey, nodeClass)
}

private class ToggleableTraversalElement(
    label: String,
    key: String,
    nodeClass: Class<out TraversalNode>,
    created: (TraversalNode) -> Unit,
) : TraversalElement(label, key, nodeClass, created)

internal const val SHARED_KEY = "shared"
internal const val OTHER_KEY = "other"

internal class TraversalLifecycleCallbacks(
    val attached: (TraversalNode) -> Unit = {},
    val detached: (TraversalNode) -> Unit = {},
)

/** Collects the nodes a composition creates by label, and builds the declarations that create them. */
internal class TraversalNodes {
    private val created = HashMap<String, TraversalNode>()

    operator fun get(label: String): TraversalNode = checkNotNull(created[label]) { "No node $label" }

    /** Optional declarations use a distinct class so removing one preserves its neighbors' identities. */
    fun SwingModifier.node(
        label: String,
        key: String = SHARED_KEY,
        nodeClass: Class<out TraversalNode> = ClassOneNode::class.java,
        present: Boolean? = null,
        lifecycle: TraversalLifecycleCallbacks = TraversalLifecycleCallbacks(),
    ): SwingModifier {
        val capture: (TraversalNode) -> Unit = {
            it.attached = lifecycle.attached
            it.detached = lifecycle.detached
            created[label] = it
        }
        return when (present) {
            null -> this then TraversalElement(label, key, nodeClass, capture)
            true -> this then ToggleableTraversalElement(label, key, nodeClass, capture)
            false -> testTag("gap-$label")
        }
    }
}

internal fun TraversalNode.ancestors(key: String?): List<TraversableNode> {
    val visited = ArrayList<TraversableNode>()
    traverseAncestors(key) {
        visited += it
        true
    }
    return visited
}
