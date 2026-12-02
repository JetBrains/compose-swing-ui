// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.node.ImplicitDeclaration
import org.jetbrains.compose.swing.style.StyleElement
import org.jetbrains.compose.swing.util.fastForEachIn

internal fun SwingModifier.visibleDeclarations(positions: ModifierPositions): SwingModifier {
    var index = 0
    return foldIn<SwingModifier>(SwingModifier) { visible, element ->
        if (element is SwingModifier.NodeElement<*, *>) {
            val applied = positions.elements
            index = applied.nextNodeElementIndex(index)
            if (applied.getOrNull(index) === element && positions.recordAt(index++) == null) return@foldIn visible
        }
        visible then element
    }
}

private fun List<SwingModifier.Element>.nextNodeElementIndex(start: Int): Int {
    var index = start
    fastForEachIn(start until size) { element ->
        if (element is SwingModifier.NodeElement<*, *>) return index
        index++
    }
    return index
}

/** Matches the compatible prefix, then uses Myers to find retained records after structural changes. */
internal fun matchModifierNodes(
    previous: List<NodeRecord<*, *>>,
    elements: List<SwingModifier.Element>,
    retained: Array<NodeRecord<*, *>?>,
    positions: ModifierPositions?,
    trailingDormantStyle: StyleElement<*, *>?,
): MutableList<NodeRecord<*, *>> {
    val departing = ArrayList<NodeRecord<*, *>>()
    val oldElements = positions?.elements
    val oldSize = oldElements?.size ?: (previous.size + if (trailingDormantStyle == null) 0 else 1)
    val size = elements.size

    fun recordAt(index: Int) = if (positions == null) previous.getOrNull(index) else positions.recordAt(index)

    fun elementAt(index: Int) =
        oldElements?.get(index) ?: previous.getOrNull(index)?.element ?: checkNotNull(trailingDormantStyle)

    var matched = 0
    if (oldSize == size) {
        while (matched < size && elementAt(matched).matches(elements[matched])) {
            retained[matched] = recordAt(matched)
            matched++
        }
    }
    if (oldSize == 0 || matched == oldSize) return departing

    val offset = matched
    executeDiff(
        oldSize - offset,
        size - offset,
        object : DiffCallback {
            override fun areItemsTheSame(
                oldIndex: Int,
                newIndex: Int,
            ): Boolean = elementAt(offset + oldIndex).matches(elements[offset + newIndex])

            override fun insert(newIndex: Int) = Unit

            override fun remove(
                atIndex: Int,
                oldIndex: Int,
            ) {
                recordAt(offset + oldIndex)?.let { departing.add(it) }
            }

            override fun same(
                oldIndex: Int,
                newIndex: Int,
            ) {
                retained[offset + newIndex] = recordAt(offset + oldIndex)
            }
        },
    )
    return departing
}

private fun SwingModifier.Element.matches(next: SwingModifier.Element): Boolean =
    javaClass === next.javaClass &&
        when (this) {
            is SwingModifier.NodeElement<*, *> -> next is SwingModifier.NodeElement<*, *> && key == next.key
            is ParentLayoutNodeElement<*> -> next is ParentLayoutNodeElement<*> && key == next.key
            is ImplicitDeclaration -> next is ImplicitDeclaration && key === next.key
            else -> true
        }
