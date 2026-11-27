// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt.fixture

import javax.swing.JList
import javax.swing.ListCellRenderer

/** A list compiled apart from the rule tests, with a member of its own that shares a JDK member's name. */
open class LibraryList : JList<String>() {
    /** Not a JDK member: no JDK type declares a `setCellRenderer` taking a name. */
    fun setCellRenderer(name: String): Unit = putClientProperty("cellRendererName", name)

    /** An override of the JDK member of the same signature. */
    override fun setCellRenderer(renderer: ListCellRenderer<in String>?): Unit = super.setCellRenderer(renderer)
}
