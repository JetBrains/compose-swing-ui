// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.annotations.Nls
import org.jetbrains.compose.swing.annotations.InternalSwingUiApi
import java.awt.Color
import java.awt.Component
import java.awt.ComponentOrientation
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.LayoutManager2
import java.awt.Point
import java.awt.Rectangle
import javax.swing.AbstractButton
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.JToolBar

/**
 * Descriptors for plain Swing bean properties. Removing the last declaration restores the value read
 * before the first write, unless the descriptor's restore policy leaves the component as it stands.
 */
@InternalSwingUiApi
public object ComponentProperties {
    /** Background color; removal restores the value held before the first write. */
    public val background: ComponentPropertyDescriptor<Component, Color?> =
        ComponentPropertyDescriptor(
            name = "background",
            read = { if (it.isBackgroundSet) it.background else null },
            write = { component, value ->
                component.background = value
                // JComponent.setBackground already repaints. A plain AWT Component does not, so the
                // new color would not show until an unrelated repaint - request one here. A color is
                // read at paint only, so it asks for no layout.
                if (component !is JComponent) component.repaint()
            },
        )

    /** Foreground color; removal restores the value held before the first write. */
    public val foreground: ComponentPropertyDescriptor<Component, Color?> =
        ComponentPropertyDescriptor(
            name = "foreground",
            read = { if (it.isForegroundSet) it.foreground else null },
            write = { component, value ->
                component.foreground = value
                // JComponent.setForeground already repaints. A plain AWT Component does not, so the
                // new color would not show until an unrelated repaint - request one here. A color is
                // read at paint only, so it asks for no layout.
                if (component !is JComponent) component.repaint()
            },
        )

    /** Font; removal restores the value held before the first write. */
    public val font: ComponentPropertyDescriptor<Component, Font?> =
        ComponentPropertyDescriptor(
            name = "font",
            read = { if (it.isFontSet) it.font else null },
            write = { component, value ->
                component.font = value
                // JComponent.setFont already revalidates and repaints. A plain AWT Component only
                // invalidates, so request both here: a font changes the size, which needs a relayout,
                // and the glyphs, which need a repaint even where the bounds stay the same.
                if (component !is JComponent) {
                    component.revalidate()
                    component.repaint()
                }
            },
        )

    /** Mouse cursor; removal restores the value held before the first write. */
    public val cursor: ComponentPropertyDescriptor<Component, Cursor?> =
        ComponentPropertyDescriptor(
            name = "cursor",
            read = { if (it.isCursorSet) it.cursor else null },
            write = { component, value -> component.cursor = value },
        )

    /** Whether the component accepts input; removal restores its original enabled state. */
    public val enabled: ComponentPropertyDescriptor<Component, Boolean> =
        ComponentPropertyDescriptor(
            name = "enabled",
            read = { it.isEnabled },
            write = { component, value -> component.isEnabled = value },
        )

    /** Whether the component is shown; removal restores its original visibility. */
    public val visible: ComponentPropertyDescriptor<Component, Boolean> =
        ComponentPropertyDescriptor(
            name = "visible",
            read = { it.isVisible },
            write = { component, value -> component.isVisible = value },
        )

    /** Whether the component can receive keyboard focus; removal restores its original focusability. */
    public val focusable: ComponentPropertyDescriptor<Component, Boolean> =
        ComponentPropertyDescriptor(
            name = "focusable",
            read = { it.isFocusable },
            write = { component, value -> component.isFocusable = value },
        )

    /** Text and layout direction; removal restores the original orientation. */
    public val componentOrientation: ComponentPropertyDescriptor<Component, ComponentOrientation> =
        ComponentPropertyDescriptor(
            name = "componentOrientation",
            read = { it.componentOrientation },
            // Honest Swing semantics: set on this component only; do not recurse to children.
            // Setting the property only invalidates. Orientation flips leading and end layout positions,
            // which needs a relayout, and moves what the component paints leading-aligned inside bounds that
            // stay the same, which needs a repaint.
            write = { component, value ->
                component.componentOrientation = value
                component.revalidate()
                component.repaint()
            },
        )

    /** Horizontal alignment; removal restores the original alignment or the layout's default. */
    public val alignmentX: ComponentPropertyDescriptor<JComponent, Float?> =
        ComponentPropertyDescriptor(
            name = "alignmentX",
            read = { if (it.alignmentX == it.layoutAlignmentX) null else it.alignmentX },
            write = { component, alignment ->
                component.alignmentX = alignment ?: component.layoutAlignmentX
                component.revalidate()
            },
        )

    /** Vertical alignment; removal restores the original alignment or the layout's default. */
    public val alignmentY: ComponentPropertyDescriptor<JComponent, Float?> =
        ComponentPropertyDescriptor(
            name = "alignmentY",
            read = { if (it.alignmentY == it.layoutAlignmentY) null else it.alignmentY },
            write = { component, alignment ->
                component.alignmentY = alignment ?: component.layoutAlignmentY
                component.revalidate()
            },
        )

    /** Tooltip text; removal restores the original text. */
    public val toolTipText: ComponentPropertyDescriptor<JComponent, @Nls String?> =
        ComponentPropertyDescriptor(
            name = "toolTipText",
            read = { it.toolTipText },
            write = { component, value: @Nls String? -> component.toolTipText = value },
        )

