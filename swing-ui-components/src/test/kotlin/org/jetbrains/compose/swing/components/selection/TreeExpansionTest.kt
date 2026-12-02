// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.components.modifier.listener.treeExpansionListener
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JTree
import javax.swing.event.TreeExpansionListener
import javax.swing.event.TreeModelEvent
import javax.swing.event.TreeModelListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A value tree: each entry yields its [children], and its [name] is what the row renders. */
private data class Entry(
    val name: String,
    val children: List<Entry> = emptyList(),
)

private fun SwingModifier.anyExpansionListener(into: MutableList<TreePath>): SwingModifier =
    treeExpansionListener(onTreeExpanded = { into += it.path }, onTreeCollapsed = { into += it.path })

/**
 * Expansion is the user's, or held by a [TreeState]: [Tree] reports the expansion the user reaches, applies
 * the one a state is assigned, and keeps either across a structure change, which a plain `JTree` discards
 * along with the model it belonged to.
 *
 * Tests drive expansion through `JTree.expandPath`, the same call the tree's UI makes when the user
 * clicks a handle.
 */
class TreeExpansionTest {
    private val sample =
        Entry(
            "root",
            listOf(
                Entry("fruit", listOf(Entry("apple"), Entry("pear"))),
                Entry("veg", listOf(Entry("carrot"))),
            ),
        )

    private val deep = Entry("root", listOf(Entry("a", listOf(Entry("b", listOf(Entry("c")))))))

    private fun sampleModel(rootLabel: String): DefaultTreeModel {
        fun node(entry: Entry): DefaultMutableTreeNode =
            DefaultMutableTreeNode(entry.name).apply { for (child in entry.children) add(node(child)) }
        return DefaultTreeModel(node(sample.copy(name = rootLabel)))
    }

    @Test
    fun assigningTheStateExpansionReachesTheTreeInOnePass() = runComposeSwingTest {
        val state = TreeState(initialExpandedPaths = setOf(emptyList(), listOf(1)))
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }
        awaitIdle()
        mainClock.autoAdvance = false

        val tree = onNodeOfType<JTree>()
        tree.assertProperty(true, "the node the state names should be expanded") { isExpanded(pathTo(1)) }
        tree.assertProperty(false, "a node it does not name should be collapsed") { isExpanded(pathTo(0)) }

        // Every node the state leaves out collapses again: the expansion is set, not only added to.
        state.expandedPaths = setOf(emptyList(), listOf(0))
        mainClock.advanceTimeByFrame()

