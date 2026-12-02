// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.test.runComposeSwingTest
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

/** [findNearestAncestor] returns the first node [traverseAncestors] visits. */
class ModifierNodeNearestAncestorTest {
    private val nodes = TraversalNodes()

    @Test
    fun noAncestors() = runComposeSwingTest {
        setContent { Panel(modifier = with(nodes) { SwingModifier.node("node") }) {} }

        assertNull(nodes["node"].findNearestAncestor(SHARED_KEY))
    }

    @Test
    fun nearestAncestorInDifferentLayoutNode_nonContiguousParentLayoutNode() = runComposeSwingTest {
        setContent {
            Panel(modifier = with(nodes) { SwingModifier.node("ancestor") }) {
                Panel { Panel(modifier = with(nodes) { SwingModifier.node("node") }) {} }
            }
        }

        assertSame(nodes["ancestor"], nodes["node"].findNearestAncestor(SHARED_KEY))
    }

    @Test
    fun nearestAncestorWithinCurrentLayoutNode_immediateParent() = runComposeSwingTest {
        setContent { Panel(modifier = with(nodes) { SwingModifier.node("ancestor").node("node") }) {} }

        assertSame(nodes["ancestor"], nodes["node"].findNearestAncestor(SHARED_KEY))
    }

    @Test
    fun nearestAncestorWithinCurrentLayoutNode_nonContiguousAncestor() = runComposeSwingTest {
        setContent {
            Panel(
                modifier =
                    with(nodes) { SwingModifier.node("ancestor").then(SwingModifier.testTag("gap")).node("node") },
            ) {}
        }

        assertSame(nodes["ancestor"], nodes["node"].findNearestAncestor(SHARED_KEY))
    }

    @Test
    fun nearestAncestorInDifferentLayoutNode_immediateParentLayoutNode() = runComposeSwingTest {
        setContent {
            Panel(modifier = with(nodes) { SwingModifier.node("ancestor") }) {
                Panel(modifier = with(nodes) { SwingModifier.node("node") }) {}
            }
        }

        assertSame(nodes["ancestor"], nodes["node"].findNearestAncestor(SHARED_KEY))
    }

    @Test
    fun lookupReturnsClosestMatchAfterRemoval() = runComposeSwingTest {
        var closestLocalPresent by mutableStateOf(true)
        var earlierLocalPresent by mutableStateOf(true)
        var closestParentPresent by mutableStateOf(true)
        setContent {
            with(nodes) {
                Panel(
                    modifier =
                        SwingModifier
                            .node("earlierParent")
                            .node("closestParent", present = closestParentPresent),
                ) {
                    Panel {
                        Panel(
                            modifier =
                                SwingModifier
                                    .node("earlierLocal", present = earlierLocalPresent)
                                    .node("closestLocal", present = closestLocalPresent)
                                    .node("node"),
                        ) {}
                    }
                }
            }
        }

        val caller = nodes["node"]
        val earlierLocal = nodes["earlierLocal"]
        val closestParent = nodes["closestParent"]
        val earlierParent = nodes["earlierParent"]
        assertSame(nodes["closestLocal"], caller.findNearestAncestor(SHARED_KEY))

        closestLocalPresent = false
        awaitIdle()
        assertSame(earlierLocal, caller.findNearestAncestor(SHARED_KEY))

        earlierLocalPresent = false
        awaitIdle()
        assertSame(closestParent, caller.findNearestAncestor(SHARED_KEY))

        closestParentPresent = false
        awaitIdle()
        assertSame(earlierParent, caller.findNearestAncestor(SHARED_KEY))
    }
}
