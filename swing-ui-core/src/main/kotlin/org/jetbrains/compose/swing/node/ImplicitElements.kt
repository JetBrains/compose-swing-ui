// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.SwingModifierState
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component

/**
 * Identifies an element that ancestor nodes can declare on components below them that do not declare an element
 * with its key. Keys compare by identity. A modifier library creates a key and keeps it so every provider declares
 * the same element.
 *
 * Each such descendant inherits one implicit declaration for this key as long as at least one ancestor provides it.
 *
 * @property element the immutable declaration shared by the providers. It must target every [Component] and
 *   should write presentation properties only, since it reaches components whose author did not ask for it.
 */
public class ImplicitElementKey(
    public val element: SwingModifier.NodeElement<Component, *>,
)

/** Counts attached providers of each implicit element in one composition. */
internal class ImplicitProviders {
    private val counts = mutableMapOf<ImplicitElementKey, Int>()

    private var implicitHolders = 0

    val isEmpty: Boolean get() = counts.isEmpty()

    /** Whether any attached component holds implicit elements. */
    val hasImplicitHolders: Boolean get() = implicitHolders > 0

    fun add(key: ImplicitElementKey) {
        counts[key] = (counts[key] ?: 0) + 1
    }

    fun remove(key: ImplicitElementKey) {
        val remaining = counts.getValue(key) - 1
        if (remaining == 0) counts.remove(key) else counts[key] = remaining
    }

    fun canSupply(modifier: SwingModifier): Boolean =
        counts.keys.any { key ->
            !modifier.foldIn(false) { masked, element ->
                masked || (element is SwingModifier.NodeElement<*, *> && element.key == key.element.key)
            }
        }

    companion object {
        fun transferHolder(
            from: ImplicitProviders?,
            to: ImplicitProviders?,
        ) {
            if (from === to) return
            from?.let { it.implicitHolders-- }
            to?.let { it.implicitHolders++ }
        }
    }
}

/** The keys this node provides, registered separately on its component for ancestor walks. */
internal class ImplicitPublication {
    private var provided = emptyList<ImplicitElementKey>()

    val isEmpty: Boolean get() = provided.isEmpty()

    fun provide(
        holder: SwingNodeHolder<*>,
        key: ImplicitElementKey,
    ) {
        if (key in provided) return
        val owner = holder.requireOwner()
        provided += key
        val registered = holder.getOrCreateImplicitProvided()
        // Withdrawal consumes the earliest occurrence, so lookup orders keys by their latest registration.
        registered[key] = (registered.remove(key) ?: 0) + 1
        owner.implicitProviders.add(key)
        holder.scheduleProviderSweep()
    }

    fun withdraw(
        holder: SwingNodeHolder<*>,
        key: ImplicitElementKey,
    ) {
        if (key !in provided) return
        provided -= key
        unregister(holder, key)
        holder.scheduleProviderSweep()
    }

    fun detach(holder: SwingNodeHolder<*>) {
        if (provided.isEmpty()) return
        provided.fastForEach { unregister(holder, it) }
        provided = emptyList()
        holder.scheduleProviderSweep()
    }

    private fun unregister(
        holder: SwingNodeHolder<*>,
        key: ImplicitElementKey,
    ) {
        holder.implicitProvided?.let { registered ->
            registered.computeIfPresent(key) { _, count -> if (count == 1) null else count - 1 }
            if (registered.isEmpty()) holder.clearImplicitProvided()
        }
        holder.requireOwner().implicitProviders.remove(key)
    }
}

private fun SwingNodeHolder<*>.getOrCreateImplicitProvided(): LinkedHashMap<ImplicitElementKey, Int> =
    implicitProvided ?: SwingNodeHolder.ProvidedKeys().also { extras.implicitProvided = it }.counts

private fun SwingNodeHolder<*>.clearImplicitProvided() {
    heldExtras?.implicitProvided = null
}

/** The implicit keys from strictly above this component, farthest provider first. */
internal fun SwingNodeHolder<*>.providersAbove(owner: SwingCompositionOwner): List<ImplicitElementKey> {
    val ancestorKeys = mutableListOf<Set<ImplicitElementKey>>()
    var ancestor = parent
    while (ancestor != null && ancestor.owner === owner) {
        (ancestor as? SwingNodeHolder<*>)?.implicitProvided?.let { ancestorKeys.add(it.keys) }
        ancestor = ancestor.parent
    }
    val ordered = LinkedHashSet<ImplicitElementKey>()
    ancestorKeys.fastForEachReversed { keys ->
        ordered.removeAll(keys)
        ordered.addAll(keys)
    }
    return ordered.toList()
}

/** Schedules a single reconciliation below a holder whose provider declarations changed. */
internal fun SwingNodeHolder<*>.scheduleProviderSweep() {
    val owner = owner ?: return
    if (owner.isReleased || deactivated || modifierState?.attachingFresh == true) return
    owner.updateBatch.observedChanges.enqueue(ProviderSweepChange(this, owner, includeRoot = false))
    drainProviderChanges()
}

/** Reconciles a relocated subtree after placement if either composition has providers or a pending sweep. */
internal fun NodeHolder.reconcileMoved(previousOwner: SwingCompositionOwner?) {
    val owner = owner ?: return
    if (!owner.hasProviderWork && (previousOwner === owner || previousOwner?.hasProviderWork != true)) return
    owner.updateBatch.observedChanges.enqueue(ProviderSweepChange(this, owner, includeRoot = true))
}

internal val SwingCompositionOwner.hasProviderWork: Boolean
    get() {
        val providers = implicitProvidersOrNull
        return providers?.isEmpty == false ||
            providers?.hasImplicitHolders == true ||
            traversableNodeCount > 0 ||
            updateBatch.observedChanges.hasProviderSweep
    }

/** Rechecks demand under a provider whose implicit declarations changed. */
internal data class ProviderSweepChange(
    override val holder: NodeHolder,
    private val owner: SwingCompositionOwner,
    private val includeRoot: Boolean,
) : ObservedChange {
    override fun run() {
        val index = owner.demandOrder
        if (index != null && !owner.hasImplicitSweepWork && index.recheck(holder, includeRoot)) return
        recheck(holder, includeRoot)
    }

    private fun recheck(
        node: NodeHolder,
        include: Boolean,
    ) {
        if (node.owner !== owner || node.deactivated) return
        // One component's failing update does not keep the others below from reconciling.
        var failure: Throwable? = null
        if (include) failure = collectFailure(failure) { node.recheckProviderDemand(owner) }
        node.children.fastForEach { child -> failure = collectFailure(failure) { recheck(child, include = true) } }
        failure?.let { throw it }
    }
}

internal val SwingCompositionOwner.hasImplicitSweepWork: Boolean
    get() = implicitProvidersOrNull?.let { !it.isEmpty || it.hasImplicitHolders } == true

internal fun NodeHolder.recheckProviderDemand(owner: SwingCompositionOwner) {
    if (this !is SwingNodeHolder<*>) return
    val state = modifierState
    if (state != null && state.finished && state.canReconcile(owner.implicitProvidersOrNull)) {
        applyModifierDiff(state.declared, reask = true)
    }
}

private fun SwingModifierState.canReconcile(providers: ImplicitProviders?): Boolean =
    hasDemand || implicitElements != null || providers?.canSupply(declared) == true
