// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component

/**
 * Identifies an element that ancestor nodes can declare on components below them. Keys compare by identity.
 * Each descendant inherits one declaration per key. A same-class explicit declaration masks it even when
 * the explicit declaration needs no node. Masking immediately detaches any inherited node, including a busy node.
 *
 * @property element the immutable declaration shared by the providers. It must target every [Component] and
 *   should write presentation properties only, since it reaches components whose author did not ask for it.
 */
public class ImplicitElementKey(
    public val element: SwingModifier.NodeElement<Component, *>,
)

/** Pairs an implicit key with its provider so modifier reconciliation can track provider changes and removal. */
internal class ImplicitDeclaration(
    val key: ImplicitElementKey,
    val provider: SwingModifier.Node?,
) : SwingModifier.Element

internal fun ImplicitElementKey.isMaskedBy(elements: List<SwingModifier.Element>): Boolean =
    elements.fastAny { it.javaClass === element.javaClass }

/** Finds each key's nearest provider and returns the keys in provider order, farthest first. */
internal fun SwingNodeHolder<*>.implicitDeclarations(
    explicit: List<SwingModifier.Element>,
): List<ImplicitDeclaration> {
    var nearest: NearestImplicitDeclarations? = null
    val owner = owner
    var ancestor = parent
    while (ancestor != null && ancestor.owner === owner) {
        if (ancestor is SwingNodeHolder<*>) {
            ancestor.modifierState?.current?.forEachNodeReversed { _, held ->
                if (held.isAttached) {
                    held.visitInReverse { node ->
                        if (node.implicitKeys.isNotEmpty()) {
                            val declarations = nearest ?: NearestImplicitDeclarations(explicit).also { nearest = it }
                            declarations.take(node)
                        }
                        true
                    }
                }
            }
        }
        ancestor = ancestor.parent
    }
    return nearest?.inProviderOrder().orEmpty()
}

private class NearestImplicitDeclarations(
    private val explicit: List<SwingModifier.Element>,
) {
    private val nearest = LinkedHashMap<ImplicitElementKey, ImplicitDeclaration>()

    fun take(provider: SwingModifier.Node) {
        provider.implicitKeys.fastForEachReversed { key ->
            if (key !in nearest && !key.isMaskedBy(explicit)) {
                nearest[key] = ImplicitDeclaration(key, provider)
            }
        }
    }

    fun inProviderOrder(): List<ImplicitDeclaration> = nearest.values.reversed()
}

internal fun SwingModifier.Node.providesImplicitElements(): Boolean = !visitInReverse { it.implicitKeys.isEmpty() }
