// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.components.style.LabelStyleScope
import java.awt.Font
import javax.swing.JComponent

internal const val RAMP_MILLIS = 300

internal const val WIDE = 40

internal const val MANY_STARS = 100

internal val SmallFont = Font(Font.DIALOG, Font.PLAIN, 12)

internal val SwatchKind =
    SwingStyleKind<LabelStyleScope, Unit>({ base, _ -> object : LabelStyleScope, ComponentStyleScope by base {} })

/** The new values of every change of [property] from now on. */
internal fun JComponent.newValuesOf(property: String): MutableList<Any?> {
    val changes = ArrayList<Any?>()
    addPropertyChangeListener(property) { changes += it.newValue }
    return changes
}
