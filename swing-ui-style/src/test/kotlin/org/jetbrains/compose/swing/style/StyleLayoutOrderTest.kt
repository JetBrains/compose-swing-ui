// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.mouseListener
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.InsetProtocol
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.SwingMatcher
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import java.awt.event.MouseAdapter
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class StyleLayoutOrderTest {
    @Test
    fun aDepartingStyleWithdrawsLayoutEvenWhenCreatingItsReplacementFails() = runComposeSwingTest {
        var replace by mutableStateOf(false)
        val trace = mutableListOf<String>()
        val layout = TracedInsetLayout(trace)
        val style = SwingModifier.styleable(PlainProbe) { ImmutableInsetProperty.provide(7) }
        val read = layout.reader
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val modifier = if (replace) FailingCreate else style
                SwingNode(factory = { JLabel("child") }, modifier = modifier.then(ReadLayout(replace, read)))
            }
        }
        awaitIdle()

        replace = true
        assertEquals("create failed", assertFailsWith<IllegalStateException> { awaitIdle() }.message)

        assertEquals(listOf("parent [7]", "parent []"), trace)
    }

    @Test
    fun removingTheWinningNodePublishesTheStyleBeforeTheNextUpdate() = runComposeSwingTest {
        var remove by mutableStateOf(false)
        val trace = mutableListOf<String>()
        val layout = TracedInsetLayout(trace)
        val style = SwingModifier.styleable(PlainProbe) { InsetProperty.provide(7) }
        val read = layout.reader
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val modifier = if (remove) style else style.then(Inset(5))
                SwingNode(factory = { JLabel("child") }, modifier = modifier.then(ReadLayout(remove, read)))
            }
        }
        awaitIdle()

        remove = true
        awaitIdle()

        assertEquals(listOf("parent [5]", "parent [7]", "update [7]"), trace)
    }

    @Test
    fun aRestyledElementUpdatesAfterTheLayoutWrite() = runComposeSwingTest {
        var insert by mutableStateOf(false)
        val trace = mutableListOf<String>()
        val layout = TracedInsetLayout(trace)
        val read = stylePropertyOf<Boolean> { ReadLayout(it, layout.reader) }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val enabled = insert
                val modifier = if (enabled) Inset(7) else SwingModifier
                SwingNode(
                    factory = { JLabel("child") },
                    modifier = modifier.styleable(PlainProbe) { read.provide(enabled) },
                )
            }
        }
        awaitIdle()

        insert = true
        awaitIdle()

        assertEquals(listOf("parent []", "parent [7]", "update [7]"), trace)
    }

    @Test
    fun aFailedLayoutWriteInAStyleIsPublishedAtTheEndOfThePass() = runComposeSwingTest {
        var amount by mutableStateOf(1)
        val trace = mutableListOf<String>()
        val layout = TracedInsetLayout(trace)
        val inset = stylePropertyOf<Int> { value -> Inset(value) { if (it == 3) error("update failed") } }
        val read = layout.reader
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val value = amount
                SwingNode(
                    factory = { JLabel("child") },
                    modifier =
                        SwingModifier
                            .styleable(PlainProbe) { inset.provide(value) }
                            .then(ReadLayout(value == 3, read)),
                )
            }
        }
        awaitIdle()

        amount = 3
        assertEquals("update failed", assertFailsWith<IllegalStateException> { awaitIdle() }.message)

        assertEquals(listOf("parent [1]", "parent [3]"), trace)
    }

    @Test
    fun adjacentImmutableLayoutChangesPublishTogetherBeforeTheNextUpdate() = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val trace = mutableListOf<String>()
        val layout = TracedInsetLayout(trace)
        val read = layout.reader
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("child") },
                    modifier =
                        ImmutableInset(if (changed) 3 else 1, "first")
                            .then(ImmutableInset(if (changed) 4 else 2, "second"))
                            .then(ReadLayout(changed, read)),
                )
            }
        }
        awaitIdle()

        changed = true
        awaitIdle()

        assertEquals(listOf("parent [1, 2]", "parent [3, 4]", "update [3, 4]"), trace)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun anEarlierUpdateReadsLayoutOrderBeforeLaterRecordsMove(fail: Boolean) = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val trace = mutableListOf<String>()
        val layout = TracedInsetLayout(trace)
        val second = ImmutableInset(2, "second")
        val third = ImmutableInset(3, "third")
        val read: (JLabel) -> Unit = {
            layout.reader(it)
            if (fail) error("reader failed")
        }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val modifier = ImmutableInset(if (changed) 4 else 1, "first").then(ReadLayout(changed, read))
                val ordered = if (changed) third then second else second then third
                SwingNode(factory = { JLabel("child") }, modifier = modifier then ordered)
            }
        }
        awaitIdle()
        assertEquals(listOf("parent [1, 2, 3]"), trace)
        trace.clear()

        changed = true
        if (fail) {
            assertEquals("reader failed", assertFailsWith<IllegalStateException> { awaitIdle() }.message)
        } else {
            awaitIdle()
        }

        val atReader = listOf("parent [4, 2, 3]", "update [4, 2, 3]")
        assertEquals(if (fail) atReader else atReader + "parent [4, 3, 2]", trace)
    }

    @Test
    fun theParentReceivesTheLayoutValueFromTheLaterModifier() = runComposeSwingTest {
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = SwingModifier.styleable(PlainProbe) { InsetProperty.provide(7) }.then(Inset(5)),
                )
            }
        }

        onNodeWithText("styled").assertProperty(5) {
            layout
                .elementsOf(this)
                .filterIsInstance<InsetNode>()
                .single()
                .amount
        }
    }

    @Test
    fun theParentReceivesTheLayoutValueFromTheLaterStyle() = runComposeSwingTest {
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = Inset(5).styleable(PlainProbe) { InsetProperty.provide(7) },
                )
            }
        }

        onNodeWithText("styled").assertProperty(7) { layout.insetOf(this) }
    }

    @Test
    fun anInsertedStyleDoesNotPublishOverALaterLayoutNode() = runComposeSwingTest {
        var insertStyle by mutableStateOf(false)
        val layout = InsetLayout()
        val style = SwingModifier.styleable(PlainProbe) { InsetProperty.provide(7) }
        val reads = mutableListOf<Int>()
        val read: (JLabel) -> Unit = { reads += layout.insetOf(it) }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val modifier = if (insertStyle) style else SwingModifier
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = modifier.then(Inset(5)).then(ReadLayout(insertStyle, read)),
                )
            }
        }
        awaitIdle()
        val declarations = layout.declarations.size

        insertStyle = true
        awaitIdle()

        assertEquals(listOf(5), reads)
        assertEquals(declarations, layout.declarations.size)
    }

    @Test
    fun writingAShadowedStyleNodeDoesNotRepublishTheWinner() = runComposeSwingTest {
        var amount by mutableStateOf(7)
        val layout = InsetLayout()
        val writes = mutableListOf<Int>()
        val property = stylePropertyOf<Int> { Inset(it) { written -> writes += written } }
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = SwingModifier.styleable(PlainProbe) { property.provide(amount) }.then(Inset(5)),
                )
            }
        }
        awaitIdle()
        val declarations = layout.declarations.size

        amount = 8
        awaitIdle()

        assertEquals(listOf(7, 8), writes)
        onNodeWithText("styled").assertProperty(5) { layout.insetOf(this) }
        assertEquals(declarations, layout.declarations.size)
    }

    @Test
    fun movingALayoutNodeAcrossAStylePublishesBeforeTheNextUpdate() = runComposeSwingTest {
        var moved by mutableStateOf(false)
        val layout = InsetLayout()
        val style = SwingModifier.styleable(PlainProbe) { InsetProperty.provide(7) }
        val inset = Inset(5)
        val reads = mutableListOf<Int>()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val modifier = if (moved) inset.then(style) else style.then(inset)
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier = modifier.then(ReadLayout(moved) { if (moved) reads += layout.insetOf(it) }),
                )
            }
        }
        awaitIdle()
        val declarations = layout.declarations.size

        moved = true
        awaitIdle()

        assertEquals(listOf(7), reads)
        assertEquals(declarations + 1, layout.declarations.size)
    }

    @Test
    fun additiveDeclarationsWithTheStyleKeyReachTheParentInOrder() = runComposeSwingTest {
        val layout = InsetLayout()
        val first = AdditiveInset(8)
        val second = AdditiveInset(9)
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                SwingNode(
                    factory = { JLabel("styled") },
                    modifier =
                        SwingModifier
                            .styleable(PlainProbe) { InsetProperty.provide(7) }
                            .then(first)
                            .then(second),
                )
            }
        }

        onNodeWithText("styled").assertProperty(listOf(7, 8, 9)) {
            layout.elementsOf(this).map {
                when (it) {
                    is InsetNode -> it.amount
                    is AdditiveInset -> it.amount
                    else -> error("Unexpected layout element: $it")
                }
            }
        }
    }

    @Test
    fun addingAndRemovingAMouseListenerDoesNotRepublishLayout() = runComposeSwingTest {
        var includeListener by mutableStateOf(false)
        val listener = object : MouseAdapter() {}
        val layout = InsetLayout()
        setContent {
            SwingNode(factory = { JPanel(layout) }) {
                val modifier = if (includeListener) SwingModifier.mouseListener(listener) else SwingModifier
                SwingNode(factory = { JLabel("child") }, modifier = modifier)
            }
        }
        val child = onNode(SwingMatcher.isOfType<JLabel>() and SwingMatcher.hasText("child")).assertExists()
        val declarations = layout.declarations.size

        includeListener = true
        awaitIdle()
        child.assertProperty(1) { mouseListeners.count { it === listener } }

        includeListener = false
        awaitIdle()
        child.assertProperty(0) { mouseListeners.count { it === listener } }
        assertEquals(declarations, layout.declarations.size)
    }
}

