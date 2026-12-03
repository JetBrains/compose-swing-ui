// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.ComponentProperties
import java.awt.Cursor

/**
 * Sets `cursor`; `null` restores the inherited cursor.
 *
 * @param cursor the pointer shape shown over the component while it is visible, displayable and enabled,
 *   and over every child that has none of its own. A platform that cannot change the pointer shape shows
 *   nothing different.
 * @see java.awt.Component.setCursor
 */
public fun ComponentStyleScope.cursor(cursor: Cursor?): Unit = CursorProperty.provide(cursor)

private val CursorProperty = stylePropertyOf(ComponentProperties.cursor)
