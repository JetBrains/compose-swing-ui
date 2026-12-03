// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.util.lerp
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Insets
import java.awt.Point
import java.awt.Rectangle
import javax.swing.plaf.ColorUIResource
import javax.swing.plaf.UIResource
import kotlin.math.roundToInt

/**
 * [between] with `a` and `b` themselves at 0 and 1, and `b` itself for a value equal to it, so an animation ends
 * on the value it was given.
 *
 * @param a the value at 0.
 * @param b the value at 1.
 * @param t the fraction of the way from [a] to [b].
 * @param between the interpolation for a [t] other than 0 or 1, which a spring can overshoot; it is not called at
 *   0 or 1.
 */
internal inline fun <V> interpolated(
    a: V,
    b: V,
    t: Float,
    between: (a: V, b: V, t: Float) -> V,
): V =
    when (t) {
        0f -> a
        1f -> b
        else -> between(a, b, t).let { if (it == b) b else it }
    }

internal fun <V> interpolating(between: (a: V, b: V, t: Float) -> V): (a: V, b: V, t: Float) -> V =
    { a, b, t -> interpolated(a, b, t, between) }

/** An integer size, rounded and floored at zero. */
internal val SizeInterpolation: (a: Int, b: Int, t: Float) -> Int =
    interpolating { a, b, t -> lerp(a, b, t).coerceAtLeast(0) }

/** A point, each coordinate rounded. */
internal val PointInterpolation: (a: Point, b: Point, t: Float) -> Point =
    interpolating { a, b, t -> Point(lerp(a.x, b.x, t), lerp(a.y, b.y, t)) }

/** A dimension, each side rounded and floored at zero. */
internal val DimensionInterpolation: (a: Dimension, b: Dimension, t: Float) -> Dimension =
    interpolating { a, b, t ->
        Dimension(SizeInterpolation(a.width, b.width, t), SizeInterpolation(a.height, b.height, t))
    }

/** A rectangle: the origin rounded, the width and height rounded and floored at zero. */
internal val RectangleInterpolation: (a: Rectangle, b: Rectangle, t: Float) -> Rectangle =
    interpolating { a, b, t ->
        Rectangle(
            lerp(a.x, b.x, t),
            lerp(a.y, b.y, t),
            SizeInterpolation(a.width, b.width, t),
            SizeInterpolation(a.height, b.height, t),
        )
    }

/**
 * The insets [fraction] of the way from [start] to [stop], each side rounded to the nearest integer.
 *
 * A side may be negative, as a margin may be, and a [fraction] outside 0..1 extrapolates. Neither argument is
 * changed. The result is [start] itself at 0, [stop] itself at 1 and [stop] itself when it equals [stop]; any other
 * result is new insets.
 *
 * @param start the insets at a [fraction] of 0.
 * @param stop the insets at a [fraction] of 1.
 * @param fraction how far from [start] to [stop] the result lies.
 * @return the interpolated insets.
 */
public fun lerp(
    start: Insets,
    stop: Insets,
    fraction: Float,
): Insets =
    interpolated(start, stop, fraction) { a, b, t ->
        Insets(
            lerp(a.top, b.top, t),
            lerp(a.left, b.left, t),
            lerp(a.bottom, b.bottom, t),
            lerp(a.right, b.right, t),
        )
    }

/**
 * Interpolates a Swing color in Oklab and its alpha separately, keeping [start]'s [UIResource] status.
 *
 * The fraction is clamped to 0..1. At zero the result is [start] itself. At one the result has [stop]'s channels
 * and is [stop] itself if [start] and [stop] have the same [UIResource] status. A style animation installs [stop]
 * itself when it ends.
 *
 * @param start the color at the beginning of the animation.
 * @param stop the color the animation ends on.
 * @param fraction the current progress of the animation.
 * @return the frame color with the same [UIResource] status as [start].
 */
public fun interpolateColorFrame(
    start: Color,
    stop: Color,
    fraction: Float,
): Color {
    val color = lerp(start, stop, fraction)
    val fromLookAndFeel = start is UIResource
    return when {
        fromLookAndFeel == (color is UIResource) -> color
        fromLookAndFeel -> ColorUIResource(color)
        else -> Color(color.rgb, true)
    }
}

/** Interpolates the size of fonts that differ only by size. */
internal object FontInterpolation : (Font, Font, Float) -> Font, SelectiveInterpolation {
    override fun canInterpolate(
        from: Any,
        to: Any,
    ): Boolean = from is Font && to is Font && from.deriveFont(to.size2D) == to

    override fun invoke(
        a: Font,
        b: Font,
        t: Float,
    ): Font =
        interpolated(a, b, t) { start, stop, fraction ->
            stop.deriveFont(lerp(start.size2D, stop.size2D, fraction).roundToInt().coerceAtLeast(0).toFloat())
        }
}
