// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.onAncestors
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.withRecordedRepaints
import java.awt.Component
import java.awt.Dimension
import javax.swing.JPanel
import javax.swing.JScrollPane
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Content the composition moves from one parent to another - a `movableContentOf` invoked under another
 * host - keeps the components it was realized as and is held by the host it is under now, under the
 * placement it declares there.
 *
 * A host either adds its children to its own index space or holds each of them in a region of its own,
 * and the two are what a move can be between, in either direction. The declaration that decides it is
 * the one the content's modifier chain makes at the host it has moved to, so a pane's region is filled
 * by the content that names it there and released by the content that has gone elsewhere.
 *
 * A relocation is not a reorder, and the churn the applier reports is the only thing that says so: the
 * content is released by the host it leaves on one pass and given its place at the host it moved to on
 * the next, which is what lets the pass in between see a region nobody fills. A move routed through the
 * reorder path would leave the content holding the region it declared at its old host - a header never
 * released, a tab never vacated - and the tree the happy case ends on would look the same.
 */
class MovableContentPlacementTest : TracedTest() {
    @Test
    fun contentMovedOutOfARegionIsHeldByTheHostThatAddsItByIndex() = runComposeSwingTest {
        var inPane by mutableStateOf(true)
        setContent {
            val content = remember { movableContentOf<SwingModifier> { modifier -> Label("body", modifier) } }
            Panel {
                ScrollPane(modifier = SwingModifier.testTag("pane")) {
                    if (inPane) content(SwingModifier.rowHeader())
                }
                Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag("panel")) {
                    if (!inPane) content(SwingModifier)
                }
            }
        }

        val label = onNodeWithText("body").fetch()
        val pane = onNodeWithTag("pane").fetch<JScrollPane>()
        assertSame(label, pane.rowHeader?.view, "the content fills the region it names while it is composed there")
        tracer.clear()

        inPane = false
        awaitIdle()

        val panel = onNodeWithTag("panel").fetch<JPanel>()
        assertSame(label, onNodeWithText("body").fetch(), "the move keeps the component the content was realized as")
        assertEquals(listOf<Component>(label), panel.components.toList(), "the host it moved to holds it by index")
        assertNull(pane.rowHeader?.view, "the region it left holds nothing")

