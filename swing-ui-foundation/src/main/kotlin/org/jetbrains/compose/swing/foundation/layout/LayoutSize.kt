// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import org.jetbrains.compose.swing.foundation.graphics.NoPaintOutsets
import java.awt.Dimension
import java.awt.Insets
import javax.swing.text.JTextComponent

/**
 * The preferred size less the paint outsets, or a preferred size set on the component as set: what a policy of this
 * library measures this child at.
 */
internal val ChildMeasurable.layoutPreferredSize: Dimension
    get() = layoutSize(component.preferredSize, component.isPreferredSizeSet)

/**
 * The minimum size less the paint outsets, or a minimum set as set: what a policy of this library reads as its
 * minimum.
 */
internal val ChildMeasurable.layoutMinimumSize: Dimension
    get() = layoutSize(component.minimumSize, component.isMinimumSizeSet)

/**
 * [size], less the paint outsets [ChildMeasurable.decoratable] holds unless the size is [set] on the component: the
 * size Foundation measures and places. A side left below the outsets reads as zero. An axis at [Int.MAX_VALUE] stays
 * there.
 */
private fun ChildMeasurable.layoutSize(
    size: Dimension,
    set: Boolean,
): Dimension {
    val outsets = decoratable?.decoration?.heldPaintOutsets
    if (set || outsets == null || outsets == NoPaintOutsets) return size
    return Dimension(
        lessPaintOutsets(size.width, outsets.left + outsets.right),
        lessPaintOutsets(size.height, outsets.top + outsets.bottom),
    )
}

/**
 * This panel's border insets: the part of `getInsets()` that takes space in Foundation's layout; the paint outsets
 * do not.
 */
internal fun ConstrainedPanel.borderInsets(): Insets = border?.getBorderInsets(this) ?: NoPaintOutsets

private fun lessPaintOutsets(
    extent: Int,
    outsets: Int,
): Int = if (extent == Int.MAX_VALUE) extent else (extent - outsets).coerceAtLeast(0)

/**
 * Where this child, measured at [width] by [height], puts its baseline from the top of its layout bounds, or a
 * negative value where it puts none. `getBaseline` takes the component's Swing size and measures from the top of
 * its bounds, as `FlowLayout`, `GridBagLayout` and `GroupLayout` call it, so a decorated child is asked with its
 * paint outsets around the layout size.
 */
internal fun ChildMeasurable.layoutBaseline(
    width: Int,
    height: Int,
): Int {
    val outsets = decoratable?.decoration?.heldPaintOutsets
    if (outsets == null || outsets == NoPaintOutsets) return component.getBaseline(width, height)
    val baseline =
        component.getBaseline(width.grownBy(outsets.left + outsets.right), height.grownBy(outsets.top + outsets.bottom))
    return if (baseline < 0) baseline else baseline - outsets.top
}

/**
 * Lays this child's markup out at the size it holds by reading its baseline where its layout width changed from
 * [previousWidth].
 * A label showing HTML lays its markup out at a new width only there or when painted, and a paint that lays it out
 * revalidates it where its height changes, which starts another validation. Its preferred size and its baseline result
 * from the markup as last laid out: `getBaseline` places the text by the markup's height before it lays the markup out
 * at the specified width. So a preference read at a new width lays the markup out first.
 * A new height alone never reflows markup.
 */
internal fun ChildMeasurable.layOutMarkupIfWidthChanged(previousWidth: Int) {
    if (layoutWidth != previousWidth) layoutBaseline(layoutWidth, layoutHeight)
}

/**
 * Swing text can retain its previous line layout when the offered width leaves no room inside its insets.
 * Use the text UI's minimum width for that query. Placement still uses the width granted by the layout.
 */
internal fun ChildMeasurable.textPreferenceWidth(
    width: Int,
    maxWidth: Int,
    maySizeStockChildren: Boolean,
): Int {
    val canSizeText = maySizeStockChildren && maxWidth != Constraints.Infinity && width > 0
    val text = component as? JTextComponent
    if (!canSizeText || text == null) return width
    val insets = text.insets
    val minimum = if (width <= insets.left + insets.right) text.ui?.getMinimumSize(text) else null
    return minimum?.let { width.coerceAtLeast(layoutSize(it, set = false).width) } ?: width
}
