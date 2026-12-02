// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.node.ImplicitDeclaration
import org.jetbrains.compose.swing.util.fastAll

internal fun SwingModifier.visibleDeclarations(current: CurrentEntries): SwingModifier {
    var index = 0
    return foldIn<SwingModifier>(SwingModifier) { visible, element ->
        if (element is SwingModifier.NodeElement<*, *>) {
            index = current.nextNodeElementIndex(index)
            val listed = index < current.size && current.elementAt(index) === element
            // The partition drops a declaration an earlier one of its class and target already stands for.
            val at = if (listed) index++ else current.indexOfStandIn(element)
            if (at >= 0 && current.nodeAt(at) == null) return@foldIn visible
        }
        visible then element
    }
}

private fun CurrentEntries.nextNodeElementIndex(start: Int): Int {
    var index = start
    while (index < size && elementAt(index) !is SwingModifier.NodeElement<*, *>) index++
    return index
}

private fun CurrentEntries.indexOfStandIn(dropped: SwingModifier.NodeElement<*, *>): Int {
    var index = 0
    while (index < size && !elementAt(index).standsIn(dropped)) index++
    return if (index < size) index else -1
}

private fun SwingModifier.Element.standsIn(dropped: SwingModifier.NodeElement<*, *>): Boolean =
    this is SwingModifier.NodeElement<*, *> && javaClass === dropped.javaClass &&
        (!allowsRedeclaration || !dropped.allowsRedeclaration) && sameStyleTarget(dropped)

/** Whether [elements] pair one to one with the entries of this table, each of its entry's class. */
internal fun CurrentEntries.pairsWith(elements: List<SwingModifier.Element>): Boolean {
    var index = 0
    return size == elements.size && elements.fastAll { elementAt(index++).matches(it) }
}

/**
 * Matches the compatible prefix, then uses Myers to find retained entries after structural changes.
 *
 * @return for each of [elements], the index in [previous] of the declaration it replaces, or -1 for none.
 */
internal fun matchModifierNodes(
    previous: CurrentEntries,
    elements: List<SwingModifier.Element>,
): IntArray {
    val matched = IntArray(elements.size) { -1 }
    val oldSize = previous.size
    val size = elements.size
    var prefix = 0
    if (oldSize == size) {
        while (prefix < size && previous.elementAt(prefix).matches(elements[prefix])) {
            matched[prefix] = prefix
            prefix++
        }
    }
    if (oldSize == 0 || prefix == oldSize) return matched

    val offset = prefix
    executeDiff(
        oldSize - offset,
        size - offset,
        object : DiffCallback {
            override fun areItemsTheSame(
                oldIndex: Int,
                newIndex: Int,
            ): Boolean = previous.elementAt(offset + oldIndex).matches(elements[offset + newIndex])

            override fun insert(newIndex: Int) = Unit

            override fun remove(
                atIndex: Int,
                oldIndex: Int,
            ) = Unit

            override fun same(
                oldIndex: Int,
                newIndex: Int,
            ) {
                matched[offset + newIndex] = offset + oldIndex
            }
        },
    )
    return matched
}

private fun SwingModifier.Element.matches(next: SwingModifier.Element): Boolean =
    javaClass === next.javaClass && (this !is ImplicitDeclaration || key === (next as ImplicitDeclaration).key)
