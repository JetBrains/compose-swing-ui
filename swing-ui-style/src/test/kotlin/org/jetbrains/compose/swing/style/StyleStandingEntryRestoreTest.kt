// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

class StyleStandingEntryRestoreTest {
    @Test
    fun aStandingEntryRedelegatedAfterAReturningEarlierEntryRestoresTheValueHeldBeforeTheChain() = runComposeSwingTest {
        val own = Cell()
        val mine = Cell()
        var declared by mutableStateOf(true)
        var styled by mutableStateOf(true)
        val installing = stylePropertyOf<Cell> { InstallCell(it) }
        val rate = stylePropertyOf<Int> { WriteRate(it) }
        setContent {
            SwingNode(
                factory = { JLabel().also { it.putClientProperty(CELL_KEY, own) } },
                modifier =
                    SwingModifier.styleable {
                        if (styled) {
                            if (declared) installing.provide(mine)
                            rate.provide(250)
                        }
                    },
            )
        }
        assertEquals(250, mine.rate)

        // The earlier entry leaves and returns, so the standing one is undelegated and delegated again to keep the
        // declaration order. It must restore what the cell held before the style wrote it, not the rate it wrote.
        declared = false
        awaitIdle()
        declared = true
        awaitIdle()
        styled = false
        awaitIdle()

        assertEquals(0, mine.rate)
    }
}

private const val CELL_KEY = "cell"

private class Cell(
    var rate: Int = 0,
)

private val JLabel.cell: Cell get() = getClientProperty(CELL_KEY) as Cell

private val RateDescriptor =
    ComponentPropertyDescriptor<JLabel, Int>(
        "cellRate",
        read = { it.cell.rate },
        write = { label, value -> label.cell.rate = value },
    )

/** Replaces the cell the label carries and puts the previous one back when it leaves. */
private data class InstallCell(
    private val cell: Cell,
) : SwingModifier.NodeElement<JLabel, InstallCell.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val restores: RestorePolicy get() = RestorePolicy.None

    override val declaredValues: Map<String, Any?> get() = mapOf("cell" to cell)

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.putClientProperty(CELL_KEY, cell)
    }

    class Node : SwingModifier.ComponentNode<JLabel>() {
        private var previous: Cell? = null

        override fun onAttach() {
            previous = component.cell
        }

        override fun onDetach() {
            component.putClientProperty(CELL_KEY, previous)
        }
    }
}

/** Writes a rate onto the cell the label carries, and answers for the rate that cell held before. */
private data class WriteRate(
    private val rate: Int,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val restores: RestorePolicy get() = RestorePolicy.None

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(RateDescriptor)

    override val declaredValues: Map<String, Any?> get() = mapOf("rate" to rate)

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        node.component.cell.rate = rate
    }
}
