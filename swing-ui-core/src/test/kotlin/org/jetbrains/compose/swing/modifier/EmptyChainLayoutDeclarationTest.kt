// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.MeasuringHost
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.mark
import org.jetbrains.compose.swing.node.tagsOf
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

/** A modifier that declares only to the parent keeps the parent's view of the component current. */
class EmptyChainLayoutDeclarationTest {
    @Test
    fun aParentOnlyDeclarationChangesAndLeavesWithoutAnyElementToReconcile() = runComposeSwingTest {
        var step by mutableIntStateOf(0)
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                val modifier =
                    when (step) {
                        0 -> SwingModifier.mark("a")
                        1 -> SwingModifier.mark("b")
                        else -> SwingModifier
                    }
                SwingNode(factory = { JLabel() }, modifier = modifier)
            }
        }
        val host = onNodeOfType<MeasuringHost>().fetch()
        val label = host.components.single()
        assertEquals(listOf("a"), host.recording.tagsOf(label), "declared on attach")

        step = 1
        awaitIdle()
        assertEquals(listOf("b"), host.recording.tagsOf(label), "replaced by another declaration")

        step = 2
        awaitIdle()
        assertEquals(emptyList(), host.recording.tagsOf(label), "withdrawn with the modifier")
    }
}
