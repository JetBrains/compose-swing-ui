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
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** [traverseAncestors] visits the earlier nodes on a component, then each ancestor component's, nearest first. */
class ModifierNodeVisitAncestorsTest {
    private val nodes = TraversalNodes()

    @Test
    fun noAncestors() = runComposeSwingTest {
        setContent { Panel(modifier = with(nodes) { SwingModifier.node("node") }) {} }

        assertTrue(nodes["node"].ancestors(SHARED_KEY).isEmpty())
    }

    @Test
    fun localAncestors() = runComposeSwingTest {
        var attachedAncestors = emptyList<TraversableNode>()
        setContent {
            Panel(
                modifier =
                    with(nodes) {
                        SwingModifier
                            .node("parent2")
                            .node("parent1")
                            .node(
                                "node",
                                lifecycle =
                                    TraversalLifecycleCallbacks(
                                        attached = { attachedAncestors = it.ancestors(SHARED_KEY) },
                                    ),
                            )
                    },
            ) {}
        }

        val expected = listOf(nodes["parent1"], nodes["parent2"])
        assertEquals(expected, attachedAncestors)
        assertEquals(expected, nodes["node"].ancestors(SHARED_KEY))
    }

    @Test
    fun nonContiguousLocalAncestors() = runComposeSwingTest {
        setContent {
            Panel(
                modifier =
                    with(nodes) {
                        SwingModifier
                            .node("parent2")
                            .then(SwingModifier.testTag("a"))
                            .node("parent1")
                            .then(SwingModifier.testTag("b"))
                            .node("node")
                    },
            ) {}
        }

        assertEquals(
            listOf(nodes["parent1"], nodes["parent2"]),
            nodes["node"].ancestors(SHARED_KEY),
        )
    }

    @Test
    fun ancestorsInOtherLayoutNodes() = runComposeSwingTest {
        setContent {
            Panel(modifier = with(nodes) { SwingModifier.node("ancestor3") }) {
                Panel(modifier = with(nodes) { SwingModifier.node("ancestor2").node("ancestor1") }) {
                    Panel {
                        Panel(modifier = with(nodes) { SwingModifier.node("localParent").node("node") }) {}
                    }
                }
            }
        }

        assertEquals(
            listOf(nodes["localParent"], nodes["ancestor1"], nodes["ancestor2"], nodes["ancestor3"]),
            nodes["node"].ancestors(SHARED_KEY),
        )
    }

    @Test
    fun shallowVisitAncestorsWithoutDelegate() = runComposeSwingTest {
        setContent {
            Panel(modifier = with(nodes) { SwingModifier.node("ancestor3") }) {
                Panel(modifier = with(nodes) { SwingModifier.node("ancestor2").node("ancestor1") }) {
                    Panel { Panel(modifier = with(nodes) { SwingModifier.node("child") }) {} }
                }
            }
        }

        assertEquals(
            listOf(nodes["ancestor1"], nodes["ancestor2"], nodes["ancestor3"]),
            nodes["child"].ancestors(SHARED_KEY),
        )
    }

    @Test
    fun unattachedAncestorsAreSkipped() = runComposeSwingTest {
        var present by mutableStateOf(true)
        setContent {
            Panel(modifier = with(nodes) { SwingModifier.node("ancestor4") }) {
                Panel(modifier = with(nodes) { SwingModifier.node("ancestor3", present = present) }) {
                    Panel(
                        modifier =
                            with(nodes) { SwingModifier.node("ancestor2", present = present).node("ancestor1") },
                    ) {
                        Panel {
                            Panel(
                                modifier =
                                    with(nodes) {
                                        SwingModifier
                                            .node("localParent3", present = present)
                                            .node("localParent2")
                                            .node("localParent1", present = present)
                                            .node("node")
                                    },
                            ) {}
                        }
                    }
                }
            }
        }
        assertEquals(7, nodes["node"].ancestors(SHARED_KEY).size)
        val survivors = listOf(nodes["localParent2"], nodes["ancestor1"], nodes["ancestor4"])

        present = false
        awaitIdle()

        assertEquals(survivors, nodes["node"].ancestors(SHARED_KEY))
    }

    @Test
    fun localAncestorsAreAvailableDuringOnDetach() = runComposeSwingTest {
        var present by mutableStateOf(true)
        var visited = emptyList<TraversableNode>()
        setContent {
            Panel(
                modifier =
                    with(nodes) {
                        SwingModifier
                            .node("parent2")
                            .node("parent1")
                            .node(
                                "detaching",
                                present = present,
                                lifecycle =
                                    TraversalLifecycleCallbacks(
                                        detached = { visited = it.ancestors(SHARED_KEY) },
                                    ),
                            )
                    },
            ) {}
        }

        present = false
        awaitIdle()

        assertEquals(listOf(nodes["parent1"], nodes["parent2"]), visited)
    }

    @Test
    fun departingLocalAncestorIsAvailableDuringOnDetach() = runComposeSwingTest {
        var present by mutableStateOf(true)
        var visited = emptyList<TraversableNode>()
        setContent {
            Panel(
                modifier =
                    with(nodes) {
                        SwingModifier
                            .node("parent", present = present)
                            .node(
                                "detaching",
                                present = present,
                                lifecycle =
                                    TraversalLifecycleCallbacks(
                                        detached = { visited = it.ancestors(SHARED_KEY) },
                                    ),
                            )
                    },
            ) {}
        }
        val parent = nodes["parent"]

        present = false
        awaitIdle()

        assertSame(parent, visited.singleOrNull())
    }

    @Test
    fun ancestorsAcrossMultipleLayoutNodesAreAvailableDuringOnDetach() = runComposeSwingTest {
        var present by mutableStateOf(true)
        var visited = emptyList<TraversableNode>()
        setContent {
            Panel(modifier = with(nodes) { SwingModifier.node("ancestor4") }) {
                Panel(modifier = with(nodes) { SwingModifier.node("ancestor3").node("ancestor2") }) {
                    Panel(
                        modifier =
                            with(nodes) {
                                SwingModifier
                                    .node("ancestor1")
                                    .node(
                                        "detaching",
                                        present = present,
                                        lifecycle =
                                            TraversalLifecycleCallbacks(
                                                detached = { visited = it.ancestors(SHARED_KEY) },
                                            ),
                                    )
                            },
                    ) {}
                }
            }
        }

        present = false
        awaitIdle()

        assertEquals(
            listOf(nodes["ancestor1"], nodes["ancestor2"], nodes["ancestor3"], nodes["ancestor4"]),
            visited,
        )
    }
}