        val passes = tracer.passes()
        assertTrue(
            passes.none { "move" in it },
            "a relocation is not a reorder: the content leaves its old host outright: ${tracer.sections}",
        )
        assertEquals(
            2,
            passes.size,
            "the content should be released by the host it leaves on one pass and placed at the host it " +
                "moved to on the next: ${tracer.sections}",
        )
        assertEquals(
            listOf("remove"),
            passes.first(),
            "the first pass should only release the region the content gave up: ${tracer.sections}",
        )
        assertTrue(
            "attach" in passes.last(),
            "the pass that follows should give the content its place at the host it moved to: ${tracer.sections}",
        )
    }

    @Test
    fun contentMovedIntoARegionFillsIt() = runComposeSwingTest {
        var inPane by mutableStateOf(false)
        setContent {
            val content = remember { movableContentOf<SwingModifier> { modifier -> Label("body", modifier) } }
            Panel {
                ScrollPane(modifier = SwingModifier.testTag("pane")) {
                    if (inPane) content(SwingModifier.rowHeader())
                }
                Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag("panel")) {
                    if (!inPane) content(SwingModifier)
                }
            }
        }

        val label = onNodeWithText("body").fetch()
        val panel = onNodeWithTag("panel").fetch<JPanel>()
        assertEquals(listOf<Component>(label), panel.components.toList(), "the content starts as an indexed child")

        inPane = true
        awaitIdle()

        val pane = onNodeWithTag("pane").fetch<JScrollPane>()
        assertSame(label, onNodeWithText("body").fetch(), "the move keeps the component the content was realized as")
        assertSame(label, pane.rowHeader?.view, "the region it names at the host it moved to holds it")
        assertEquals(emptyList<Component>(), panel.components.toList(), "the host it left holds nothing")
    }

    @Test
    fun contentMovedToAnotherPaneFillsTheRegionItNamesThere() = runComposeSwingTest {
        var inSecond by mutableStateOf(false)
        setContent {
            val content = remember { movableContentOf<SwingModifier> { modifier -> Label("body", modifier) } }
            Panel {
                ScrollPane(modifier = SwingModifier.testTag("first")) {
                    Viewport { if (!inSecond) content(SwingModifier) }
                }
                ScrollPane(modifier = SwingModifier.testTag("second")) {
                    if (inSecond) content(SwingModifier.rowHeader())
                }
            }
        }

        val label = onNodeWithText("body").fetch()
        val first = onNodeWithTag("first").fetch<JScrollPane>()
        val second = onNodeWithTag("second").fetch<JScrollPane>()
        assertSame(label, first.viewport.view, "the content fills the region it names at the pane it starts in")

        inSecond = true
        awaitIdle()

        assertNull(first.viewport.view, "the region it left holds nothing")
        assertSame(label, second.rowHeader?.view, "the region it names at the pane it moved to holds it")
        assertNull(second.viewport.view, "and no other region of that pane holds it")
    }

    @Test
    fun contentMovedBetweenViewportsIsScrolledAsThePaneItIsInDeclares() = runComposeSwingTest {
        var inSecond by mutableStateOf(false)
        var refilled by mutableStateOf(false)
        var blockIncrement by mutableStateOf<Int?>(null)
        setContent {
            val content = remember { movableContentOf<SwingModifier> { modifier -> Label("body", modifier) } }
            Panel {
                ScrollPane(modifier = SwingModifier.testTag("first")) {
                    Viewport(unitIncrement = 7) {
                        if (!inSecond) content(SwingModifier)
                        if (refilled) Label("other")
                    }
                }
                ScrollPane(modifier = SwingModifier.testTag("second")) {
                    Viewport(unitIncrement = 19, blockIncrement = blockIncrement) {
                        if (inSecond) content(SwingModifier)
                    }
                }
            }
        }

        // The pane currently hosting the moved content, found through the AWT tree rather than through
        // either testTag: a reparenting bug that left it under the wrong pane would still leave this
        // assertion looking at the pane the content actually scrolls through.
        fun paneHosting(): JScrollPane = onNodeWithText("body")
            .onAncestors()
            .filter(SwingMatcher.isOfType<JScrollPane>())
            .onFirst()
            .fetch<JScrollPane>()

        val label = onNodeWithText("body").fetch()
        val first = onNodeWithTag("first").fetch<JScrollPane>()
        val second = onNodeWithTag("second").fetch<JScrollPane>()
        assertEquals(7, paneHosting().verticalScrollBar.getUnitIncrement(1), "starts out in the first pane")

        inSecond = true
        awaitIdle()
        assertSame(label, second.viewport.view, "the pane it moved to shows it as the viewport's own view")
        assertEquals(
            19,
            paneHosting().verticalScrollBar.getUnitIncrement(1),
            "the moved content scrolls by the increment the pane it is in now declares",
        )

        // The pane it left goes on to show content of its own, which is what fills its viewport from now on.
        refilled = true
        awaitIdle()
        assertSame(onNodeWithText("other").fetch(), first.viewport.view, "the pane it left shows its own content")

        blockIncrement = 71
        awaitIdle()

        assertEquals(
            71,
            paneHosting().verticalScrollBar.getBlockIncrement(1),
            "an increment declared after the move reaches the pane the content is now in",
        )
        assertSame(label, onNodeWithText("body").fetch(), "the move keeps the component the content was realized as")
    }

    @Test
    fun contentMovedToAHostThatPlacesItAtTheSameBoundsIsPaintedThere() = runComposeSwingTest {
        val hostPreferredSize = Dimension(120, 40)
        var inFirst by mutableStateOf(true)
        setContent {
            val content = remember { movableContentOf { Label("body") } }
            Panel {
                Panel(
                    PanelLayout.Flow(),
                    SwingModifier.testTag("first").property(ComponentProperties.preferredSize, hostPreferredSize),
                ) {
                    if (inFirst) content()
                }
                Panel(
                    PanelLayout.Flow(),
                    SwingModifier.testTag("second").property(ComponentProperties.preferredSize, hostPreferredSize),
                ) {
                    if (!inFirst) content()
                }
            }
        }

        val label = onNodeWithText("body").fetch()
        val second = onNodeWithTag("second").fetch<JPanel>()
        val boundsInFirst = label.bounds
        withRecordedRepaints { recorded ->
            inFirst = false
            awaitIdle()

            assertSame(second, label.parent, "the content moves to the second host")
            assertEquals(boundsInFirst, label.bounds, "the second host places the content where the first one did")
            // No relayout repaints a component whose bounds stay the same.
            assertEquals(
                listOf(boundsInFirst),
                recorded.dirtyRegionsOf(second),
                "the host the content arrives at repaints the area the content covers there, and no more",
            )
        }
    }
}
