// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt.fixture

import javax.swing.JLabel
import javax.swing.JPanel

/** A panel compiled apart from the rule tests whose own `add` copies a label instead of attaching it. */
class LibraryCopyPanel : JPanel() {
    /** Adds a copy of [prototype], leaving [prototype] where it is. */
    fun add(prototype: JLabel) {
        super.add(JLabel(prototype.text))
    }
}
