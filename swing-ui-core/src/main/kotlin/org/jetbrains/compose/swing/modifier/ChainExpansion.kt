// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.layout.ParentElement
import org.jetbrains.compose.swing.node.DelegateEntries
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.LayoutElements
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import java.util.Collections
import java.util.IdentityHashMap

/** An expanded entry keeps the index in its declaring partition and the occurrence in its owner's namespace. */
internal class ChainEntry(
    val element: SwingModifier.Element,
    val owner: DelegatingNode<*>?,
    val matched: NodeRecord<*, *>?,
)

/** Claims each declaration in its owner's namespace before splicing its children into the chain. */
internal class ExpandedChain(
    private val holder: SwingNodeHolder<*>,
    private val state: SwingModifierState,
    private val outer: ModifierPartition,
) {
    private val declarations = ArrayList<Pair<DelegatingNode<*>, DelegateEntries>>()
    private val expanded = ArrayList<ChainEntry>(outer.reconciliationElements.size)
    val entries: List<ChainEntry> get() = expanded
    var rejection: Throwable? = outer.rejection

    init {
        try {
            append(outer, null, emptyList())
        } catch (failure: IllegalStateException) {
            discard()
            throw failure
        }
    }

    fun resolved(): ResolvedParentDeclarations {
        if (rejection != null) return resolveParentDeclarations(emptyList())
        return resolveParentDeclarations(
            buildList {
                entries.fastForEach { if (it.element is ParentElement) add(it.element) }
                addAll(outer.slots)
            },
        )
    }

    fun accept() {
        declarations.fastForEach { (node, used) -> node.declarations.accept(used) }
    }

    /** Drops what the delegators declared for a pass that failed; the next pass declares again. */
    fun discard() {
        declarations.fastForEach { (node, _) -> node.declarations.discard() }
    }

    private fun append(
        partition: ModifierPartition,
        owner: DelegatingNode<*>?,
        explicit: List<ComponentNodeRecord<*, *>>,
    ) {
        val ordered = partition.reconciliationElements
        val previous = state.records?.standing(null, owner).orEmpty()
        val matched =
            RecordClaims(previous, BooleanArray(previous.size), ordered).takeAll(
                matchLayoutByKey = owner != null,
            )
        var explicitIndex = 0
        ordered.fastForEachIndexed { index, element ->
            val record =
                if (explicit.isNotEmpty() && element is SwingModifier.NodeElement<*, *>) {
                    explicit[explicitIndex++]
                } else {
                    matched[index]
                }
            expanded.add(ChainEntry(element, owner, record))
            val delegator = record?.node as? DelegatingNode<*>
            if (delegator != null) appendDelegates(delegator)
        }
    }

    private fun appendDelegates(delegator: DelegatingNode<*>) {
        val list = delegator.declarations.incoming
        if (list.elements.isEmpty() && !delegator.declarations.hasPending) return
        declarations.add(delegator to list)
        val child = ModifierPartition(list.elements.size, holder)
        list.elements.fastForEach { element ->
            // A conflict is a rejection, so the walk completes and the departed delegates detach before it throws.
            rejection =
                collectFailure(rejection) {
                    when {
                        element is LayoutElements -> element.values.fastForEach(child::take)
                        list.explicit.isNotEmpty() -> child.addExplicit(element)
                        else -> child.take(element)
                    }
                }
            if (rejection == null) rejection = child.rejection
        }
        append(child, delegator, list.explicit)
    }
}

internal fun <T> identitySet(): MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())
