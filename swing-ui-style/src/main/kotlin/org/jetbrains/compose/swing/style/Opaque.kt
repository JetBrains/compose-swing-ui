// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.ComponentProperties

/**
 * Sets `isOpaque` - required for [background] to actually paint.
 *
 * When a style stops setting it, a button whose original flag matched `contentAreaFilled` goes back to following
 * the fill. Any other button goes back to its original flag. A menu item is the exception: its flag is
 * independent of the fill, so it always goes back to its original value.
 *
 * @param opaque `true` promises the component paints every pixel of its bounds, letting Swing skip what is behind
 *   it; `false` lets the parent show through.
 * @see javax.swing.JComponent.setOpaque
 */
public fun SwingComponentStyleScope.opaque(opaque: Boolean): Unit = OpaqueProperty.provide(opaque)

private val OpaqueProperty = stylePropertyOf(ComponentProperties.opaque)
