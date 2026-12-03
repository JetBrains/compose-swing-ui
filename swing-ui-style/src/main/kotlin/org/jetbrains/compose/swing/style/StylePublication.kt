// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import org.jetbrains.compose.swing.node.traverseAncestors
import org.jetbrains.compose.swing.util.fastForEachReversed

internal fun StyleNode.nearestPublisher(includeComponent: Boolean): StyleNode? {
    var nearest: StyleNode? = null
    traverseAncestors(StyleNode::class.java) { candidate ->
        if (candidate !is StyleNode) return@traverseAncestors true
        if ((includeComponent || candidate.component !== component) && candidate.publication != null) {
            nearest = candidate
        }
        nearest == null
    }
    return nearest
}

internal fun StyleNode.reconcilePublication(verifyAncestors: Boolean = false): StylePublication? {
    val current = publication ?: return null
    val nearest = nearestPublisher(includeComponent = true)
    val inherited = nearest?.publication
    val verifyChain = verifyAncestors || current.parent !== inherited
    if (nearest != null && (verifyChain || nearest.component === component)) {
        nearest.reconcilePublication(verifyAncestors = verifyChain)
    }
    current.reparent(inherited)
    return current
}

internal class StylePublication {
    var parent: StylePublication? = null
        private set
    private var firstChild: StylePublication? = null
    private var lastChild: StylePublication? = null
    private var previousSibling: StylePublication? = null
    private var nextSibling: StylePublication? = null

    private var blocks: PublishedBlocks? = null
    private var locals: PublishedLocals? = null
    private var ownsLocals = false
    var hasOwnBlocks = false
        private set

    // The EDT owns the view. Shape readers include changes shadowed by nearer providers.
    private var shape: MutableState<Unit>? = null

    val ownLocals: Map<String, ProvidedLocal<*>>
        get() = if (ownsLocals) checkNotNull(locals).own else emptyMap()

    fun owns(key: NestedStyleKey<*>): Boolean = hasOwnBlocks && key in checkNotNull(blocks).own

    val observedShape: Unit
        get() {
            val state = shape ?: mutableStateOf(Unit, neverEqualPolicy()).also { shape = it }
            return state.value
        }

    fun visitLocals(accept: (ProvidedLocal<*>) -> Boolean) {
        locals?.visit(accept)
    }

    fun blocks(key: NestedStyleKey<*>): ProvidedStyles? = blocks?.find(key)

    fun publish(
        provider: StyleNode,
        nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>>,
        ownLocals: Map<String, ProvidedLocal<*>>,
    ) {
        val before = blocks
        val own = before.takeIf { hasOwnBlocks }?.own.orEmpty()
        val inherited = parent?.blocks
        blocks =
            when {
                nested.isEmpty() -> inherited
                own.matches(nested) -> before
                else -> PublishedBlocks(mergeBlocks(provider, nested, own, inherited), inherited)
            }
        hasOwnBlocks = nested.isNotEmpty()
        val localsChanged = updateLocals(ownLocals)
        val shapeChanged = localsChanged || own.keys != nested.keys
        if (!shapeChanged && blocks !== before) notifyBlockReaders(own, blocks)
        if (shapeChanged || blocks !== before) propagate(shapeChanged)
    }

    fun publishLocals(ownLocals: Map<String, ProvidedLocal<*>>) {
        if (updateLocals(ownLocals)) propagate(shapeChanged = true)
    }

    private fun updateLocals(own: Map<String, ProvidedLocal<*>>): Boolean {
        if (ownLocals == own) return false
        ownsLocals = own.isNotEmpty()
        locals = mergeLocals(parent?.locals, own)
        return true
    }

    fun reparent(next: StylePublication?) {
        if (next === parent) return
        connect(next)
        refresh(shapeChanged = false, notifyBlocks = false)
    }

    fun withdraw() {
        val inherited = parent
        connect(null)
        blocks = null
        locals = null
        hasOwnBlocks = false
        ownsLocals = false
        shape?.value = Unit
        var child = firstChild
        while (child != null) {
            child.connect(inherited)
            child.refresh(shapeChanged = true)
            child = firstChild
        }
    }

    private fun connect(next: StylePublication?) {
        val previous = previousSibling
        val sibling = nextSibling
        if (previous == null) parent?.firstChild = sibling else previous.nextSibling = sibling
        if (sibling == null) parent?.lastChild = previous else sibling.previousSibling = previous
        parent = next
        val tail = next?.lastChild
        previousSibling = tail
        nextSibling = null
        if (tail == null) next?.firstChild = this else tail.nextSibling = this
        next?.lastChild = this
    }

    private fun refresh(
        shapeChanged: Boolean,
        notifyBlocks: Boolean = true,
    ) {
        val beforeBlocks = blocks
        val beforeLocals = locals
        val inheritedBlocks = parent?.blocks
        val inheritedLocals = parent?.locals
        blocks = if (hasOwnBlocks) checkNotNull(beforeBlocks).over(inheritedBlocks) else inheritedBlocks
        locals =
            if (ownsLocals && beforeLocals?.outer === inheritedLocals) {
                beforeLocals
            } else {
                mergeLocals(inheritedLocals, ownLocals)
            }
        val notifyChangedBlocks = notifyBlocks && !shapeChanged
        if (notifyChangedBlocks && hasOwnBlocks && blocks !== beforeBlocks) {
            notifyBlockReaders(checkNotNull(beforeBlocks).own, blocks)
        }
        if (shapeChanged || blocks !== beforeBlocks || locals !== beforeLocals) {
            propagate(shapeChanged, notifyBlocks)
        }
    }

