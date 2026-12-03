// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.invalidateParentLayout
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.invalidateDeclaredNodes
import java.awt.Component

/**
 * Brings a style's delegates up to date with the declarations it collects. A node element is matched by its
 * [StyleTarget], a layout element by the key the collector keeps one write per property under. A key no longer
 * declared is undelegated, last first. The i-th declaration of a key pairs with the i-th kept delegate of it. A kept
 * node updates in place unless its element equals the previous one; a plain layout element whose value changed gets
 * a new node instead. A new key, or one of another class, gets a new node. From the first position where the
 * delegates stand out of the declared order, the later ones are undelegated, last first, and delegated again in
 * order, so custom elements keep their declaration order.
 */
internal class StyleDelegates(
    private val owner: StyleNode,
    private val delegation: StyleNode.Delegation,
) {
    private var entries: List<Entry> = emptyList()

    private var updating = Updating.Ended

    /**
     * Brings the delegates to [elements] and [layout]. Every node element gets a node, whether or not it
     * [needs one][SwingModifier.NodeElement.needsNode]. Each one's [target type][SwingModifier.NodeElement.targetType]
     * is checked against the component when its node is created and again before each update of it, and an element
     * naming a type the component is not fails the update with the message a modifier gives.
     *
     * @param elements the node elements the style declares.
     * @param layout the layout elements the style declares.
     */
    fun update(
        elements: List<SwingModifier.NodeElement<*, *>>,
        layout: List<ParentLayoutElement>,
    ) {
        // An update that did not end leaves its entries unsure of what they took, so each takes its element again.
        if (updating == Updating.Unended) entries.forEach { it.retake = true }
        updating = Updating.Unended
        val wanted = ArrayList<Declared>(elements.size + layout.size)
        elements.forEach { wanted.add(Declared(StyleTarget(it), it)) }
        layout.forEach { wanted.add(Declared(LayoutElementKey(it.key), it)) }
        var failure = attempt(null) { removeDeparted(wanted) }
        failure = attempt(failure) { bringUpToDate(wanted) }
        failure?.let { throw it }
        updating = Updating.Ended
    }

    /** Whether the last [update] ended, or is in flight or ended with a throw, which leaves the next to retake. */
    private enum class Updating { Ended, Unended }

    /**
     * Undelegates the node-backed entries, last first, keeping them for the next [update] to delegate again, so that
     * no node attaches with the style before that update decides which of them stand. Every entry takes its element
     * again then. Layout nodes stay: undelegating one publishes the parent's declaration without it.
     */
    fun detach() {
        var failure: Throwable? = null
        entries.forEach { it.retake = true }
        entries.asReversed().forEach { entry ->
            if (entry.linked && !entry.isLayout) failure = attempt(failure) { release(entry) }
        }
        failure?.let { throw it }
    }

    /** Undelegates, last first, the entries whose key is not declared or whose declaration it cannot take. */
    private fun removeDeparted(wanted: List<Declared>) {
        var failure: Throwable? = null
        val declared = wanted.groupBy { it.key }.mapValues { it.value.toMutableList() }
        val kept = ArrayList<Entry>(entries.size)
        val departing = ArrayList<Entry>()
        entries.forEach { entry ->
            val queue = declared[entry.key]
            if (queue?.firstOrNull()?.let(entry::stands) == true) {
                queue.removeAt(0)
                kept.add(entry)
            } else {
                departing.add(entry)
            }
        }
        entries = kept
        departing.asReversed().forEach { entry ->
            if (entry.linked) failure = attempt(failure) { release(entry) }
        }
        failure?.let { throw it }
    }

    private fun bringUpToDate(wanted: List<Declared>) {
        val moved = firstMoved(wanted)
        var failure: Throwable? = null
        val displaced = entries.subList(moved, entries.size).groupBy { it.key }.mapValues { it.value.toMutableList() }
        entries.subList(moved, entries.size).asReversed().forEach { entry ->
            if (entry.linked) failure = attempt(failure) { release(entry) }
        }
        val next = ArrayList<Entry>(wanted.size)
        next.addAll(entries.subList(0, moved))
        entries = next
        for (index in wanted.indices) {
            val declared = wanted[index]
            failure =
                attempt(failure) {
                    if (index < moved) {
                        next[index].refresh(declared.element)
                    } else {
                        val kept = displaced[declared.key]?.removeFirstOrNull()
                        val entry = kept ?: create(declared)
                        next.add(entry)
                        adopt(entry)
                        if (kept != null) entry.rewrite(declared.element) else entry.refresh(declared.element)
                    }
                }
        }
        failure?.let { throw it }
    }

    /** The first position at which the delegates are not the next declared one, or the size of the kept ones. */
    private fun firstMoved(wanted: List<Declared>): Int {
        val limit = minOf(entries.size, wanted.size)
        var index = 0
        while (index < limit && entries[index].isNext(wanted[index])) index++
        return index
    }

    private fun adopt(entry: Entry) {
        if (entry.linked) return
        delegation.adopt(entry.node)
        entry.linked = true
    }

    private fun release(entry: Entry) {
        entry.linked = false
        delegation.release(entry.node)
    }

    private fun create(declared: Declared): Entry {
        val element = declared.element
        return when (element) {
            is SwingModifier.NodeElement<*, *> -> componentEntry(declared.key, element)
            is ParentLayoutNodeElement<*> -> layoutEntry(declared.key, element)
            else -> Entry(declared.key, element, DeclaredLayoutNode(element as ParentLayoutElement), element) {}
        }.also { it.linked = false }
    }

    private fun <T : Component, N : SwingModifier.ComponentNode<T>> componentEntry(
        key: DelegateKey,
        element: SwingModifier.NodeElement<T, N>,
    ): Entry {
        checkTarget(element)
        val node = element.create()
        return Entry(key, element, node, null) { next ->
            val taken = element.javaClass.cast(next)
            checkTarget(taken)
            taken.update(node)
            if (node.shouldAutoInvalidate) node.invalidateDeclaredNodes()
        }
    }

    /** Fails unless the style's component is an instance of the target type [element] declares, as a modifier does. */
    private fun checkTarget(element: SwingModifier.NodeElement<*, *>) {
        val targetType = element.targetType
        check(targetType.isInstance(owner.component)) {
            "Modifier element ${element.name} requires a ${targetType.name} target, " +
                "but the component is a ${owner.component.javaClass.name}"
        }
    }

    private fun <N : ParentLayoutNode> layoutEntry(
        key: DelegateKey,
        element: ParentLayoutNodeElement<N>,
    ): Entry {
        val node = element.create()
        checkDeclaresLike(node, element)
        return Entry(key, element, node, null) { next ->
            val taken = element.javaClass.cast(next)
            // A failed update may have mutated the node, so the parent reads it again either way.
            try {
                taken.update(node)
                checkDeclaresLike(node, taken)
            } finally {
                if (node.shouldAutoInvalidate) node.invalidateParentLayout()
            }
        }
    }

    /** One declared element under the [key] the collector keeps it by. */
    private class Declared(
        val key: DelegateKey,
        val element: SwingModifier.Element,
    )

    /** A delegate and the element it was created from. */
    private class Entry(
        val key: DelegateKey,
        val created: SwingModifier.Element,
        val node: SwingModifier.Node,
        /** The element the node last took successfully, or `null` while it has taken none. */
        private var applied: SwingModifier.Element?,
        private val write: (SwingModifier.Element) -> Unit,
    ) {
        /** Whether the node is delegated. */
        var linked = true

        val isLayout: Boolean get() = created is ParentLayoutElement

        /** Whether the node takes its element again at the next [refresh], as it attached anew since. */
        var retake = false

        /** Whether this entry is delegated and stands for the declaration at its position, [declared]. */
        fun isNext(declared: Declared): Boolean = linked && key == declared.key

        /** Whether this node can take [declared]: an element of its class, or a layout element equal to its own. */
        fun stands(declared: Declared): Boolean {
            val next = declared.element
            val updatable = created !is ParentLayoutElement || created is ParentLayoutNodeElement<*>
            return created.javaClass === next.javaClass && (updatable || applied == next)
        }

        /** Gives the node [next] where it differs from the last one it took. */
        fun refresh(next: SwingModifier.Element) {
            if (!retake && applied == next) return
            rewrite(next)
        }

        /** Gives the node [next] whether or not it differs from the last one it took. */
        fun rewrite(next: SwingModifier.Element) {
            write(next)
            applied = next
            retake = false
        }
    }

    /** Carries a layout element that has no node of its own, under the element's key, as a delegate. */
    private class DeclaredLayoutNode(
        val declared: ParentLayoutElement,
    ) : ParentLayoutNode() {
        override val parentLayoutElement: ParentLayoutElement get() = declared
        override val parentProtocol: ParentProtocol<*> get() = declared.parentProtocol
        override val key: Any get() = declared.key
        override val additive: Boolean get() = declared.additive
        override val inheritable: Boolean get() = declared.inheritable
        override val name: String get() = declared.name
        override val declaredValues: Map<String, Any?> get() = declared.declaredValues
    }
}

