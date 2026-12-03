// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.util.lerp

/**
 * Sets the horizontal alignment along the x axis, where `0.0` aligns to the left, `0.5` centers, and `1.0` aligns
 * to the right. A parent that honors alignment - a vertical `BoxLayout` - lines its children up by this value, so
 * siblings given the same alignment stay in one column.
 *
 * A component holding no alignment of its own reports the one its layout manager derives - a `BoxLayout` derives
 * it from the children present - or the centered default where none is derived. A style that stops setting it
 * writes the alignment the layout derives at that moment. An alignment the component holds is restored only where
 * it differs from the one its layout derives as the style first sets it. An alignment that matches it is read as
 * none.
 *
 * @param value the fraction of the component's width the parent lines its children up on; Swing clamps a value
 *   outside `0.0..1.0` into that range rather than rejecting it.
 * @see javax.swing.JComponent.setAlignmentX
 */
public fun SwingComponentStyleScope.alignmentX(value: Float): Unit = AlignmentXProperty.provide(value)

/**
 * Sets the vertical alignment along the y axis, where `0.0` aligns to the top, `0.5` centers, and `1.0` aligns to
 * the bottom. A parent that honors alignment - a horizontal `BoxLayout` - lines its children up by this value, so
 * siblings given the same alignment stay on one row.
 *
 * A style that stops setting it restores the alignment as [alignmentX] describes.
 *
 * @param value the fraction of the component's height the parent lines its children up on; Swing clamps a value
 *   outside `0.0..1.0` into that range rather than rejecting it.
 * @see javax.swing.JComponent.setAlignmentY
 */
public fun SwingComponentStyleScope.alignmentY(value: Float): Unit = AlignmentYProperty.provide(value)

private val AlignmentXProperty =
    stylePropertyOf(ComponentProperties.alignmentX, restores = RestorePolicy.None, interpolate = ::lerp)

private val AlignmentYProperty =
    stylePropertyOf(ComponentProperties.alignmentY, restores = RestorePolicy.None, interpolate = ::lerp)