    private fun propagate(
        shapeChanged: Boolean,
        notifyBlocks: Boolean = true,
    ) {
        if (shapeChanged) shape?.value = Unit
        var child = firstChild
        while (child != null) {
            child.refresh(shapeChanged, notifyBlocks)
            child = child.nextSibling
        }
    }
}

private fun notifyBlockReaders(
    before: Map<NestedStyleKey<*>, ProvidedStyles>,
    after: PublishedBlocks?,
) {
    if (before === after?.own) return
    for ((key, styles) in before) {
        if (styles !== after?.own?.get(key)) styles.invalidate()
    }
}

private fun mergeBlocks(
    provider: StyleNode,
    nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>>,
    previous: Map<NestedStyleKey<*>, ProvidedStyles>,
    inherited: PublishedBlocks?,
): Map<NestedStyleKey<*>, ProvidedStyles> {
    fun merge(
        key: NestedStyleKey<*>,
        styles: List<SwingStyle<ComponentStyleScope>>,
    ): ProvidedStyles {
        val outer = inherited?.find(key)
        return previous[key]?.takeIf { it.outer === outer && it.styles == styles }
            ?: ProvidedStyles(outer, provider, styles)
    }

    if (nested.size == 1) {
        val (key, styles) = nested.entries.first()
        return mapOf(key to merge(key, styles))
    }
    return nested.mapValues { (key, styles) -> merge(key, styles) }
}

private fun Map<NestedStyleKey<*>, ProvidedStyles>.matches(
    nested: Map<NestedStyleKey<*>, List<SwingStyle<ComponentStyleScope>>>,
): Boolean = size == nested.size && nested.all { (key, styles) -> this[key]?.styles == styles }

private class PublishedBlocks(
    val own: Map<NestedStyleKey<*>, ProvidedStyles>,
    private val outer: PublishedBlocks?,
) {
    fun find(key: NestedStyleKey<*>): ProvidedStyles? {
        var layer: PublishedBlocks? = this
        while (layer != null) {
            val provided = layer.own[key]
            if (provided != null) return provided
            layer = layer.outer
        }
        return null
    }

    fun over(inherited: PublishedBlocks?): PublishedBlocks {
        if (outer === inherited) return this
        val updated =
            when {
                own.size == 1 -> {
                    val (key, before) = own.entries.first()
                    val head = before.over(inherited?.find(key))
                    if (head === before) own else mapOf(key to head)
                }

                own.any { (key, before) -> before.outer !== inherited?.find(key) } -> {
                    own.mapValues { (key, before) -> before.over(inherited?.find(key)) }
                }

                else -> {
                    own
                }
            }
        return PublishedBlocks(updated, inherited)
    }
}

private fun mergeLocals(
    inherited: PublishedLocals?,
    own: Map<String, ProvidedLocal<*>>,
): PublishedLocals? = if (own.isEmpty()) inherited else PublishedLocals(own, inherited)

private class PublishedLocals(
    val own: Map<String, ProvidedLocal<*>>,
    val outer: PublishedLocals?,
) {
    private var name: String? = null
    private val nextDistinct: PublishedLocals? =
        outer?.let {
            val leading = leadingName()
            if (leading != null && leading == it.leadingName()) it.nextDistinct else it
        }

    private fun leadingName(): String? = name ?: if (own.size == 1) own.keys.first().also { name = it } else null

    fun visit(accept: (ProvidedLocal<*>) -> Boolean) {
        if (outer == null) {
            for (local in own.values) accept(local)
            return
        }
        val name = leadingName()
        if (name != null && nextDistinct == null) {
            var layer: PublishedLocals? = this
            while (layer != null && !accept(layer.own.getValue(name))) layer = layer.outer
            return
        }
        val handled = HashSet<String>()
        var layer: PublishedLocals? = this
        while (layer != null) layer = layer.visitLayer(handled, accept)
    }

    private fun visitLayer(
        handled: MutableSet<String>,
        accept: (ProvidedLocal<*>) -> Boolean,
    ): PublishedLocals? {
        val name = leadingName()
        if (name != null) {
            return when {
                name in handled -> nextDistinct
                accept(own.getValue(name)) -> nextDistinct.also { handled.add(name) }
                else -> outer
            }
        }
        for ((key, local) in own) {
            if (key !in handled && accept(local)) handled.add(key)
        }
        return outer
    }
}

/** One provider's styles and the inherited chain they extend. */
internal class ProvidedStyles(
    val outer: ProvidedStyles?,
    val provider: StyleNode,
    val styles: List<SwingStyle<ComponentStyleScope>>,
) {
    // A view that inherits this exact block chain shares its read dependency.
    private var changed: MutableState<Unit>? = null

    fun observe() {
        val state = changed ?: mutableStateOf(Unit, neverEqualPolicy()).also { changed = it }
        state.value
    }

    fun invalidate() {
        changed?.value = Unit
    }

    fun over(inherited: ProvidedStyles?): ProvidedStyles =
        if (outer === inherited) this else ProvidedStyles(inherited, provider, styles)

    inline fun farthestFirst(block: (ProvidedStyles) -> Unit) {
        val previous = outer
        if (previous != null) {
            val providers = ArrayList<ProvidedStyles>()
            var current: ProvidedStyles? = previous
            while (current != null) {
                providers.add(current)
                current = current.outer
            }
            providers.fastForEachReversed(block)
        }
        block(this)
    }
}
