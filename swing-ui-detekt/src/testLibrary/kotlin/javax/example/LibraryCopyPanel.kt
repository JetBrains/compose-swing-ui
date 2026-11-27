// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package javax.example

import javax.swing.JLabel
import javax.swing.JPanel

/** A panel of a library in a `javax` package whose own `add` copies a label instead of attaching it. */
class LibraryCopyPanel : JPanel() {
    /** Adds a copy of [prototype], leaving [prototype] where it is. */
    fun add(prototype: JLabel) {
        super.add(JLabel(prototype.text))
    }
}
