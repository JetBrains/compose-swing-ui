// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt.fixture

import javax.swing.JPanel

/** A panel compiled apart from the rule tests, with members of its own that share a JDK member's name. */
open class LibraryPanel : JPanel() {
    /** Not a JDK member: no JDK type declares a `remove` taking a name. */
    fun remove(name: String): Unit = components.filter { it.name == name }.forEach { remove(it) }

    /** Not a JDK member: no JDK type declares a `validate` taking a reason. */
    fun validate(reason: String): Unit = putClientProperty("validateReason", reason)

    /** An override of the JDK member of the same signature. */
    override fun removeAll(): Unit = super.removeAll()

    /** An override of the JDK member of the same signature. */
    override fun validate(): Unit = super.validate()
}
