// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.ComponentProperties
import java.awt.Color

/**
 * Sets `background`; on a non-opaque component also set `opaque` to `true` for it to paint.
 *
 * @param color the background color; `null` takes the color from the parent container. Which parts of a
 *   component the color reaches is up to that component and to the platform.
 * @see java.awt.Component.setBackground
 */
public fun ComponentStyleScope.background(color: Color?): Unit = BackgroundProperty.provide(color)

private val BackgroundProperty = stylePropertyOf(ComponentProperties.background, interpolate = ::interpolateColorFrame)
