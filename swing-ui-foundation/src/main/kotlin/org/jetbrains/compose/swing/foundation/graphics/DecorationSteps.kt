// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.graphics

import org.jetbrains.compose.swing.foundation.layout.LayoutModifierNode
import org.jetbrains.compose.swing.foundation.layout.PaintOutsets
import org.jetbrains.compose.swing.foundation.layout.PaintOutsetsNode
import org.jetbrains.compose.swing.foundation.layout.PlacementLayer
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.util.fastAll
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastForEach
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.Rectangle
import java.awt.Shape
import java.awt.geom.AffineTransform
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import javax.swing.SwingUtilities
import kotlin.math.floor

/**
 * The steps a component's modifier declares, outermost first, and what they report together. Two are equal when they
 * hold the same steps reporting the same outsets, and the same [paintOutsets].
 */
internal class DecorationSteps private constructor(
    internal val decorators: List<Decorator>,
    /**
     * The value the modifier's `paintOutsets` declaration holds, or null where it declares none or
     * [PaintOutsets.Decoration].
     */
    val paintOutsets: PaintOutsets?,
    /** The caches of the steps, outermost first; a node's caches are next to each other. */
    val drawCaches: List<DrawCache>,
) {
    /** The [Decorator.outsets] of the steps, added together. */
    val outsets: Insets =
        run {
            var top = 0
            var left = 0
            var bottom = 0
            var right = 0
            decorators.fastForEach {
                val outsets = it.outsets
                top += outsets.top
                left += outsets.left
                bottom += outsets.bottom
                right += outsets.right
            }
            Insets(top, left, bottom, right)
        }

    /** Whether every step answers [Decorator.isOpaque] now; the library reads it once per gathering. */
    val isOpaque: Boolean get() = decorators.fastAll { it.isOpaque }

    val isEmpty: Boolean get() = decorators.isEmpty()

    /**
     * Whether every step returns `true` from [Decorator.repaintsWithinOutsets]. A `false` result makes a Foundation
     * container's repaint over the child grow to the child's whole bounds.
     */
    val repaintsWithinOutsets: Boolean get() = decorators.fastAll { it.repaintsWithinOutsets }

    /**
     * Whether a step paints past the content, or transforms or clips what is inside it, at layout bounds of [width]
     * by [height].
     */
    fun needsPaintBounds(
        width: Int,
        height: Int,
    ): Boolean =
        outsets != NoPaintOutsets ||
            decorators.fastAny { it.needsPaintBounds(width, height) }

    /** Whether every step that paints at a layout node's box paints at layout bounds of [width] by [height]. */
    fun paintsAtLayoutBox(
        width: Int,
        height: Int,
    ): Boolean = decorators.fastAll { it !is BoxedStep || it.isAtLayoutBox(width, height) }

    /**
     * Tells every step's cache that content may change, on any thread: graphics were taken outside paint where
     * [outsidePaint], and otherwise the component asked to be repainted or painted at once. Where not [outsidePaint],
     * the request settles a redraw that is owed: the paint it asks for covers the whole bounds and is that redraw's
     * paint.
     *
     * @param outsidePaint whether graphics were taken outside paint.
     * @return whether a cache owed a redraw that [DecorationModifierNode.invalidateLayerProperties] asked for, on the
     *   event dispatch thread. Always false where [outsidePaint].
     */
    fun onContentMayChange(outsidePaint: Boolean): Boolean {
        val onEventDispatchThread = SwingUtilities.isEventDispatchThread()
        val settlesRedraw = !outsidePaint
        var owed = false
        // Innermost first: a recording that reads the moved count of an outer cache finds every cache inside it
        // invalid too, also off the event dispatch thread.
        for (index in drawCaches.lastIndex downTo 0) {
            val cache = drawCaches[index]
            if (settlesRedraw && onEventDispatchThread && cache.takeOwedRedraw()) owed = true
            cache.onContentMayChange(outsidePaint, onEventDispatchThread)
        }
        return owed
    }

    /** Tells every step's cache that the component's decoration paint begins. */
    fun onPaintBegun() {
        if (SwingUtilities.isEventDispatchThread()) drawCaches.fastForEach { it.onPaintBegun() }
    }

    /** The layer the component's container places it with, the outermost step, or null for none. */
    val containerLayer: PlacementLayer? get() = decorators.firstOrNull() as? PlacementLayer.ContainerLayer

    /** These steps inside [layer], in place of their [containerLayer]; these steps themselves where it is that one. */
    fun inContainerLayer(layer: PlacementLayer?): DecorationSteps {
        val held = containerLayer
        if (layer === held) return this
        val decorators = ArrayList<Decorator>(decorators.size + 1)
        val caches = ArrayList<DrawCache>(drawCaches.size + 1)
        if (layer != null) {
            decorators += layer
            caches += layer.drawCache
        }
        val skipped = if (held == null) 0 else 1
        decorators.addAll(this.decorators.subList(skipped, this.decorators.size))
        drawCaches.fastForEach { if (held == null || it !== held.drawCache) caches += it }
        return if (decorators.isEmpty() && paintOutsets == null) {
            None
        } else {
            DecorationSteps(decorators, paintOutsets, caches)
        }
    }

    /** Whether a placement layer among the steps rotates or scales what is inside it. */
    val isTransformed: Boolean get() = decorators.fastAny { it is PlacementLayer && it.transform != null }

    /** Whether a placement layer among the steps rotates, scales or clips what is inside it. */
    val isClippedOrTransformed: Boolean get() =
        decorators.fastAny {
            it is PlacementLayer &&
                (it.transform != null || it.clips)
        }

    /**
     * Maps [point], in layout coordinates, back through the placement layers, outermost first, to the content point
     * painted there.
     *
     * @return false where no content paints at [point]; see [PlacementLayer.toContent].
     */
    fun toContent(
        point: Point2D.Double,
        clipped: Boolean,
    ): Boolean = decorators.fastAll { it !is PlacementLayer || it.toContent(point, clipped) }

    /**
     * Maps [point] as [toContent] does with the layers' clips, to where the component's children paint; false also
     * where the paint bounds of another step, at layout bounds of [width] by [height], cut [point] away.
     */
    fun toChildContent(
        point: Point2D.Double,
        width: Int,
        height: Int,
    ): Boolean {
        var pixel: Rectangle2D.Double? = null
        return decorators.fastAll { decorator ->
            if (decorator is PlacementLayer) {
                decorator.toContent(point, clipped = true)
            } else {
                val seed = pixel ?: Rectangle2D.Double().also { pixel = it }
                decorator.paintsContentAt(seed, point.x, point.y, width, height)
            }
        }
    }

    /**
     * Paints [content] inside the steps, outermost first, each in a graphics of its own so what one leaves on it
     * reaches nothing else. A step whose node is no longer attached, left over from a pass that threw before its
     * hand-over, paints only what is inside it. [start] is the transform the component's decoration started painting
     * under, before it moved to the layout origin. Each placement layer maps a fade's recording area back through it.
     */
    fun paint(
        start: AffineTransform,
        graphics: Graphics2D,
        width: Int,
        height: Int,
        content: (Graphics2D, Int, Int) -> Unit,
    ) {
        fun step(
            stepGraphics: Graphics2D,
            stepWidth: Int,
            stepHeight: Int,
            index: Int,
        ) {
            if (index == decorators.size) return content(stepGraphics, stepWidth, stepHeight)
            val decorator = decorators[index]
            val next = { inner: Graphics2D, w: Int, h: Int -> step(inner, w, h, index + 1) }
            val decorated = stepGraphics.create() as Graphics2D
            try {
                when {
                    decorator is PlacementLayer -> decorator.paint(start, decorated, stepWidth, stepHeight, next)
                    decorator.isAttached -> decorator.paintStep(decorated, stepWidth, stepHeight, next)
                    else -> next(decorated, stepWidth, stepHeight)
                }
            } finally {
                decorated.dispose()
            }
        }
        step(graphics, width, height, 0)
    }

    /** Grows [bounds] to the paint bounds over them of every step, in place. */
    fun growToPaintBounds(
        bounds: Rectangle,
        width: Int,
        height: Int,
    ) {
        bounds.setBounds(decorators.paintBoundsOutward(Rectangle(bounds), decorators.lastIndex, width, height).bounds)
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is DecorationSteps &&
                    decorators == other.decorators &&
                    outsets == other.outsets &&
                    paintOutsets == other.paintOutsets
            )

    override fun hashCode(): Int {
        var result = decorators.hashCode()
        result = 31 * result + outsets.hashCode()
        result = 31 * result + (paintOutsets?.hashCode() ?: 0)
        return result
    }

    companion object {
        /** No steps. */
        val None: DecorationSteps = DecorationSteps(emptyList(), null, emptyList())

        /**
         * The [DecorationModifierNode]s, leaving out those that paint nothing, and the
         * [steps][LayoutModifierNode.decorationStep] of the [LayoutModifierNode]s among [nodes], in order, inside the
         * [containerLayer] of [replaced] where it holds one.
         *
         * A step declared before a layout node paints at the box of the first layout node declared after it; one
         * declared after every layout node paints at the component's layout bounds. A layout node's decorator paints
         * at the node's own box, and its layer in the component's coordinates. A [PaintOutsetsNode] boxes no step;
         * the steps hold its value.
         */
        fun of(
            nodes: List<SwingModifier.Node>,
            replaced: DecorationSteps,
        ): DecorationSteps {
            val containerLayer = replaced.containerLayer
            val decorators = ArrayList<Decorator>()
            val caches = ArrayList<DrawCache>()
            if (containerLayer != null) {
                decorators += containerLayer
                caches += containerLayer.drawCache
            }
            // The steps declared since the last layout node, which paint at the next one's box.
            var unboxed = decorators.size
            var paintOutsets: PaintOutsets? = null
            nodes.fastForEach { node ->
                when (node) {
                    is PaintOutsetsNode -> {
                        paintOutsets = node.outsets.takeIf { it != PaintOutsets.Decoration }
                    }

                    is LayoutModifierNode -> {
                        for (index in unboxed until decorators.size) {
                            decorators[index] = BoxedStep(decorators[index], node)
                        }
                        val step = node.decorationStep
                        val layer = node.layerOrNull
                        if (step != null && step === layer) {
                            decorators += layer
                            caches += layer.drawCache
                        } else if (step != null) {
                            decorators += BoxedStep(step, node)
                        }
                        unboxed = decorators.size
                    }

                    is DecorationModifierNode<*> -> {
                        if (!node.paintsNothing) {
                            decorators += node
                            caches += node.drawCaches
                        }
                    }
                }
            }
            if (decorators.isEmpty() && paintOutsets == null) return None
            return DecorationSteps(decorators, paintOutsets, caches)
        }
    }
}