/** Checks that [node] declares the protocol, inheritance, key and additivity its [element] does. */
private fun checkDeclaresLike(
    node: ParentLayoutNode,
    element: ParentLayoutNodeElement<*>,
) {
    check(node.parentProtocol === element.parentProtocol && node.inheritable == element.inheritable) {
        "${node.javaClass.name} must declare the parentProtocol and inheritable its element " +
            "${element.javaClass.name} declares."
    }
    check(node.key == element.key && node.additive == element.additive) {
        "${node.javaClass.name} must report the key and additive its element ${element.javaClass.name} declares."
    }
}

/** Runs [step] and returns [failure], or the failure of [step] with any earlier one first and this suppressed on it. */
private inline fun attempt(
    failure: Throwable?,
    step: () -> Unit,
): Throwable? {
    val thrown = runCatching(step).exceptionOrNull() ?: return failure
    failure?.addSuppressed(thrown)
    return failure ?: thrown
}

/** Names what a style declares among its delegates: a node element by its target, a layout element by its key. */
internal sealed interface DelegateKey

/**
 * Names the node element a style declares among the delegated keys. Two elements name one target when
 * they are of one class and, where an element's name is one of its declared values, have that name and every other
 * declared value in common, as two client properties do by their key; otherwise the class alone names the target.
 */
internal class StyleTarget(
    val element: SwingModifier.NodeElement<*, *>,
) : DelegateKey {
    override fun equals(other: Any?): Boolean {
        if (other !is StyleTarget || element.javaClass != other.element.javaClass) return false
        val detail = element.detail()
        return detail == other.element.detail() && (detail == null || element.name == other.element.name)
    }

    override fun hashCode(): Int {
        val detail = element.detail() ?: return element.javaClass.hashCode()
        return 31 * (31 * element.javaClass.hashCode() + element.name.hashCode()) + detail.hashCode()
    }
}

/** The declared values besides the one named like the element, or `null` where its name is none of them. */
private fun SwingModifier.NodeElement<*, *>.detail(): Map<String, Any?>? =
    declaredValues.let { values -> if (name in values) values - name else null }

/** Names the layout element a style declares under [key], under which the collector keeps one write. */
internal data class LayoutElementKey(
    val key: Any,
) : DelegateKey