    /**
     * The opaque flag. A button whose flag matches its content fill has no original of its own: removal
     * makes the flag follow the fill again, whatever the look and feel's default is.
     */
    public val opaque: ComponentPropertyDescriptor<JComponent, Boolean?> =
        ComponentPropertyDescriptor(
            name = "opaque",
            targetType = JComponent::class.java,
            read = { if (it.followsContentFill()) null else it.isOpaque },
            write = { component, value ->
                val opaque = value ?: (component as? AbstractButton)?.isContentAreaFilled
                if (opaque != null) component.isOpaque = opaque
            },
            readBack = { component, original -> if (original == null) null else component.isOpaque },
        )

    /** Preferred size; removal restores the original explicit size or layout-driven sizing. */
    public val preferredSize: ComponentPropertyDescriptor<Component, Dimension?> =
        ComponentPropertyDescriptor(
            name = "preferredSize",
            read = { if (it.isPreferredSizeSet) it.preferredSize else null },
            write = { component, value ->
                component.preferredSize = value
                component.revalidate()
            },
        )

    /** Minimum size; removal restores the original explicit size or layout-driven sizing. */
    public val minimumSize: ComponentPropertyDescriptor<Component, Dimension?> =
        ComponentPropertyDescriptor(
            name = "minimumSize",
            read = { if (it.isMinimumSizeSet) it.minimumSize else null },
            write = { component, value ->
                component.minimumSize = value
                component.revalidate()
            },
        )

    /** Maximum size; removal restores the original explicit size or layout-driven sizing. */
    public val maximumSize: ComponentPropertyDescriptor<Component, Dimension?> =
        ComponentPropertyDescriptor(
            name = "maximumSize",
            read = { if (it.isMaximumSizeSet) it.maximumSize else null },
            write = { component, value ->
                component.maximumSize = value
                component.revalidate()
            },
        )

    /**
     * Tool bar separator size. Withdrawing the declaration puts back the size the separator held before it, which
     * is the size its look and feel gave it. A null size is never written: where the separator held none, it keeps
     * the declared size.
     */
    public val separatorSize: ComponentPropertyDescriptor<JToolBar.Separator, Dimension?> =
        ComponentPropertyDescriptor(
            name = "separatorSize",
            targetType = JToolBar.Separator::class.java,
            read = { it.separatorSize },
            write = { separator, value ->
                if (value != null) {
                    separator.separatorSize = value
                    separator.revalidate()
                }
            },
            readBack = { separator, original -> if (original == null) null else separator.separatorSize },
        )

    /**
     * Horizontal position; removal restores the original x coordinate. Every coarser write that covers the axis -
     * a whole location, a whole geometry - names this property.
     */
    public val x: ComponentPropertyDescriptor<Component, Int> =
        ComponentPropertyDescriptor(
            name = "x",
            read = { it.x },
            write = { component, value -> component.setLocation(value, component.y) },
        )

    /** Vertical position, the counterpart of [x]; removal restores the original y coordinate. */
    public val y: ComponentPropertyDescriptor<Component, Int> =
        ComponentPropertyDescriptor(
            name = "y",
            read = { it.y },
            write = { component, value -> component.setLocation(component.x, value) },
        )

    /**
     * Width; removal restores the original width. Every coarser write that covers the axis - a whole size, a whole
     * geometry - names this property.
     */
    public val width: ComponentPropertyDescriptor<Component, Int> =
        ComponentPropertyDescriptor(
            name = "width",
            read = { it.width },
            write = { component, value -> component.setSize(value, component.height) },
        )

    /** Height, the counterpart of [width]; removal restores the original height. */
    public val height: ComponentPropertyDescriptor<Component, Int> =
        ComponentPropertyDescriptor(
            name = "height",
            read = { it.height },
            write = { component, value -> component.setSize(component.width, value) },
        )

    /** Width and height; removal restores the original size. */
    public val size: ComponentPropertyDescriptor<Component, Dimension> =
        ComponentPropertyDescriptor(
            name = "size",
            read = { it.size },
            write = { component, value -> component.size = value },
            alsoOverwrites = listOf(width, height),
        )

    /** Position; removal restores the original location. */
    public val location: ComponentPropertyDescriptor<Component, Point> =
        ComponentPropertyDescriptor(
            name = "location",
            read = { it.location },
            write = { component, value -> component.location = value },
            alsoOverwrites = listOf(x, y),
        )

    /** Position and size; removal restores the original bounds. */
    public val bounds: ComponentPropertyDescriptor<Component, Rectangle> =
        ComponentPropertyDescriptor(
            name = "bounds",
            read = { it.bounds },
            write = { component, value -> component.bounds = value },
            alsoOverwrites = listOf(x, y, width, height, size, location),
        )

    /** The horizontal alignment the layout manager derives, or centered when it derives none. */
    private val JComponent.layoutAlignmentX: Float
        get() = (layout as? LayoutManager2)?.getLayoutAlignmentX(this) ?: Component.CENTER_ALIGNMENT

    /** The vertical alignment the layout manager derives, or centered when it derives none. */
    private val JComponent.layoutAlignmentY: Float
        get() = (layout as? LayoutManager2)?.getLayoutAlignmentY(this) ?: Component.CENTER_ALIGNMENT
}

private fun JComponent.followsContentFill(): Boolean =
    this is AbstractButton && this !is JMenuItem && isOpaque == isContentAreaFilled
