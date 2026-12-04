// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("LayoutKt")

package org.jetbrains.compose.swing.foundation.layout

import org.jetbrains.compose.swing.foundation.canvasTracksViewportWidth
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.ParentRequirementElement
import org.jetbrains.compose.swing.layout.parentProtocolOf
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import javax.swing.JViewport

/**
 * Lays the view out at the viewport's width. A [Layout], [Row], [Column] or [Box] also computes its preferred height
 * at that width.
 *
 * Apply to a [Layout], [Row], [Column], [Box] or [Canvas][org.jetbrains.compose.swing.foundation.Canvas]
 * composed directly under a [JViewport], such as inside `Viewport { }`. Other components and placements are refused.
 *
 * @return this modifier with the declaration added.
 * @see javax.swing.Scrollable.getScrollableTracksViewportWidth
 */
public fun SwingModifier.tracksViewportWidth(): SwingModifier =
    this then ViewportViewRequirement.property(TracksViewportWidthDescriptor, true)

/** Requires the component to be the direct view of a [JViewport]. */
private object ViewportViewRequirement : ParentRequirementElement {
    private val protocol: ParentProtocol<JViewport> = parentProtocolOf<JViewport>("the direct view of a JViewport")

    override val parentProtocol: ParentProtocol<*> get() = protocol
    override val name: String get() = "tracksViewportWidth"
}

private val TracksViewportWidthDescriptor =
    ComponentPropertyDescriptor(
        "tracksViewportWidth",
        ComponentPropertyDescriptor.accessor<ConstrainedPanel, Boolean>(
            read = { it.tracksViewportWidth },
            write = { panel, value -> panel.tracksViewportWidth = value },
        ),
        canvasTracksViewportWidth,
    )
