// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** Layout declarations made directly in a modifier chain or by a delegating node. */
class ModifierChainRefusalAndLayoutOrderTest {
    @ParameterizedTest(name = "delegated declarations: {0}")
    @ValueSource(booleans = [false, true])
    fun refusedUpdateKeepsThePlainLayoutValue(delegated: Boolean) = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        var refuse by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        if (delegated) {
                            SwingModifier then
                                DeclaringElement(
                                    trace,
                                    if (refuse) {
                                        listOf(layoutOf(PlainLayout("new")), delegates(ButtonOnly))
                                    } else {
                                        listOf(layoutOf(PlainLayout("old")))
                                    },
                                )
                        } else {
                            if (refuse) {
                                SwingModifier then PlainLayout("new") then ButtonOnly
                            } else {
                                SwingModifier then PlainLayout("old")
                            }
                        },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf("old"), plainValues(layout, label))

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals(listOf("old"), plainValues(layout, label))
    }

    @ParameterizedTest(name = "delegated declarations: {0}")
    @ValueSource(booleans = [false, true])
    fun refusedUpdateKeepsTheInsetsResolvedByKey(delegated: Boolean) = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        var refuse by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        if (delegated) {
                            SwingModifier then
                                DeclaringElement(
                                    trace,
                                    if (refuse) {
                                        listOf(layoutOf(Inset(7, "b"), Inset(3, "a")), delegates(ButtonOnly))
                                    } else {
                                        listOf(layoutOf(Inset(3, "a"), Inset(7, "b")))
                                    },
                                ) then Inset(5, "a")
                        } else {
                            if (refuse) {
                                SwingModifier
                                    .then(Inset(7, "b"))
                                    .then(Inset(3, "a"))
                                    .then(Inset(5, "a"))
                                    .then(ButtonOnly)
                            } else {
                                SwingModifier then Inset(3, "a") then Inset(7, "b") then Inset(5, "a")
                            }
                        },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf(7, 5), amountsOf(layout, label))

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals(listOf(7, 5), amountsOf(layout, label))
    }

    @ParameterizedTest(name = "delegated declarations: {0}")
    @ValueSource(booleans = [false, true])
    fun failingCreateKeepsTheInsetsResolvedByKey(delegated: Boolean) = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        var refuse by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        if (delegated) {
                            SwingModifier then
                                DeclaringElement(
                                    trace,
                                    if (refuse) {
                                        listOf(layoutOf(Inset(7, "b")), delegates(FailingChainElement))
                                    } else {
                                        listOf(layoutOf(Inset(3, "a"), Inset(7, "b")))
                                    },
                                ) then Inset(5, "a")
                        } else {
                            if (refuse) {
                                SwingModifier
                                    .then(Inset(7, "b"))
                                    .then(Inset(3, "a"))
                                    .then(Inset(5, "a"))
                                    .then(FailingChainElement)
                            } else {
                                SwingModifier then Inset(3, "a") then Inset(7, "b") then Inset(5, "a")
                            }
                        },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf(7, 5), amountsOf(layout, label))

        refuse = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        assertEquals(listOf(7, 5), amountsOf(layout, label))
    }

    @ParameterizedTest(name = "delegated declarations: {0}")
    @ValueSource(booleans = [false, true])
    fun layoutOnlyChangeAfterAnElementThatNeedsNoNodeReachesTheParent(delegated: Boolean) = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        var second by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        if (delegated) {
                            SwingModifier then
                                DeclaringElement(
                                    trace,
                                    if (second) {
                                        listOf(layoutOf(PlainLayout("L2")))
                                    } else {
                                        listOf(delegates(NeverNeeded), layoutOf(PlainLayout("L1")))
                                    },
                                )
                        } else {
                            SwingModifier then NeverNeeded then PlainLayout(if (second) "L2" else "L1")
                        },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf("L1"), plainValues(layout, label))

        second = true
        awaitIdle()

        assertEquals(listOf("L2"), plainValues(layout, label))
    }

    @ParameterizedTest(name = "delegated declarations: {0}")
    @ValueSource(booleans = [false, true])
    fun exitingAnEarlierElementNeverRestoresTheOuterLayout(delegated: Boolean) = runComposeSwingTest {
        val layout = InsetLayout()
        val trace = Trace()
        val nested = DeclaringElement(trace, listOf(layoutOf(PlainLayout("nested"))), tag = "b")
        var exit by mutableStateOf(false)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel() },
                    modifier =
                        if (delegated) {
                            SwingModifier then
                                DeclaringElement(
                                    trace,
                                    if (exit) {
                                        listOf(delegates(nested))
                                    } else {
                                        listOf(
                                            delegates(Marker("A")),
                                            layoutOf(PlainLayout("outer")),
                                            delegates(Marker("A"), nested),
                                        )
                                    },
                                )
                        } else {
                            if (exit) {
                                SwingModifier then Marker("B") then PlainLayout("nested")
                            } else {
                                SwingModifier then Marker("A") then PlainLayout("outer") then Marker("B") then
                                    PlainLayout("nested")
                            }
                        },
                )
            }
        }
        val label = onNodeOfType<JLabel>().fetch()
        assertEquals(listOf("nested"), plainValues(layout, label))
        val before = layout.declarations.size

        exit = true
        awaitIdle()

        assertEquals(listOf("nested"), plainValues(layout, label))
        val later =
            layout.declarations
                .drop(before)
                .flatMap { it.elements }
                .filterIsInstance<PlainLayout>()
        assertFalse(later.any { it.value == "outer" })
    }
}

private data object FailingChainElement : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "failingCreate"

    override fun create(): SwingModifier.ComponentNode<JLabel> = error("create refused")

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}

private data object NeverNeeded : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val name: String get() = "neverNeeded"

    override fun needsNode(scope: NodeDemandScope): Boolean = false

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}
