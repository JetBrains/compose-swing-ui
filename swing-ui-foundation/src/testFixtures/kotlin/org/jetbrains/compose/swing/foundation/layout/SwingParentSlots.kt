// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.screenshot.captureToImage
import org.jetbrains.compose.swing.withRecordedRepaints
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.LayoutManager
import java.awt.LayoutManager2
import javax.swing.BoxLayout
import javax.swing.JComponent

internal const val SLOT_HEIGHT = 600

/** A Swing layout manager slot that supplies its content with a placement scope at the given width. */
typealias Slot = @Composable (Int, @Composable HostedScope.() -> Unit) -> Unit

/**
 * The slots of Swing layout managers a container is shown in: the [WidthSettingSlots] and the [widthTakingSlots] at
 * each of [viewportHeights].
 */
fun swingParentSlots(viewportHeights: List<Int>): Map<String, Slot> =
    WidthSettingSlots + widthTakingSlots(viewportHeights)

/**
 * The slots whose parent sets the width of the container it holds, whatever width the container prefers:
 * `BorderLayout` north and south, `BoxLayout` along the Y axis and a `GridBagLayout` cell filling its width.
 */
internal val WidthSettingSlots: Map<String, Slot> =
    mapOf(
        "BorderLayout NORTH" to borderLayoutSlot(BorderLayout.NORTH),
        "BorderLayout SOUTH" to borderLayoutSlot(BorderLayout.SOUTH),
        "BoxLayout Y_AXIS" to boxLayoutSlot(BoxLayout.Y_AXIS),
        "GridBagLayout fill HORIZONTAL" to { width, subject ->
            Panel(PanelLayout.Border(), style = { preferredSize(width, SLOT_HEIGHT) }) {
                Panel(PanelLayout.GridBag, modifier = SwingModifier.north()) {
                    HostedScope.GridBagPlacement(this).subject()
                }
            }
        },
    )

internal fun borderLayoutSlot(region: String): Slot =
    { width, subject ->
        Panel(PanelLayout.Border(), style = { preferredSize(width, SLOT_HEIGHT) }) {
            HostedScope.RawBorder(region).subject()
        }
    }

internal fun boxLayoutSlot(axis: Int): Slot =
    { width, subject ->
        Panel(PanelLayout.Border(), style = { preferredSize(width, SLOT_HEIGHT) }) {
            Panel(PanelLayout.Box(axis), modifier = SwingModifier.north()) { HostedScope.NoPlacement.subject() }
        }
    }

/**
 * The slots whose parent takes the width of the container it holds from the width the container prefers: a
 * `JScrollPane` viewport at each of [viewportHeights], where the container prefers more than the viewport's width, and
 * `FlowLayout`.
 */
internal fun widthTakingSlots(viewportHeights: List<Int>): Map<String, Slot> =
    buildMap {
        for (height in viewportHeights) {
            this["JScrollPane $height high"] = { width, subject ->
                ScrollPane(style = { preferredSize(width, height) }) {
                    Viewport { HostedScope.NoPlacement.subject() }
                }
            }
        }
        this["FlowLayout"] = { width, subject ->
            Panel(PanelLayout.Border(), style = { preferredSize(width, SLOT_HEIGHT) }) {
                Panel(PanelLayout.Flow(), modifier = SwingModifier.north()) { HostedScope.NoPlacement.subject() }
            }
        }
    }

/**
 * Paints the tree, as a window's next frame would, and runs the validation that paint requests over [subject], until a
 * paint requests none: the number of validations it took.
 */
public suspend fun ComposeSwingTest.cyclesUntilStable(subject: JComponent): Int {
    var cycles = 0
    val validationLimit = 8
    repeat(validationLimit) {
        val layoutRequested =
            withRecordedRepaints { recorder ->
                captureToImage()
                recorder.relayouts.any {
                    it === subject || it.isAncestorOf(subject) || subject.isAncestorOf(it)
                }
            }
        if (!layoutRequested) return cycles
        awaitIdle()
        cycles++
    }
    error("${subject.javaClass.simpleName} never settles within $validationLimit validations ($cycles attempted)")
}

/**
 * A stock Swing parent whose size preferences and child placement are supplied by the scenario. The defaults of
 * [LayoutManager2] match those a plain [java.awt.LayoutManager] gets from its container.
 */
open class SwingParentLayout(
    private val preferred: (Container) -> Dimension,
    private val minimum: (Container) -> Dimension = preferred,
    private val place: (Container) -> Unit,
) : LayoutManager2 {
    /** Number of parent layouts. */
    var layouts: Int = 0

    override fun preferredLayoutSize(parent: Container): Dimension = preferred(parent)

    override fun minimumLayoutSize(parent: Container): Dimension = minimum(parent)

    override fun layoutContainer(parent: Container) {
        layouts++
        place(parent)
    }

    override fun maximumLayoutSize(target: Container): Dimension =
        Dimension(Short.MAX_VALUE.toInt(), Short.MAX_VALUE.toInt())

    override fun getLayoutAlignmentX(target: Container): Float = Component.CENTER_ALIGNMENT

    override fun getLayoutAlignmentY(target: Container): Float = Component.CENTER_ALIGNMENT

    override fun invalidateLayout(target: Container): Unit = Unit

    override fun addLayoutComponent(
        comp: Component,
        constraints: Any?,
    ): Unit = Unit

    override fun addLayoutComponent(
        name: String?,
        comp: Component,
    ): Unit = Unit

    override fun removeLayoutComponent(comp: Component): Unit = Unit
}