        tree.assertProperty(
            true,
            "the one pass that carries the assignment should already have opened the node",
        ) { isExpanded(pathTo(0)) }
        tree.assertProperty(
            false,
            "the one pass that carries the assignment should already have closed the node it drops",
        ) { isExpanded(pathTo(1)) }
        assertEquals(
            setOf(emptyList(), listOf(0)),
            state.expandedPaths,
            "applying the assignment wrote nothing back as the user's",
        )
    }

    @Test
    fun theStateExpansionKeepsItsAncestorsOpen() = runComposeSwingTest {
        val state = TreeState(initialExpandedPaths = setOf(listOf(0)))
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>()
        tree.assertProperty(true, "the node the state names should be expanded") { isExpanded(pathTo(0)) }
        tree.assertProperty(true, "its ancestor has to stay expanded to reach it") { isExpanded(pathTo()) }
        assertEquals(setOf(listOf(0)), state.expandedPaths, "the ancestor opened on the way is not written back")
    }

    @Test
    fun theStateExpansionSurvivesAStructureChange() = runComposeSwingTest {
        var label by mutableStateOf("root")
        val state = TreeState(initialExpandedPaths = setOf(emptyList(), listOf(0)))
        setContent {
            Tree(root = sample.copy(name = label), children = { it.children }, state = state, label = { it.name })
        }

        val tree = onNodeOfType<JTree>()
        tree.assertProperty(true, "the node the state names should be expanded") { isExpanded(pathTo(0)) }

        label = "trunk"
        awaitIdle()

        tree.assertProperty(true, "expansion survives a structure change") { isExpanded(pathTo(0)) }
        assertEquals(setOf(emptyList(), listOf(0)), state.expandedPaths, "and the state still holds it")
    }

    @Test
    fun theStateExpansionFollowsABranchWhenASiblingIsInsertedBeforeIt() = runComposeSwingTest {
        fun node(entry: Entry): DefaultMutableTreeNode =
            DefaultMutableTreeNode(entry.name).apply { for (child in entry.children) add(node(child)) }

        val inserted = Entry("nuts", listOf(Entry("almond")))
        val rawRoot = node(sample)
        val rawModel = DefaultTreeModel(rawRoot)
        val rawTree = JTree(rawModel)
        rawTree.expandPath(rawModel.pathTo(1))
        rawModel.insertNodeInto(node(inserted), rawRoot, 1)
        assertTrue(rawTree.isExpanded(rawModel.pathTo(2)))
        assertFalse(rawTree.isExpanded(rawModel.pathTo(1)))

        var root by mutableStateOf(sample)
        val state = TreeState(initialExpandedPaths = setOf(emptyList()))
        setContent { Tree(root = root, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>()
        tree.fetch().apply { expandPath(pathTo(1)) }
        awaitIdle()
        assertEquals(setOf(emptyList(), listOf(1)), state.expandedPaths)

        root = sample.copy(children = listOf(sample.children[0], inserted, sample.children[1]))
        awaitIdle()

        tree.assertProperty(rawTree.rowLabels(), "the original branch stays open and the new sibling stays closed") {
            rowLabels()
        }
        assertEquals(setOf(emptyList(), listOf(2)), state.expandedPaths)
    }

    @Test
    fun aBranchTheStructureDropsAndRegainsOpensAgain() = runComposeSwingTest {
        var root by mutableStateOf(sample)
        val state = TreeState(initialExpandedPaths = setOf(emptyList(), listOf(1)))
        setContent { Tree(root = root, children = { it.children }, state = state, label = { it.name }) }

        root = sample.copy(children = listOf(sample.children[0]))
        awaitIdle()
        assertEquals(setOf(emptyList(), listOf(1)), state.expandedPaths, "the state goes on naming the dropped branch")

        root = sample
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(true, "the structure that has the branch again opens it") {
            isExpanded(pathTo(1))
        }
        assertEquals(setOf(emptyList(), listOf(1)), state.expandedPaths)
    }

    @Test
    fun anAppendedSiblingAddsNoAncestorToTheStateExpansion() = runComposeSwingTest {
        var root by mutableStateOf(sample)
        val state = TreeState(initialExpandedPaths = setOf(listOf(0)))
        setContent { Tree(root = root, children = { it.children }, state = state, label = { it.name }) }

        root = sample.copy(children = sample.children + Entry("nuts", listOf(Entry("almond"))))
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(true, "the branch stays open") { isExpanded(pathTo(0)) }
        assertEquals(setOf(listOf(0)), state.expandedPaths, "the ancestor opened on the way is not written back")
    }

    @Test
    fun anExpansionAssignedWhileTheStructureChangesIsKept() = runComposeSwingTest {
        var root by mutableStateOf(sample)
        val state = TreeState(initialExpandedPaths = setOf(emptyList(), listOf(1)))
        setContent { Tree(root = root, children = { it.children }, state = state, label = { it.name }) }

        val assigned = setOf(emptyList<Int>(), listOf(2))
        onNodeOfType<JTree>().fetch().model.addTreeModelListener(
            object : TreeModelListener {
                override fun treeNodesInserted(event: TreeModelEvent) {
                    state.expandedPaths = assigned
                }

                override fun treeNodesChanged(event: TreeModelEvent) = Unit

                override fun treeNodesRemoved(event: TreeModelEvent) = Unit

                override fun treeStructureChanged(event: TreeModelEvent) = Unit
            },
        )

        root = sample.copy(children = sample.children + Entry("nuts", listOf(Entry("almond"))))
        awaitIdle()

        assertEquals(assigned, state.expandedPaths, "the assignment made during the splice stands")
        onNodeOfType<JTree>().assertProperty(true, "and is applied") { isExpanded(pathTo(2)) }
    }

    @Test
    fun aReplacementStateNamesExpansionInTheNewStructure() = runComposeSwingTest {
        val expandedPaths = setOf(emptyList(), listOf(1))
        var root by mutableStateOf(sample)
        var state by mutableStateOf(TreeState(initialExpandedPaths = expandedPaths))
        setContent { Tree(root = root, children = { it.children }, state = state, label = { it.name }) }

        assertTrue(state.isExpanded(listOf(1)), "the original branch starts open")

        val inserted = Entry("nuts", listOf(Entry("almond")))
        val replacement = TreeState(initialExpandedPaths = expandedPaths)
        root = sample.copy(children = listOf(sample.children[0], inserted, sample.children[1]))
        state = replacement
        awaitIdle()

        assertEquals(expandedPaths, replacement.expandedPaths)
        assertTrue(replacement.isExpanded(listOf(1)), "the replacement state opens the inserted branch")
        assertFalse(replacement.isExpanded(listOf(2)), "the original branch closes")
    }

    @Test
    fun aNodeTheStateNamesOpensOnTheStructureThatGainsIt() = runComposeSwingTest {
        var root by mutableStateOf(sample)
        val state = TreeState(initialExpandedPaths = setOf(emptyList(), listOf(2)))
        setContent { Tree(root = root, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>()
        tree.assertProperty(listOf("root", "fruit", "veg"), "the structure has no node the state names") { rowLabels() }

        root = sample.copy(children = sample.children + Entry("nuts", listOf(Entry("almond"))))
        awaitIdle()

        tree.assertProperty(true, "the structure that gains the node opens it") { isExpanded(pathTo(2)) }
        assertEquals(setOf(emptyList(), listOf(2)), state.expandedPaths, "the state named it all along")
    }

    @Test
    fun theUsersOpeningAndClosingIsWrittenIntoTheState() = runComposeSwingTest {
        val state = TreeState(initialExpandedPaths = setOf(emptyList()))
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>().fetch()
        tree.expandPath(tree.pathTo(1))
        awaitIdle()

        assertEquals(setOf(emptyList(), listOf(1)), state.expandedPaths, "the node the user opened reaches the state")

        tree.collapsePath(tree.pathTo(1))
        awaitIdle()

        assertEquals(setOf(emptyList<Int>()), state.expandedPaths, "and so does the node the user closed")
        onNodeOfType<JTree>().assertProperty(
            false,
            "the closed node stays closed, the state holding it so",
        ) { isExpanded(pathTo(1)) }
    }

    @Test
    fun theUsersCollapseOverASelectionWritesBothFacetsIntoTheState() = runComposeSwingTest {
        val state =
            TreeState(initialSelectedPaths = setOf(listOf(0, 0)), initialExpandedPaths = setOf(emptyList(), listOf(0)))
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>().fetch()
        tree.collapsePath(tree.pathTo(0))

        assertEquals(setOf(emptyList<Int>()), state.expandedPaths, "the user's collapse reaches the state at once")
        assertEquals(setOf(listOf(0)), state.selectedPaths, "and so does the selection the collapse moved")

        awaitIdle()

        onNodeOfType<JTree>().assertProperty(
            false,
            "the state holds the collapse, so it stands",
        ) { isExpanded(pathTo(0)) }
        assertEquals(listOf(tree.pathTo(0)), tree.selectionPaths?.toList(), "and the closed node stays selected")
    }

    /**
     * The user's change is written into the state and marked as in sync with the tree in the same step, so
     * a caller that assigns the state back before the next pass is a change of its own, and is applied.
     */
    @Test
    fun aRevertAssignedBeforeThePassThatFollowsTheUsersChangeIsApplied() = runComposeSwingTest {
        val state = TreeState(initialExpandedPaths = setOf(emptyList(), listOf(0)))
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>().fetch()
        tree.collapsePath(tree.pathTo(0))
        assertEquals(setOf(emptyList<Int>()), state.expandedPaths, "the user's collapse reaches the state at once")
        state.expandedPaths = setOf(emptyList(), listOf(0))
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(
            true,
            "the expansion the caller assigned back is applied",
        ) { isExpanded(pathTo(0)) }
    }

    @Test
    fun theStateExpansionSurvivesRecreatingTheTree() = runComposeSwingTest {
        var generation by mutableIntStateOf(0)
        val state = TreeState(initialExpandedPaths = setOf(emptyList()))
        setContent {
            key(generation) {
                Tree(root = sample, children = { it.children }, state = state, label = { it.name })
            }
        }

        val first = onNodeOfType<JTree>().fetch()
        first.expandPath(first.pathTo(1))
        awaitIdle()

        generation++
        awaitIdle()

        val second = onNodeOfType<JTree>().fetch()
        assertTrue(first !== second, "keying the tree to a new generation recreates it")
        assertTrue(second.isExpanded(second.pathTo(1)), "the recreated tree opens the node the user opened")
        assertFalse(second.isExpanded(second.pathTo(0)), "and only that node")
    }

    @Test
    fun theUsersExpansionStandsAcrossARecomposition() = runComposeSwingTest {
        var rootVisible by mutableStateOf(true)
        setContent {
            Tree(
                root = sample,
                children = { it.children },
                label = { it.name },
                rootVisible = rootVisible,
            )
        }

        val tree = onNodeOfType<JTree>().fetch()
        tree.expandPath(tree.pathTo(0))

        // Without a state the expansion is the user's, so a recomposition leaves what they opened open.
        rootVisible = false
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(
            true,
            "the user's expansion should be left alone",
        ) { isExpanded(pathTo(0)) }
    }

    @Test
    fun theUsersExpansionSurvivesAStructureChange() = runComposeSwingTest {
        var label by mutableStateOf("root")
        val events = mutableListOf<TreePath>()
        setContent {
            Tree(
                root = sample.copy(name = label),
                children = { it.children },
                modifier = SwingModifier.anyExpansionListener(events),
                label = { it.name },
            )
        }

        val tree = onNodeOfType<JTree>().fetch()
        tree.expandPath(tree.pathTo(0))
        events.clear()

        label = "trunk"
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(true, "the user's expansion is theirs to keep") { isExpanded(pathTo(0)) }
        assertEquals(emptyList(), events, "a structure change changed the expansion")
    }

    @Test
    fun theUsersExpansionSurvivesAModelSwap() = runComposeSwingTest {
        var model by mutableStateOf(sampleModel("root"))
        setContent { Tree(model = model) }

        val tree = onNodeOfType<JTree>().fetch()
        tree.expandPath(tree.pathTo(0))
        model = sampleModel("trunk")
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(true, "the user's expansion is theirs to keep") { isExpanded(pathTo(0)) }
    }

    @Test
    fun theUsersCollapseSurvivesAStructureChange() = runComposeSwingTest {
        var label by mutableStateOf("root")
        val events = mutableListOf<TreePath>()
        setContent {
            Tree(
                root = sample.copy(name = label),
                children = { it.children },
                modifier = SwingModifier.anyExpansionListener(events),
                label = { it.name },
            )
        }

        val tree = onNodeOfType<JTree>().fetch()
        tree.collapsePath(tree.pathTo())
        onNodeOfType<JTree>().assertProperty(false, "the user's collapse reaches the tree") { isExpanded(pathTo()) }
        events.clear()

        label = "trunk"
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(
            false,
            "a collapse the user made survives a structure change",
        ) { isExpanded(pathTo()) }
        assertEquals(emptyList(), events, "a structure change changed the expansion")
    }

    @Test
    fun theUsersCollapseSurvivesAModelSwap() = runComposeSwingTest {
        var model by mutableStateOf(sampleModel("root"))
        setContent { Tree(model = model) }

        val tree = onNodeOfType<JTree>().fetch()
        tree.collapsePath(tree.pathTo())
        onNodeOfType<JTree>().assertProperty(false, "the user's collapse reaches the tree") { isExpanded(pathTo()) }
        model = sampleModel("trunk")
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(
            false,
            "a collapse the user made survives a model swap",
        ) { isExpanded(pathTo()) }
    }

    @Test
    fun aNarrowedStateExpansionCollapsesTheDeepestNodesFirst() = runComposeSwingTest {
        val state = TreeState(initialExpandedPaths = setOf(emptyList(), listOf(0), listOf(0, 0)))
        setContent { Tree(root = deep, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>()
        tree.assertProperty(true, "the nodes the state names should be expanded") { isExpanded(pathTo(0, 0)) }

        state.expandedPaths = setOf(emptyList())
        awaitIdle()

        tree.assertProperty(true, "the root the state still names stays expanded") { isExpanded(pathTo()) }
        tree.assertProperty(false, "the node dropped from the state collapses") { isExpanded(pathTo(0)) }
        tree.assertProperty(false, "its dropped child collapses too") { isExpanded(pathTo(0, 0)) }
    }

    /**
     * A tree remembers a node it was showing open under one it is asked to close, and brings it back open
     * with the ancestor that was hiding it. Only what the tree shows open once the state's own expansions
     * have run says which nodes the state leaves out.
     */
    @Test
    fun aDescendantTheTreeRemembersOpenIsClosedWhenTheStateReopensItsAncestor() = runComposeSwingTest {
        val state = TreeState(initialExpandedPaths = setOf(emptyList()))
        setContent { Tree(root = deep, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>().fetch()
        tree.expandPath(tree.pathTo(0))
        tree.expandPath(tree.pathTo(0, 0))
        tree.collapsePath(tree.pathTo(0))
        awaitIdle()
        onNodeOfType<JTree>().assertProperty(listOf("root", "a"), "the user's collapse stands") { rowLabels() }

        state.expandedPaths = setOf(emptyList(), listOf(0))
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(
            listOf("root", "a", "b"),
            "the node the state leaves out is closed even where reopening its ancestor brought it back",
        ) { rowLabels() }
        onNodeOfType<JTree>().assertProperty(false, "so its own child has no row") { isExpanded(pathTo(0, 0)) }
    }

    @Test
    fun aSelectionUnderAClosedNodeOpensItAndTheStateTakesTheOpenedNode() = runComposeSwingTest {
        val state = TreeState(initialSelectedPaths = setOf(listOf(0, 0)), initialExpandedPaths = setOf(emptyList()))
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>().fetch()
        assertEquals(listOf(tree.pathTo(0, 0)), tree.selectionPaths?.toList(), "the node the state names is selected")
        onNodeOfType<JTree>().assertProperty(
            true,
            "and the tree opens the node above it to show it",
        ) { isExpanded(pathTo(0)) }
        assertEquals(setOf(emptyList(), listOf(0)), state.expandedPaths, "the state takes the node the tree opened")

        state.selectedPaths = setOf(listOf(1, 0))
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(
            true,
            "a selection assigned under a closed node opens it as well",
        ) { isExpanded(pathTo(1)) }
        assertEquals(
            setOf(emptyList(), listOf(0), listOf(1)),
            state.expandedPaths,
            "and the state takes that node too",
        )
    }

    @Test
    fun installingAModelOpensNothingTheStateKeepsClosed() = runComposeSwingTest {
        var model by mutableStateOf(sampleModel("root"))
        val state = TreeState(initialSelectedPaths = setOf(listOf(1)), initialExpandedPaths = setOf(emptyList()))
        setContent { Tree(model = model, state = state) }

        val tree = onNodeOfType<JTree>().fetch()
        // A listener of the test's own is handed the wrapper's writes as well as the user's, so a node
        // opened and closed again inside one install still shows up here.
        val expansionListener = mockk<TreeExpansionListener>(relaxed = true)
        tree.addTreeExpansionListener(expansionListener)

        model = sampleModel("trunk")
        awaitIdle()

        verify(exactly = 0) { expansionListener.treeExpanded(any()) }
        onNodeOfType<JTree>().assertProperty(
            false,
            "the node the state keeps closed stays closed",
        ) { isExpanded(pathTo(0)) }
        assertEquals(listOf(tree.pathTo(1)), tree.selectionPaths?.toList(), "and the selection goes back on")
    }

    @Test
    fun aCollapseTheStateCommandsMovesTheSelectionItHidesOntoTheClosedNode() = runComposeSwingTest {
        val state = TreeState(initialExpandedPaths = setOf(emptyList(), listOf(0)))
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>().fetch()
        tree.selectionPath = tree.pathTo(0, 0)
        awaitIdle()
        assertEquals(setOf(listOf(0, 0)), state.selectedPaths, "the user's selection reaches the state")

        state.expandedPaths = setOf(emptyList())
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(false, "the node the state closes is closed") { isExpanded(pathTo(0)) }
        assertEquals(listOf(tree.pathTo(0)), tree.selectionPaths?.toList(), "the closed node takes the selection")
        assertEquals(setOf(listOf(0)), state.selectedPaths, "and the state takes what the tree selected")
    }

    @Test
    fun eachCollapseTheStateCommandsMovesTheSelectionItHides() = runComposeSwingTest {
        val state =
            TreeState(
                initialSelectedPaths = setOf(listOf(0, 0), listOf(1, 0)),
                initialExpandedPaths = setOf(emptyList(), listOf(0), listOf(1)),
            )
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }

        state.expandedPaths = setOf(emptyList(), listOf(1))
        awaitIdle()

        assertEquals(setOf(listOf(0), listOf(1, 0)), state.selectedPaths, "the first collapse takes its node over")

        state.expandedPaths = setOf(emptyList())
        awaitIdle()

        assertEquals(setOf(listOf(0), listOf(1)), state.selectedPaths, "and the second collapse takes over its own")
    }

    @Test
    fun aSelectionAssignedWithACollapseGoesOnAfterIt() = runComposeSwingTest {
        val state =
            TreeState(initialSelectedPaths = setOf(listOf(0, 0)), initialExpandedPaths = setOf(emptyList(), listOf(0)))
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>().fetch()
        state.selectedPaths = setOf(listOf(1))
        state.expandedPaths = setOf(emptyList())
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(false, "the node the state closes is closed") { isExpanded(pathTo(0)) }
        assertEquals(listOf(tree.pathTo(1)), tree.selectionPaths?.toList(), "the selection assigned with it stands")
        assertEquals(setOf(listOf(1)), state.selectedPaths, "and the state keeps it")
    }

    @Test
    fun aStateSelectionOpensItsAncestorsWhereTheStateNamesNoExpansion() = runComposeSwingTest {
        val state = TreeState(initialSelectedPaths = setOf(listOf(0, 0)))
        setContent { Tree(root = sample, children = { it.children }, state = state, label = { it.name }) }

        val tree = onNodeOfType<JTree>().fetch()
        assertEquals(
            listOf(tree.pathTo(0, 0)),
            tree.selectionPaths?.toList(),
            "the state's selection reaches the tree",
        )
        // A tree keeps what it selects reachable, so the ancestors of the selection end up open.
        onNodeOfType<JTree>().assertProperty(true, "the selection's ancestor is open") { isExpanded(pathTo(0)) }
    }

    @Test
    fun aSelectionAssignedWithANewModelWritesTheNodeItOpensIntoTheState() = runComposeSwingTest {
        var model by mutableStateOf(sampleModel("root"))
        val state = TreeState(initialExpandedPaths = setOf(emptyList()))
        setContent { Tree(model = model, state = state) }

        model = sampleModel("trunk")
        state.selectedPaths = setOf(listOf(1, 0))
        awaitIdle()

        onNodeOfType<JTree>().assertProperty(
            true,
            "the tree opens the node above the selection to show it",
        ) { isExpanded(pathTo(1)) }
        assertEquals(setOf(emptyList(), listOf(1)), state.expandedPaths, "and the state takes the node it opened")
    }

    @Test
    fun theNodesOneSelectionOpensAreWrittenIntoTheState() = runComposeSwingTest {
        val state = TreeState(initialSelectedPaths = setOf(listOf(0, 0, 0)))
        setContent { Tree(root = deep, children = { it.children }, state = state, label = { it.name }) }
        awaitIdle()

        assertEquals(
            setOf(emptyList(), listOf(0), listOf(0, 0)),
            state.expandedPaths,
            "both ancestors of the selection are opened, and the state holds them",
        )
    }

    @Test
    fun theExpansionListenerHearsEachNodeASelectionOpens() = runComposeSwingTest {
        val opened = mutableListOf<TreePath>()
        val state = TreeState(initialExpandedPaths = setOf(emptyList()), initialSelectedPaths = setOf(listOf(0, 0, 0)))
        setContent {
            Tree(
                root = deep,
                children = { it.children },
                modifier = SwingModifier.treeExpansionListener(onTreeExpanded = { opened += it.path }),
                state = state,
                label = { it.name },
            )
        }

        val tree = onNodeOfType<JTree>().fetch()
        assertEquals(
            listOf(tree.pathTo(0), tree.pathTo(0, 0)),
            opened,
            "each node the tree opens to show the selection is announced, shallowest first",
        )
    }

    @Test
    fun anOpenNodeTheStructureNoLongerHoldsIsNotReported() = runComposeSwingTest {
        val root = DefaultMutableTreeNode("root")
        val fruit = DefaultMutableTreeNode("fruit").apply { add(DefaultMutableTreeNode("apple")) }
        root.add(fruit)
        root.add(DefaultMutableTreeNode("veg").apply { add(DefaultMutableTreeNode("carrot")) })
        val model = DefaultTreeModel(root)
        val state = TreeState()
        setContent { Tree(model = model, state = state) }

        val tree = onNodeOfType<JTree>().fetch()
        tree.expandPath(tree.pathTo(0))
        tree.expandPath(tree.pathTo(1))
        awaitIdle()

        // Taken out of the structure and announced as a change rather than as a removal, which is what
        // leaves the tree still holding it open: a tree prunes what it remembers open only for the events
        // that name a removal, and a caller's model is free to publish any event it likes.
        root.remove(fruit)
        model.nodeChanged(root)
        awaitIdle()

        tree.collapsePath(tree.pathTo(0))
        awaitIdle()

        assertEquals(
            setOf(emptyList<Int>()),
            state.expandedPaths,
            "the node the structure dropped stands at no child position, so only the root is held",
        )
    }
}
