// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

class TraversableNodeTest {
    private val nodes = TraversalNodes()

    @Test
    fun aLookupThroughVirtualGroupsObservesOnlyValuesReadFromItsMatch() = runComposeSwingTest {
        var present by mutableStateOf(false)
        var moved by mutableStateOf(false)
        setContent {
            val child =
                remember {
                    movableContentOf { Panel(modifier = with(nodes) { SwingModifier.node("reader") }) {} }
                }
            Panel(modifier = with(nodes) { SwingModifier.node("source", present = present) }) {
                if (!moved) VirtualSwingNode { child() }
            }
            Panel(modifier = with(nodes) { SwingModifier.node("destination") }) {
                if (moved) VirtualSwingNode { child() }
            }
        }

        val reader = nodes["reader"]
        val seen = mutableListOf<TraversableNode?>()
        reader.observeReads({ seen += it.findNearestAncestor(SHARED_KEY) }) {
            assertNull(reader.findNearestAncestor(SHARED_KEY))
        }

        present = true
        awaitIdle()
        assertSame(nodes["source"], reader.findNearestAncestor(SHARED_KEY))
        assertEquals(emptyList(), seen)
        val changedLabels = mutableListOf<String>()
        val source = nodes["source"]
        reader.observeReads({ changedLabels += source.label }) {
            assertEquals("source", assertIs<TraversalNode>(reader.findNearestAncestor(SHARED_KEY)).label)
        }

        moved = true
        awaitIdle()
        assertSame(reader, nodes["reader"])
        assertSame(nodes["destination"], reader.findNearestAncestor(SHARED_KEY))
        assertEquals(emptyList(), seen)
        assertEquals(emptyList(), changedLabels)

        source.label = "updated source"
        awaitIdle()
        assertEquals(listOf("updated source"), changedLabels)
    }

    @Test
    fun explicitlyParentedContentStopsAtItsOwnCompositionRoot() = runComposeSwingTest {
        lateinit var context: CompositionContext
        setContent {
            context = rememberCompositionContext()
            Panel(modifier = with(nodes) { SwingModifier.node("host") }) {}
        }
        val host = assertIs<JPanel>(nodes["host"].component)
        val handle =
            host.setContent(parent = context) {
                Panel(modifier = with(nodes) { SwingModifier.node("nested reader") }) {}
            }
        try {
            awaitIdle()
            assertNull(nodes["nested reader"].findNearestAncestor(SHARED_KEY))
        } finally {
            handle.dispose()
        }
    }
}
