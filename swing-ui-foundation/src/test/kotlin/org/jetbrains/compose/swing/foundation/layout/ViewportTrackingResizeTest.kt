// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Container
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JEditorPane
import javax.swing.JScrollPane
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a pane over a view that declares `tracksViewportWidth()` settles on when its width changes. */
class ViewportTrackingResizeTest {
    @Test
    fun `a pane laid out at one width and resized narrower settles with the view as tall as its content`() =
        runComposeSwingTest {
            setContent { BorderedTrackingPane() }
            val outer = paneNode().fetch().parent as Container
            outer.setSize(WIDE_PANE, TALL)
            outer.validate()

            outer.setSize(NARROW_PANE, TALL)
            outer.validate()
            awaitIdle()

            val view = onNodeWithTag("view").fetch<ConstrainedPanel>()
            onNodeWithTag("editor")
                .assertIsOfType<JEditorPane>()
                .assertProperty(view.height, "the view is as tall as its content at the new width") {
                    preferredSize.height
                }.assertProperty(view.width, "the content is as wide as the view") { width }
        }

    @Test
    fun `a height query at a narrower width schedules no layout of the view at that width`() =
        runComposeSwingTest {
            setContent { PopupScene(Caller.DocumentationPopup, LONG_PAGE) }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)
            // The resize events of that layout are posted, not delivered: let them go before listening.
            awaitIdle()
            val view = onNodeWithTag("view").fetch<ConstrainedPanel>()
            val before = view.bounds
            val widths = mutableListOf<Int>()
            view.addComponentListener(
                object : ComponentAdapter() {
                    override fun componentResized(event: ComponentEvent) {
                        widths += view.width
                    }
                },
            )

            popup.askAt(NARROW_PANE)
            awaitIdle()

            assertEquals(emptyList(), widths, "the view was never laid out at the asked width")
            assertEquals(before, view.bounds, "the view keeps its granted bounds")
        }
}

/** A pane that a plain Swing `BorderLayout` sizes, so that only a Swing resize changes its width. */
@Composable
private fun BorderedTrackingPane() {
    Panel(PanelLayout.Border()) {
        ScrollPane(
            modifier = SwingModifier.center().testTag("pane"),
            horizontalScrollbar = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
        ) {
            Viewport { CallerView(Caller.PlainTooltip, LONG_PAGE, SwingModifier.tracksViewportWidth()) }
        }
    }
}

private const val TALL = 3000