private fun InsetLayout.insetOf(label: Component): Int = elementsOf(label).filterIsInstance<InsetNode>().single().amount

private data class ReadLayout(
    private val enabled: Boolean,
    private val read: (JLabel) -> Unit,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val heldProperties: Set<String> get() = emptySet()

    override val declaredValues get() = mapOf("enabled" to enabled)

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        if (enabled) read(node.component)
    }
}

private data class AdditiveInset(
    val amount: Int,
) : ParentLayoutElement {
    override val key get() = Inset::class.java
    override val additive: Boolean get() = true
    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol
    override val declaredValues get() = mapOf("amount" to amount)
}

private val ImmutableInsetProperty = stylePropertyOf<Int> { ImmutableInset(it, "style") }

private data class ImmutableInset(
    val amount: Int,
    override val key: String,
) : ParentLayoutElement {
    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol
    override val inheritable: Boolean get() = true
    override val declaredValues get() = mapOf("amount" to amount)
}

private class TracedInsetLayout(
    private val trace: MutableList<String>,
) : InsetLayout() {
    private var amounts = emptyList<Int>()

    val reader: (JLabel) -> Unit = { trace += "update $amounts" }

    override fun declareComponentLayout(
        component: Component,
        parentData: Any?,
        elements: List<ParentLayoutElement>,
    ) {
        super.declareComponentLayout(component, parentData, elements)
        amounts =
            elements.map {
                when (it) {
                    is InsetNode -> it.amount
                    is ImmutableInset -> it.amount
                    else -> error("Unexpected layout element: $it")
                }
            }
        trace += "parent $amounts"
    }
}

private data object FailingCreate : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java
    override val heldProperties: Set<String> get() = emptySet()
    override val declaredValues get() = emptyMap<String, Nothing>()

    override fun create(): SwingModifier.ComponentNode<JLabel> = error("create failed")

    override fun update(node: SwingModifier.ComponentNode<JLabel>) = Unit
}