/**
 * The bounds of the innermost clipping placed layer's box, mapped through the steps outside it, in layout coordinates
 * at layout bounds of [width] by [height]; null where no placed layer clips.
 */
internal fun DecorationSteps.placedClipBounds(
    width: Int,
    height: Int,
): Rectangle? {
    var clipIndex = -1
    for (index in decorators.lastIndex downTo 0) {
        val decorator = decorators[index]
        if (decorator is PlacementLayer && decorator.hasPlacedLayer && decorator.clips) {
            clipIndex = index
            break
        }
    }
    if (clipIndex < 0) return null
    val clip = decorators[clipIndex] as PlacementLayer
    val box = Rectangle(clip.boxX, clip.boxY, clip.boxWidth, clip.boxHeight)
    return decorators.paintBoundsOutward(box, clipIndex, width, height).bounds
}

/** Maps [seed] through the steps from [start] outward to the first. */
private fun List<Decorator>.paintBoundsOutward(
    seed: Shape,
    start: Int,
    width: Int,
    height: Int,
): Shape {
    var painted = seed
    for (index in start downTo 0) painted = this[index].paintBounds(painted, width, height)
    return painted
}

/** Paints this step; a [DecorationModifierNode] is also told the size of the paint. */
private fun Decorator.paintStep(
    graphics: Graphics2D,
    width: Int,
    height: Int,
    content: (Graphics2D, Int, Int) -> Unit,
) {
    if (this is DecorationModifierNode<*>) {
        paintAtSize(graphics, width, height, content)
    } else {
        paint(graphics, width, height, content)
    }
}

