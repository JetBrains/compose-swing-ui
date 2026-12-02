// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.node.ImplicitDeclaration
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.implicitDeclarations
import org.jetbrains.compose.swing.util.fastForEachIndexed

/** Retains declaration positions only while dormant or implicit elements need them. */
internal class ModifierPositions(
    val elements: List<SwingModifier.Element>,
    private val records: Array<NodeRecord<*, *>?>,
) {
    fun recordAt(index: Int): NodeRecord<*, *>? = records[index]?.takeIf { it.isStanding }

    fun hasDormantElement(matches: (SwingModifier.Element) -> Boolean): Boolean =
        elements.indices.any { matches(elements[it]) && recordAt(it) == null }

    fun hasImplicitNodes(): Boolean =
        elements.indices.any { elements[it] is ImplicitDeclaration && recordAt(it) != null }

    fun discardBeforeReattachment(
        holder: SwingNodeHolder<*>,
        records: NodeRecords,
    ) {
        val inherited = if (hasImplicitNodes()) holder.implicitDeclarations(elements) else emptyList()
        elements.fastForEachIndexed { index, element ->
            val record = recordAt(index) as? ComponentNodeRecord<*, *> ?: return@fastForEachIndexed
            val unavailable = element is ImplicitDeclaration && inherited.none { it.key === element.key }
            if (unavailable) records.detachAndRemove(record, holder.owner?.diagnostics)
        }
    }
}
