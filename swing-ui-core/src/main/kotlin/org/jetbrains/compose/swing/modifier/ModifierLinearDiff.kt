// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement

/** Matches the compatible prefix, then uses Myers to find retained records after structural changes. */
internal fun matchModifierNodes(
    previous: List<NodeRecord<*, *>>,
    elements: List<SwingModifier.Element>,
    retained: Array<NodeRecord<*, *>?>,
    departing: MutableList<NodeRecord<*, *>>,
) {
    if (previous.isEmpty()) return

    var matched = 0
    if (previous.size == elements.size) {
        while (matched < elements.size && previous[matched].matches(elements[matched])) {
            retained[matched] = previous[matched]
            matched++
        }
        if (matched == elements.size) return
    }

    val offset = matched
    executeDiff(
        previous.size - offset,
        elements.size - offset,
        object : DiffCallback {
            override fun areItemsTheSame(
                oldIndex: Int,
                newIndex: Int,
            ): Boolean = previous[offset + oldIndex].matches(elements[offset + newIndex])

            override fun insert(newIndex: Int) = Unit

            override fun remove(
                atIndex: Int,
                oldIndex: Int,
            ) {
                departing.add(previous[offset + oldIndex])
            }

            override fun same(
                oldIndex: Int,
                newIndex: Int,
            ) {
                retained[offset + newIndex] = previous[offset + oldIndex]
            }
        },
    )
}

private fun NodeRecord<*, *>.matches(next: SwingModifier.Element): Boolean {
    if (!NodeRecord.canUpdate(this, next)) return false
    return when (val previous = element) {
        is SwingModifier.NodeElement<*, *> -> {
            next is SwingModifier.NodeElement<*, *> && previous.key == next.key
        }

        is ParentLayoutNodeElement<*> -> {
            next is ParentLayoutNodeElement<*> && previous.key == next.key
        }

        else -> {
            false
        }
    }
}
