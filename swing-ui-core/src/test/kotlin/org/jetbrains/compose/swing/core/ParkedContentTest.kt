// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.core

import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.ReusableContentHost
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.ComboBox
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.components.selection.firstLabelText
import org.jetbrains.compose.swing.components.selection.renderCell
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.interaction.onChild
import org.jetbrains.compose.swing.test.interaction.onChildren
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.DefaultComboBoxModel
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JScrollPane
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Content the composition parks - an inactive [ReusableContentHost], or a [ReusableContent] whose key
 * changes - leaves the Swing tree: its component is detached from its parent, so nothing paints it and
 * it takes no space in its parent's layout. A parked component is never driven again; reactivation
 * builds a fresh component from the node's own factory and drives it exactly as any freshly composed
 * node is driven, wholly apart from the parked one.
 *
 * Content [androidx.compose.runtime.movableContentOf] relocates, rather than parks, keeps the component
 * it was realized as - see [contentMovedToAnotherHostIsShownThere].
 *
 * A parked component is unaddressable by test tag: it is detached from the tree a tag lookup walks. So
 * every component here is fetched while the composition still drives it, and the tag is fetched again
 * once the composition drives a component there again.
 *
 * How a parked component leaves is load-bearing: the node detaches itself as it deactivates, and the
 * holder stays where the composition put it. Parking routed through the applier's own remove would shift
 * every later sibling's composition index under the applier - see
 * [aSiblingArrivingAfterAChildWasParkedIsPlacedAmongTheChildrenReallyThere], which is what would break -
 * while the detached component that case reads would look exactly the same.
 */
class ParkedContentTest : TracedTest() {
    @Test
    fun parkingDetachesTheComponentAndReactivatingBuildsAFreshOne() = runComposeSwingTest {
        var active by mutableStateOf(true)
        setContent {
            Panel(PanelLayout.Box()) {
                Label(text = "anchor")
                ReusableContentHost(active = active) {
                    Label(text = "body", modifier = SwingModifier.testTag(BODY))
                }
            }
        }

        val body = onNodeWithTag(BODY).fetch<JLabel>()
        assertTrue(body.isVisible, "A component the composition drives is shown.")
        tracer.clear()

        active = false
        awaitIdle()

        onNodeWithTag(BODY).assertDoesNotExist()
        assertNull(body.parent, "A parked component is detached from the tree.")
        assertEquals(
            emptyList(),
            tracer.passes().flatten(),
            "parking is the node's own doing, so no pass takes a child out of a container; a parked " +
                "child dropped through the applier would shift every later sibling's index: ${tracer.sections}",
        )
        tracer.clear()

        active = true
        awaitIdle()

        val churn = tracer.passes().flatten()
        assertEquals(
            1,
            churn.count { it == "insert" },
            "reactivation builds exactly one fresh child: ${tracer.sections}",
        )
        assertEquals(
            1,
            churn.count { it == "attach" },
            "and gives that child its place exactly once: ${tracer.sections}",
        )

        val reactivated = onNodeWithTag(BODY).fetch<JLabel>()
        assertNotSame(body, reactivated, "reactivation builds a fresh component rather than reusing the parked one")
        assertTrue(reactivated.isVisible, "The fresh component is shown, as any freshly composed one is.")
        assertNull(body.parent, "The parked component stays detached; it is never driven again.")
    }

    @Test
    fun aReactivatedNodeShowsWhatItsFreshFactoryBuilds() = runComposeSwingTest {
        var active by mutableStateOf(true)
        var declaredName by mutableStateOf("initial")
        val nameWrites = mutableListOf<Pair<String?, Boolean>>()
        val nameDescriptor =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "name",
                read = { it.name },
                write = { label, value ->
                    label.name = value
                    nameWrites.add(label.name to (label.parent != null))
                },
            )
        setContent {
            Panel(PanelLayout.Box()) {
                Label(text = "anchor")
                ReusableContentHost(active = active) {
                    SwingNode(
                        factory = {
                            JLabel("body").apply {
                                isVisible = false
                                name = "original"
                            }
                        },
                        modifier = SwingModifier.testTag(BODY).property(nameDescriptor, declaredName),
                    )
                }
            }
        }

        onNodeWithTag(BODY).assertProperty(
            false,
            "The component the factory built is hidden and no chain declares otherwise.",
        ) { isVisible }

        nameWrites.clear()
        declaredName = "updated"
        awaitIdle()
        assertEquals(
            listOf<Pair<String?, Boolean>>("updated" to true),
            nameWrites,
            "The active label receives one write while parented.",
        )

