// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

/** How a pass treats a declaration equal to the one its record holds. */
internal sealed interface WriteMode {
    /**
     * Whether [incoming], the declaration [record] is offered, is kept by [record] without writing.
     *
     * @param record the record offered [incoming].
     * @param incoming the declaration offered to [record].
     * @param retry whether a failed pass may have left an equal declaration unapplied.
     */
    fun reuse(
        record: NodeRecord<*, *>,
        incoming: SwingModifier.Element,
        retry: Boolean = false,
    ): Boolean

    /** Whether a declaration equal to the held one is written again. */
    val rewritesEqual: Boolean

    /**
     * Whether [incoming] is written over [held].
     *
     * @param held the declaration a record holds.
     * @param incoming the declaration offered in its place.
     */
    fun writes(
        held: SwingModifier.Element,
        incoming: SwingModifier.Element,
    ): Boolean

    /** An equal declaration keeps its node without writing. */
    data object ReuseEqual : WriteMode {
        override val rewritesEqual: Boolean get() = false

        override fun writes(
            held: SwingModifier.Element,
            incoming: SwingModifier.Element,
        ): Boolean = held != incoming

        override fun reuse(
            record: NodeRecord<*, *>,
            incoming: SwingModifier.Element,
            retry: Boolean,
        ): Boolean = record.reuse(incoming)
    }

    /** An equal declaration is written again, because an earlier record wrote or moved. */
    data object RewriteEqual : WriteMode {
        override val rewritesEqual: Boolean get() = true

        override fun writes(
            held: SwingModifier.Element,
            incoming: SwingModifier.Element,
        ): Boolean = true

        override fun reuse(
            record: NodeRecord<*, *>,
            incoming: SwingModifier.Element,
            retry: Boolean,
        ): Boolean = !retry && record is ComponentNodeRecord<*, *> && !record.writesProperties && record.reuse(incoming)
    }
}
