// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.collection.MutableObjectIntMap
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.util.fastForEach
import java.util.BitSet

/** Indexes holders in tree order so provider changes recheck only the affected demand. */
internal class DemandOrder(
    private val owner: SwingCompositionOwner,
) {
    private var order: Order? = null

    fun topologyChanged() {
        order = null
    }

    fun update(holder: SwingNodeHolder<*>) {
        order?.update(holder)
    }

    fun recheck(
        within: NodeHolder,
        includeRoot: Boolean,
    ): Boolean {
        val indexed = order
        val current =
            if (indexed != null && indexed.positions.containsKey(within)) {
                indexed
            } else {
                Order(within, owner).also { order = it }
            }
        val start = current.positions.getOrDefault(within, -1)
        if (start < 0) return false
        // Every subtree occupies one contiguous range in preorder.
        val end = current.endOf(start)
        val first = if (includeRoot) start else start + 1
        val failures = recheckRange(current, within, first, end)
        failures?.let { throw it }
        return true
    }

    private fun recheckRange(
        current: Order,
        within: NodeHolder,
        first: Int,
        end: Int,
    ): Throwable? {
        var next = current.nextDemand(first)
        var failures: Throwable? = null
        while (next < current.demandCount) {
            val rank = current.demandAt(next)
            if (rank >= end) break
            val node = current.nodes[rank]
            val revision = current.revision
            failures = collectFailure(failures) { node.recheckProviderDemand(owner) }
            val position = rank + 1
            if (order !== current || owner.hasImplicitSweepWork) {
                return remaining(current, within, position, failures)
            }
            next = if (revision == current.revision) next + 1 else current.nextDemand(position)
        }
        return failures
    }

    private fun remaining(
        current: Order,
        node: NodeHolder,
        first: Int,
        previous: Throwable?,
    ): Throwable? {
        if (node.owner !== owner || node.deactivated) return previous
        val rank = current.positions.getOrDefault(node, -1)
        var failures = previous
        if (rank < 0 || current.endOf(rank) > first) {
            if (rank < 0 || rank >= first) {
                failures = collectFailure(failures) { node.recheckProviderDemand(owner) }
            }
            node.children.fastForEach { child -> failures = remaining(current, child, first, failures) }
        }
        return failures
    }

    private class Order(
        root: NodeHolder,
        private val owner: SwingCompositionOwner,
    ) {
        val nodes = ArrayList<NodeHolder>()
        val positions = MutableObjectIntMap<NodeHolder>()
        private var ends = IntArray(16)
        private var demand = IntArray(16)
        private val eligible = BitSet()
        var demandCount = 0
            private set
        var revision = 0
            private set

        init {
            append(root)
        }

        fun endOf(rank: Int): Int = ends[rank]

        fun demandAt(index: Int): Int = demand[index]

        fun nextDemand(rank: Int): Int {
            val index = demand.binarySearch(rank, toIndex = demandCount)
            return if (index >= 0) index else -index - 1
        }

        private fun append(node: NodeHolder) {
            if (node.owner !== owner || node.deactivated) return
            val rank = nodes.size
            positions[node] = rank
            nodes.add(node)
            if (rank == ends.size) ends = ends.copyOf(rank * 2)
            if (node is SwingNodeHolder<*> && node.modifierState?.hasDemand == true) {
                growDemandIfFull()
                demand[demandCount++] = rank
                eligible.set(rank)
            }
            node.children.fastForEach(::append)
            ends[rank] = nodes.size
        }

        fun update(holder: SwingNodeHolder<*>) {
            val rank = positions.getOrDefault(holder, -1)
            if (rank < 0) return
            val needed = holder.modifierState?.hasDemand == true
            if (eligible[rank] == needed) return
            eligible.set(rank, needed)
            val index = nextDemand(rank)
            if (needed) {
                growDemandIfFull()
                demand.copyInto(demand, index + 1, index, demandCount)
                demand[index] = rank
                demandCount++
            } else {
                demand.copyInto(demand, index, index + 1, demandCount)
                demandCount--
            }
            revision++
        }

        private fun growDemandIfFull() {
            if (demandCount == demand.size) demand = demand.copyOf(demandCount * 2)
        }
    }
}
