// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.menu

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.hierarchyListener
import org.jetbrains.compose.swing.style.visible
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.awt.event.HierarchyEvent
import javax.swing.JPopupMenu
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Behavioral tests for how a [PopupMenu] declared open waits for its anchor to be on screen: what opens
 * once it shows, what never opens, and the hierarchy listener the wait holds on the anchor.
 */
class PopupMenuShowingTest {
    @Test
    fun aMenuDeclaredOpenAgainstAnAnchorNotShowingOpensOnceItShows() = runComposeSwingTest {
        var captured: JPopupMenu? = null
        var shown by mutableStateOf(false)
        setWindowContent(WINDOW_TITLE) {
            val anchor = rememberPopupAnchor()
            Label("target", modifier = SwingModifier.popupAnchor(anchor), style = { visible(shown) })
            PopupMenu(
                anchor,
                expanded = true,
                display = { popup, _, _, _ -> captured = popup },
                onDismiss = {},
            ) {
                MenuItem("Cut", onClick = { })
            }
        }
        assertNull(captured, "no menu opens against an anchor that is not on screen")

        val target = onWindowWithTitle(WINDOW_TITLE).onNodeWithText("target")
        target.assertLibraryListeners(1, "the menu waits with one listener")

        shown = true
        awaitIdle()

        assertTrue(captured != null, "the menu must open once its anchor is on screen")
        target.assertLibraryListeners(0, "an open menu no longer listens for showing")
    }

    @Test
    fun aShowingChangeReenteredDuringTheOneThatOpenedTheMenuOpensItOnce() = runComposeSwingTest {
        var openings = 0
        var reshown = false
        var expanded by mutableStateOf(false)
        var shown by mutableStateOf(false)
        setWindowContent(WINDOW_TITLE) {
            val anchor = rememberPopupAnchor()
            Label(
                "target",
                // Declared before the menu starts waiting, so it is dispatched ahead of the menu's own listener.
                modifier =
                    SwingModifier.popupAnchor(anchor).hierarchyListener { event ->
                        val label = event.component
                        val showingChanged = event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L
                        if (!reshown && showingChanged && label.isShowing) {
                            reshown = true
                            label.isVisible = false
                            label.isVisible = true
                        }
                    },
                style = { visible(shown) },
            )
            PopupMenu(
                anchor,
                expanded = expanded,
                display = { _, _, _, _ -> openings++ },
                onDismiss = {},
            ) {
                MenuItem("Cut", onClick = { })
            }
        }
        expanded = true
        awaitIdle()

        shown = true
        awaitIdle()

        assertTrue(reshown, "the showing change must have been re-entered while the menu opened")
        assertEquals(1, openings, "one open declaration presents one popup")
    }

    @Test
    fun removingOnlyThePopupAnchorModifierEndsAndRestartsTheWaitForShowing() = runComposeSwingTest {
        var openings = 0
        var anchored by mutableStateOf(true)
        var shown by mutableStateOf(false)
        setWindowContent(WINDOW_TITLE) {
            val anchor = rememberPopupAnchor()
            Label(
                "target",
                modifier = if (anchored) SwingModifier.popupAnchor(anchor) else SwingModifier,
                style = { visible(shown) },
            )
            PopupMenu(anchor, expanded = true, display = { _, _, _, _ -> openings++ }, onDismiss = {}) {
                MenuItem("Cut", onClick = { })
            }
        }
        val target = onWindowWithTitle(WINDOW_TITLE).onNodeWithText("target")
        target.assertLibraryListeners(1, "the menu waits for its anchor")

        anchored = false
        awaitIdle()
        target.assertLibraryListeners(0, "the modifier leaving the chain ends the wait")

        anchored = true
        awaitIdle()
        target.assertLibraryListeners(1, "declaring it again restarts the wait")
        assertEquals(0, openings, "the restarted wait has not opened the menu")

        shown = true
        awaitIdle()
        assertEquals(1, openings, "the restarted wait opens the menu once the anchor shows")
    }

