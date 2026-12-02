// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

@file:JvmName("NodeKt")
@file:JvmMultifileClass

package org.jetbrains.compose.swing.node

import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.modifier.ComponentNodeRecord
import org.jetbrains.compose.swing.modifier.ComponentNodeType
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.SwingModifierState
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.modifier.sharesSlotWith
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastForEach
import java.awt.Component

/**
 * What a [SwingModifier.NodeElement] reads to decide what [needsNode][SwingModifier.NodeElement.needsNode] returns.
 */
public interface NodeDemandScope {
    /** The component the element is declared on. */
    public val component: Component

    /**
     * The place of the element among those declared with its [key][SwingModifier.NodeElement.key], counted from `0`,
     * for a non-additive element that [repeats][SwingModifier.NodeElement.repeats]. Dormant elements count.
     * Returns `0` for additive and non-repeating elements.
     */
    public val occurrence: Int

    /**
     * Returns the nearest node with [key] on an ancestor component, or `null` if none matches. The search
     * starts at the parent of [component] in the composition tree.
     *
     * @throws IllegalStateException if the call is off the Event Dispatch Thread.
     */
    public fun findNearestAncestor(key: Any?): TraversableNode?

    /**
     * Visits the nodes with [key] on ancestor components as [traverseAncestors] does, starting at the nearest ancestor
     * component and skipping the nodes of [component]. Return `false` from [block] to stop.
     *
     * @throws IllegalStateException if the call is off the Event Dispatch Thread.
     */
    public fun traverseAncestors(
        key: Any?,
        block: (TraversableNode) -> Boolean,
    )
}

/**
 * Asks again every element below this node's component whose [needsNode][SwingModifier.NodeElement.needsNode]
 * may depend on this node. Equal held elements refresh against the current inherited values. Call this when
 * a provider appears, leaves, or changes a value that demand reads.
 *
 * Elements are asked again after the current apply. Outside an apply, this requests an immediate recheck.
 * Checks continue on other components if a demand check fails.
 *
 * Call on the Event Dispatch Thread while attached.
 *
 * @throws IllegalStateException if this node is detached or the call is off the Event Dispatch Thread.
 */
public fun SwingModifier.Node.invalidateBelow() {
    checkEventDispatchThread()
    val holder = checkNotNull(holder) { "Node is not attached" }
    holder.scheduleProviderSweep()
}

/** Supplies a demand predicate's inputs and records whether it reads inherited context. */
internal class DemandScope(
    private val holder: SwingNodeHolder<*>,
) : NodeDemandScope {
    override var occurrence: Int = 0
        private set

    var readsContext: Boolean = false
        private set

    override val component: Component
        get() {
            readsContext = true
            return holder.component
        }

    fun ask(
        element: SwingModifier.NodeElement<*, *>,
        occurrence: Int,
    ): Boolean {
        this.occurrence = occurrence
        readsContext = false
        return Snapshot.withoutReadObservation { element.needsNode(this) }
    }

    override fun findNearestAncestor(key: Any?): TraversableNode? {
        checkEventDispatchThread()
        readsContext = true
        holder.visitAncestorNodes(key) { return it }
        return null
    }

    override fun traverseAncestors(
        key: Any?,
        block: (TraversableNode) -> Boolean,
    ) {
        checkEventDispatchThread()
        readsContext = true
        holder.visitAncestorNodes(key, block = block)
    }
}

/** Assigns successive occurrence indexes to declarations with equal keys. */
internal class OccurrenceCounter {
    private var firstHashedKey: Any? = null
    private var firstHashedCount = 0
    private var hashedCounts: HashedCounts? = null
    private var equalityKeys: EqualityKeys? = null

    fun next(key: Any): Int {
        // These keys have snapshot-free equality and reject equality with every other key type.
        val hashable = key is Class<*> || key is String
        val equalities = equalityKeys
        if (hashable && equalities == null) return nextHashed(key)
        // A preceding custom key can implement asymmetric or snapshot-reading equality.
        return Snapshot.withoutReadObservation {
            var occurrence = 0
            equalities?.values?.fastForEach { if (it == key) occurrence++ }
            if (hashable) {
                occurrence + nextHashed(key)
            } else {
                val keys = equalities ?: EqualityKeys().also { equalityKeys = it }
                keys.values.add(key)
                occurrence
            }
        }
    }

    private fun nextHashed(key: Any): Int {
        val counts =
            hashedCounts?.values ?: run {
                val first = firstHashedKey
                if (first == null || first == key) {
                    if (first == null) firstHashedKey = key
                    return firstHashedCount++
                }
                val storage = HashedCounts()
                storage.values[first] = firstHashedCount
                hashedCounts = storage
                firstHashedKey = null
                storage.values
            }
        val count = counts[key] ?: 0
        counts[key] = count + 1
        return count
    }

    private class HashedCounts {
        val values = HashMap<Any, Int>()
    }

    private class EqualityKeys {
        val values = ArrayList<Any>()
    }
}

/** Asks this component's elements again, once the current change pass has settled. */
internal fun SwingNodeHolder<*>.recheckDemand() {
    val owner = owner ?: return
    owner.updateBatch.observedChanges.enqueue(DemandChange(this, owner))
}

/**
 * Asks this component's elements again now, unless a batch or a delivery is running and will settle the change, for a
 * node that became idle outside any.
 */
internal fun SwingNodeHolder<*>.recheckDemandNow() {
    val owner = owner ?: return
    recheckDemand()
    owner.deliverSnapshotChanges {}
}

/**
 * Whether a standing node that is still demanded holds [element] at [occurrence] among the declarations of its key.
 * An element that needs no node, or only winds its node down, is not held.
 */
internal fun SwingModifierState.holdsNode(
    element: SwingModifier.NodeElement<*, *>,
    occurrence: Int,
): Boolean =
    records?.fastAny {
        it is ComponentNodeRecord<*, *> &&
            it.isStandingFor(ComponentNodeType, null) &&
            it.demanded &&
            if (element.additive) it.element == element else element.sharesSlotWith(it) && it.occurrence == occurrence
    } == true

internal fun SwingModifierState.hasIdleRetiring(): Boolean =
    (hasDemand || implicitElements != null) &&
        records?.fastAny {
            it is ComponentNodeRecord<*, *> && it.isStanding && !it.demanded && it.node.idleNow
        } == true

private data class DemandChange(
    override val holder: SwingNodeHolder<*>,
    private val owner: SwingCompositionOwner,
) : ObservedChange {
    override fun run() {
        val modifier = holder.modifierState?.takeUnless { it.applyingChain }?.settlingModifier
        if (modifier != null && holder.owner === owner && holder.isAttached) {
            holder.applyModifierDiff(modifier, declarationOnly = true)
        }
    }
}