/** Whether the node declaring this step, where the step is a modifier node itself, is attached. */
private val Decorator.isAttached: Boolean get() = this !is SwingModifier.Node || isAttached

/**
 * A [decorator] painting at the [box][LayoutModifierNode.box] of [layoutNode], where a Foundation container places
 * the component through that node, and at the component's layout bounds otherwise. It hands on the component's own
 * coordinates and size. [decorator] is a [DecorationModifierNode] or a layout node's own
 * [LayoutModifierNode.decorator]; one that works out its own paint bounds works them out at the box.
 *
 * It may paint past the component's layout bounds, into its paint outsets.
 */
private class BoxedStep(
    val decorator: Decorator,
    val layoutNode: LayoutModifierNode,
) : Decorator {
    /** The layout box, reused by every paint and query; both run only on the event dispatch thread. */
    private val fallbackDecorationLayoutBounds = Rectangle()

    /** The decoration's bounds, in the component's layout coordinates, at layout size [width] by [height]. */
    fun decorationLayoutBounds(
        width: Int,
        height: Int,
    ): Rectangle {
        val placed = layoutNode.box
        return if (layoutNode.child == null || placed == null) {
            fallbackDecorationLayoutBounds.apply { setBounds(0, 0, width, height) }
        } else {
            placed
        }
    }

    /** Whether it paints at layout bounds of [width] by [height]. */
    fun isAtLayoutBox(
        width: Int,
        height: Int,
    ): Boolean {
        val box = decorationLayoutBounds(width, height)
        return box.x == 0 && box.y == 0 && box.width == width && box.height == height
    }

    override fun needsPaintBounds(
        width: Int,
        height: Int,
    ): Boolean {
        val box = decorationLayoutBounds(width, height)
        return box.x != 0 || box.y != 0 || box.width != width || box.height != height ||
            decorator.needsPaintBounds(box.width, box.height)
    }

    override val outsets: Insets get() = decorator.outsets

    override val isOpaque: Boolean get() = decorator.isOpaque

    override val repaintsWithinOutsets: Boolean get() = decorator.repaintsWithinOutsets

    override fun paintBounds(
        content: Shape,
        width: Int,
        height: Int,
    ): Shape {
        val box = decorationLayoutBounds(width, height)
        val bounds = content.bounds
        bounds.translate(-box.x, -box.y)
        return decorator.paintBounds(bounds, box.width, box.height).bounds.apply { translate(box.x, box.y) }
    }

    override fun paint(
        graphics: Graphics2D,
        width: Int,
        height: Int,
        content: (Graphics2D, Int, Int) -> Unit,
    ) {
        if (!layoutNode.isAttached || !decorator.isAttached) return content(graphics, width, height)
        val box = decorationLayoutBounds(width, height)
        val x = box.x
        val y = box.y
        graphics.translate(x, y)
        decorator.paintStep(graphics, box.width, box.height) { inner, _, _ ->
            inner.translate(-x, -y)
            try {
                content(inner, width, height)
            } finally {
                inner.translate(x, y)
            }
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is BoxedStep && decorator == other.decorator && layoutNode === other.layoutNode)

    override fun hashCode(): Int = 31 * decorator.hashCode() + layoutNode.hashCode()
}

/**
 * Whether this step, in a box of [width] by [height], paints its content at ([x], [y]): whether its paint bounds of
 * content filling the pixel there cover the point. [pixel] is set to that content; a [BoxedStep] asks its decorator at
 * its decoration bounds.
 */
private fun Decorator.paintsContentAt(
    pixel: Rectangle2D.Double,
    x: Double,
    y: Double,
    width: Int,
    height: Int,
): Boolean {
    if (this is BoxedStep) {
        val box = decorationLayoutBounds(width, height)
        return decorator.paintsContentAt(pixel, x - box.x, y - box.y, box.width, box.height)
    }
    pixel.setRect(floor(x), floor(y), 1.0, 1.0)
    return paintBounds(pixel, width, height).contains(x, y)
}

/** Insets of zero on every edge, shared and never modified. */
internal val NoPaintOutsets: Insets = Insets(0, 0, 0, 0)

/**
 * Whether the paint bounds these steps give content the size of layout bounds of [width] by [height] reach past those
 * bounds further than the steps' [outsets][DecorationSteps.outsets] do on a side: a step moves the content, as a step
 * translating it does, and not only spreads it. [paintedBounds] holds these steps' already-computed paint bounds.
 */
internal fun DecorationSteps.movesContent(
    width: Int,
    height: Int,
    paintedBounds: Rectangle? = null,
): Boolean {
    if (!needsPaintBounds(width, height)) return false
    val painted = paintedBounds ?: Rectangle(0, 0, width, height).also { growToPaintBounds(it, width, height) }
    return -painted.x > outsets.left || -painted.y > outsets.top ||
        painted.x + painted.width - width > outsets.right || painted.y + painted.height - height > outsets.bottom
}