        nameWrites.clear()
        active = false
        awaitIdle()
        assertEquals(
            listOf<Pair<String?, Boolean>>("original" to false),
            nameWrites,
            "Parking restores the original name after detaching.",
        )

        active = true
        awaitIdle()

        onNodeWithTag(BODY).assertProperty(
            false,
            "Reactivation builds a fresh component from the same factory, which hides it the same way.",
        ) { isVisible }
    }

    @Test
    fun aKeyChangeBuildsAFreshComponentThatIsShown() = runComposeSwingTest {
        var reuseKey by mutableStateOf(0)
        setContent {
            Panel(PanelLayout.Box()) {
                Label(text = "anchor")
                ReusableContent(reuseKey) {
                    Label(text = "body $reuseKey", modifier = SwingModifier.testTag(BODY))
                }
            }
        }

        val body = onNodeWithTag(BODY).fetch<JLabel>()

        reuseKey = 1
        awaitIdle()

        val replacement = onNodeWithTag(BODY).fetch<JLabel>()
        assertNotSame(body, replacement, "a key change builds a fresh component rather than reusing the old one")
        assertTrue(replacement.isVisible, "the fresh component built for the new key is shown")
    }

    @Test
    fun aKeyChangeWhileParkedIsShownByTheFreshComponentOnceReactivated() = runComposeSwingTest {
        var active by mutableStateOf(true)
        var reuseKey by mutableStateOf(0)
        setContent {
            Panel(PanelLayout.Box()) {
                Label(text = "anchor")
                ReusableContentHost(active = active) {
                    ReusableContent(reuseKey) {
                        Label(text = "body $reuseKey", modifier = SwingModifier.testTag(BODY))
                    }
                }
            }
        }

        val body = onNodeWithTag(BODY).fetch<JLabel>()

        active = false
        awaitIdle()
        onNodeWithTag(BODY).assertDoesNotExist()

        reuseKey = 1
        active = true
        awaitIdle()

        val reactivated = onNodeWithTag(BODY).fetch<JLabel>()
        assertNotSame(body, reactivated, "reactivation builds a fresh component for the key the composition holds")
        assertTrue(reactivated.isVisible, "the fresh component is shown once the composition drives it again")
    }

    @Test
    fun contentMovedToAnotherHostIsShownThere() = runComposeSwingTest {
        var inFirst by mutableStateOf(true)
        setContent {
            val content = remember { movableContentOf { Label(text = "body", modifier = SwingModifier.testTag(BODY)) } }
            Panel(PanelLayout.Box()) {
                Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(FIRST)) {
                    if (inFirst) content()
                }
                Panel(PanelLayout.Flow(), modifier = SwingModifier.testTag(SECOND)) {
                    if (!inFirst) content()
                }
            }
        }

        val body = onNodeWithTag(BODY).fetch<JLabel>()

        inFirst = false
        awaitIdle()

        val second = onNodeWithTag(SECOND).fetch<Component>()
        assertSame(
            body,
            onNodeWithTag(BODY).fetch<JLabel>(),
            "The move keeps the component the content was realized as.",
        )
        assertSame(second, body.parent, "The moved component is held by the host it arrived at.")
        assertTrue(body.isVisible, "Content the composition drives at its new host is shown there.")
    }

    @Test
    fun aReactivatedIndexedHostShowsExactlyWhatTheCompositionDeclares() = runComposeSwingTest {
        var active by mutableStateOf(true)
        setContent {
            Panel(PanelLayout.Box(), modifier = SwingModifier.testTag(HOST)) {
                Label(text = "anchor")
                ReusableContentHost(active = active) {
                    Label(text = "parked")
                }
                if (!active) {
                    Label(text = "placeholder")
                }
            }
        }

        active = false
        awaitIdle()
        active = true
        awaitIdle()

        onNodeWithTag(HOST).assertIsOfType<JComponent>().assertProperty(
            listOf("anchor", "parked"),
            "an indexed host shows exactly what the composition declares once parked content reactivates",
        ) { components.filterIsInstance<JLabel>().map { it.text } }
    }

    @Test
    fun aReactivatedScrollPaneViewportShowsWhatTheCompositionDeclaresThere() = runComposeSwingTest {
        var active by mutableStateOf(true)
        var body by mutableStateOf("first")
        setContent {
            ScrollPane {
                Viewport {
                    ReusableContentHost(active = active) { Label(text = body) }
                    if (!active) Label(text = "placeholder")
                }
            }
        }

        onNodeOfType<JScrollPane>().assertProperty("first", "the driven child fills the region") {
            assertIs<JLabel>(viewport.view).text
        }

        active = false
        awaitIdle()

        body = "revived"
        active = true
        awaitIdle()

        onNodeOfType<JScrollPane>().assertProperty(
            "revived",
            "the viewport holds the fresh component reactivation built, carrying the current declaration",
        ) { assertIs<JLabel>(viewport.view).text }
    }

    @Test
    fun aSiblingArrivingAfterAChildWasParkedIsPlacedAmongTheChildrenReallyThere() = runComposeSwingTest {
        var parked by mutableStateOf(false)
        var extra by mutableStateOf(false)
        setContent {
            Panel(PanelLayout.Box(), modifier = SwingModifier.testTag(HOST)) {
                ReusableContentHost(active = !parked) { Label(BODY) }
                if (extra) Label(FIRST)
            }
        }

        // Parking detaches the component but leaves the holder standing where the composition put it, so
        // the sibling composed after it is at index 1 with only index 0 to take in the container.
        parked = true
        awaitIdle()

        extra = true
        awaitIdle()

        onNodeWithTag(HOST).onChildren().assertCountEquals(1)
        onNodeWithTag(HOST).onChild().assertIsOfType<JLabel>().assertTextEquals(FIRST)
    }

    @Test
    fun aRelocatedRegionChildFillsTheRegionAParkedSiblingGaveUp() = runComposeSwingTest {
        // A Slots host (a ScrollPane's row header) holding a parked sibling that named the same region: the
        // parked holder's declared region survives deactivation while its installed one does not (see
        // SwingNodeHolder.onDeactivate), so a permanent mismatch must not be read as one to restore.
        var parked by mutableStateOf(false)
        var inTarget by mutableStateOf(false)
        setContent {
            val moved = remember { movableContentOf<SwingModifier> { modifier -> Label("moved", modifier) } }
            Panel {
                ScrollPane(modifier = SwingModifier.testTag(TARGET)) {
                    ReusableContentHost(active = !parked) { Label("parked", SwingModifier.rowHeader()) }
                    if (inTarget) moved(SwingModifier.rowHeader())
                }
                ScrollPane {
                    if (!inTarget) moved(SwingModifier.rowHeader())
                }
            }
        }

        val target = onNodeWithTag(TARGET).fetch<JScrollPane>()
        assertSame(
            onNodeWithText("parked").fetch(),
            target.rowHeader?.view,
            "the driven child fills the region",
        )

        parked = true
        inTarget = true
        awaitIdle()
        // The one-child-per-region refusal, if the parked holder were wrongly reinstalled, is raised a
        // turn after the pass that filled the region.
        awaitIdle()

        assertSame(
            onNodeWithText("moved").fetch(),
            target.rowHeader?.view,
            "the relocated child fills the region the parked sibling gave up, undisturbed by the parked " +
                "holder's stale mismatch",
        )
    }

    @Test
    fun aParkedTopLevelChildIsNotCountedAgainstACellsOneRootSlot() = runComposeSwingTest {
        // A composable cell mounts its own composition through a single root slot, so its content is held
        // to one top-level child. A parked one gave that slot up as it deactivated and stands in the
        // root's children only until the composition drops it; counting it would refuse a cell that shows
        // exactly one child.
        var parked by mutableStateOf(false)
        val model = DefaultComboBoxModel(arrayOf("Red"))
        setContent {
            ComboBox(model = model) { item ->
                ReusableContentHost(active = !parked) { Label("parked-$item") }
                if (parked) Label(item)
            }
        }

        val combo = onNodeOfType<JComboBox<*>>().fetch<JComboBox<String>>()
        assertEquals(
            "parked-Red",
            combo.renderCell(index = 0).firstLabelText(),
            "the cell shows what the cell composition's active content composes",
        )
        awaitIdle()

        parked = true
        awaitIdle()
        val rerendered = combo.renderCell(index = 0)
        // The refusal, if the parked content still counted against the slot, is raised a turn after the
        // pass that filled it.
        awaitIdle()

        assertEquals(
            "Red",
            rerendered.firstLabelText(),
            "the cell shows the fresh content once the parked one has given the slot up",
        )
    }

    private companion object {
        const val BODY = "body-under-test"
        const val FIRST = "first-host"
        const val SECOND = "second-host"
        const val HOST = "host-under-test"
        const val TARGET = "target-host"
    }
}
