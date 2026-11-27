// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * A leaf whose preferred and minimum sizes are computed from the size it is held at.
 * A null size computer leaves that getter to the stock default.
 */
internal class HeldSizeLeaf(
    var preferred: ((held: Dimension) -> Dimension)? = null,
    var minimum: ((held: Dimension) -> Dimension)? = null,
) : JComponent() {
    /** The held size at each preferred-size query, in order. */
    val preferredQueries = mutableListOf<Dimension>()

    override fun getPreferredSize(): Dimension {
        preferredQueries += size
        return preferred?.invoke(size) ?: super.getPreferredSize()
    }

    override fun getMinimumSize(): Dimension = minimum?.invoke(size) ?: super.getMinimumSize()
}

/** A [HeldSizeLeaf] backed by a stock `JPanel`, so its default sizes are a panel's. */
internal class HeldSizePanel(
    var preferred: ((held: Dimension) -> Dimension)? = null,
    var minimum: ((held: Dimension) -> Dimension)? = null,
) : JPanel() {
    /** The held size at each preferred-size query, in order. */
    val preferredQueries = mutableListOf<Dimension>()

    override fun getPreferredSize(): Dimension {
        preferredQueries += size
        return preferred?.invoke(size) ?: super.getPreferredSize()
    }

    override fun getMinimumSize(): Dimension = minimum?.invoke(size) ?: super.getMinimumSize()
}

/**
 * A leaf that prefers a 100-pixel square and lays out that area at the width it holds, so its height follows its
 * width.
 */
internal fun narrowWrappingComponent(): HeldSizeLeaf {
    val area: (Dimension) -> Dimension = { held ->
        Dimension(100, 100 * 100 / (if (held.width > 0) held.width else 100))
    }
    return HeldSizeLeaf(preferred = area, minimum = area)
}