    @Test
    fun aMenuWaitingOnAnAnchorDoesNotOpenWhileAnotherMenuIsReleasedByTheAnchorLeaving() = runComposeSwingTest {
        var firstOpenings = 0
        var secondOpenings = 0
        var anchorComponent: Component? = null
        var anchored by mutableStateOf(true)
        var shown by mutableStateOf(true)
        var secondExpanded by mutableStateOf(false)
        setWindowContent(WINDOW_TITLE) {
            val anchor = rememberPopupAnchor()
            Label(
                "target",
                modifier = if (anchored) SwingModifier.popupAnchor(anchor) else SwingModifier,
                style = { visible(shown) },
            )
            PopupMenu(
                anchor,
                expanded = true,
                display = { _, invoker, _, _ ->
                    anchorComponent = invoker
                    firstOpenings++
                },
                onDismiss = {},
            ) {
                // Releasing this menu's content is what puts the anchor on screen again.
                DisposableEffect(Unit) { onDispose { anchorComponent?.isVisible = true } }
                MenuItem("Cut", onClick = { })
            }
            PopupMenu(
                anchor,
                expanded = secondExpanded,
                display = { _, _, _, _ -> secondOpenings++ },
                onDismiss = {},
            ) {
                MenuItem("Copy", onClick = { })
            }
        }
        assertEquals(1, firstOpenings, "the first menu opens against the showing anchor")

        shown = false
        awaitIdle()
        secondExpanded = true
        awaitIdle()
        assertEquals(0, secondOpenings, "the second menu waits for the hidden anchor")

        anchored = false
        awaitIdle()

        assertEquals(0, secondOpenings, "a menu released by the unbind must not open while another is released")
    }

    @Test
    fun aMenuClosedMeanwhileDoesNotOpenWhenTheAnchorShows() = runComposeSwingTest {
        var captured: JPopupMenu? = null
        var shown by mutableStateOf(false)
        var expanded by mutableStateOf(true)
        setWindowContent(WINDOW_TITLE) {
            val anchor = rememberPopupAnchor()
            Label("target", modifier = SwingModifier.popupAnchor(anchor), style = { visible(shown) })
            PopupMenu(
                anchor,
                expanded = expanded,
                display = { popup, _, _, _ -> captured = popup },
                onDismiss = {},
            ) {
                MenuItem("Cut", onClick = { })
            }
        }
        expanded = false
        awaitIdle()

        shown = true
        awaitIdle()

        assertNull(captured, "a declaration closed while waiting must not open when the anchor shows")
    }

    @Test
    fun menusWaitingOnOneAnchorOpenInDeclarationOrderWhateverOrderTheyBeganWaiting() = runComposeSwingTest {
        val opened = mutableListOf<String>()
        var shown by mutableStateOf(false)
        var firstExpanded by mutableStateOf(false)
        var secondExpanded by mutableStateOf(false)
        setWindowContent(WINDOW_TITLE) {
            val anchor = rememberPopupAnchor()
            Label("target", modifier = SwingModifier.popupAnchor(anchor), style = { visible(shown) })
            PopupMenu(anchor, firstExpanded, display = { _, _, _, _ -> opened += "first" }, onDismiss = {}) {
                MenuItem("Cut", onClick = { })
            }
            PopupMenu(anchor, secondExpanded, display = { _, _, _, _ -> opened += "second" }, onDismiss = {}) {
                MenuItem("Copy", onClick = { })
            }
        }
        secondExpanded = true
        awaitIdle()
        firstExpanded = true
        awaitIdle()
        val target = onWindowWithTitle(WINDOW_TITLE).onNodeWithText("target")
        target.assertLibraryListeners(1, "both menus share one listener")

        shown = true
        awaitIdle()

        assertEquals(listOf("first", "second"), opened, "the menus open in the order they were declared")
    }

    @Test
    fun theAnchorHoldsALibraryHierarchyListenerOnlyWhileAMenuWaitsToShow() = runComposeSwingTest {
        var expanded by mutableStateOf(false)
        var present by mutableStateOf(true)
        var declared: PopupAnchor? = null
        setContent {
            val anchor = rememberPopupAnchor()
            declared = anchor
            if (present) {
                Label("target", modifier = SwingModifier.popupAnchor(anchor))
            }
            PopupMenu(anchor, expanded = expanded, display = { _, _, _, _ -> }, onDismiss = {}) {
                MenuItem("Cut", onClick = { })
            }
        }
        // The anchor names the label for as long as it is bound, and the label is gone by the last step.
        val label = declared?.component ?: error("the anchor is bound to the label")
        assertEquals(0, label.libraryHierarchyListeners().size, "a closed menu listens for nothing")

        expanded = true
        awaitIdle()
        assertEquals(1, label.libraryHierarchyListeners().size, "a menu declared open waits for the anchor to show")

        expanded = false
        awaitIdle()
        assertEquals(0, label.libraryHierarchyListeners().size, "closing the declaration ends the wait")

        expanded = true
        awaitIdle()
        present = false
        awaitIdle()
        assertEquals(0, label.libraryHierarchyListeners().size, "the anchor leaving the composition ends it too")
    }
}

private fun SwingNodeInteraction<Component>.assertLibraryListeners(
    expected: Int,
    message: String,
) {
    assertProperty(expected, message) { libraryHierarchyListeners().size }
}

private const val WINDOW_TITLE = "popup-menu-showing-test"
