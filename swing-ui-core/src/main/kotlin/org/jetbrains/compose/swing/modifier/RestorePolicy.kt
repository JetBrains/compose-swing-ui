// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

/**
 * What a declaration puts back when it leaves: a [ComponentPropertyDescriptor] when its final contribution leaves,
 * as its `restores` argument declares, and a node element through [SwingModifier.NodeElement.restores].
 *
 * [EverythingWritten] and [DeclaredPropertyOnly] write the original back through the property's setter;
 * [None] leaves the property as the declaration wrote it. Composition diagnostics, when attached, read the policy
 * to hold a departing declaration to what it undertakes, and to report a departing contribution declared [None].
 */
@JvmInline
public value class RestorePolicy private constructor(
    private val id: Int,
) {
    override fun toString(): String =
        when (this) {
            EverythingWritten -> "EverythingWritten"
            DeclaredPropertyOnly -> "DeclaredPropertyOnly"
            None -> "None"
            else -> "Invalid"
        }

    /** The three a declaration chooses between. */
    public companion object {
        /**
         * Every property the declaration's write landed on stands where the modifier found it: the one the
         * declaration names, and every other its setter writes with it. The default.
         */
        @JvmStatic
        public val EverythingWritten: RestorePolicy = RestorePolicy(0)

        /**
         * The property the declaration names stands where the modifier found it, and what something else
         * works out from that write is left where it is.
         *
         * Declared where the write provokes a derivation the declaration does not make - a look and feel
         * recomputing a property of its own, a collaborator resetting its state as it is installed. Which
         * properties are derived, and from which writes, is not something the declaration can know: what one
         * look and feel derives is not what another does, so no list of names can be complete.
         */
        @JvmStatic
        public val DeclaredPropertyOnly: RestorePolicy = RestorePolicy(1)

        /**
         * Leaves the property as the final contribution wrote it: nothing restores the original value when the
         * contribution leaves. Declared where the property is left to content the next content replaces, to a
         * derivation that answers afresh as it goes, or to a collaborator the component may have replaced since the
         * write.
         */
        @JvmStatic
        public val None: RestorePolicy = RestorePolicy(2)
    }
}
