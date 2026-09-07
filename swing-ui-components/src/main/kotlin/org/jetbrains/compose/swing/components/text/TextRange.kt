// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.text

/**
 * A range of characters in a text document, expressed as a directional anchor([start])/caret([end])
 * pair of offsets.
 *
 * In a selection, [start] is [javax.swing.text.Caret.getMark], the fixed anchor, and [end] is
 * [javax.swing.text.Caret.getDot], the moving caret. `TextRange(2, 5)` anchors at 2 with the caret at
 * 5, while `TextRange(5, 2)` is [reversed], anchored at 5 with the caret at 2. Whichever of the two
 * offsets is higher is exclusive, so both ranges cover three characters. A range where [start] equals
 * [end] is [collapsed].
 *
 * Both offsets must be non-negative; a negative one throws [IllegalArgumentException].
 */
@JvmInline
public value class TextRange private constructor(
    private val packedValue: Long,
) {
    public constructor(start: Int, end: Int) : this(packRange(start, end))

    /** The anchor offset of this range. */
    public val start: Int get() = (packedValue shr Int.SIZE_BITS).toInt()

    /** The caret offset of this range. */
    public val end: Int get() = (packedValue and LOW_MASK).toInt()

    /** True when [start] equals [end], a caret with no selection. */
    public val collapsed: Boolean get() = start == end

    /** True when the caret sits before the anchor. */
    public val reversed: Boolean get() = start > end

    override fun toString(): String = "TextRange($start, $end)"
}

private const val LOW_MASK = 0xFFFF_FFFFL

private fun packRange(
    start: Int,
    end: Int,
): Long {
    require(start >= 0 && end >= 0) { "start and end cannot be negative. [start: $start, end: $end]" }
    return (start.toLong() shl Int.SIZE_BITS) or (end.toLong() and LOW_MASK)
}
