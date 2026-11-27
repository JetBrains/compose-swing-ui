// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.componentOrientation
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.BorderLayout
import java.awt.ComponentOrientation
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Flipping a [BorderLayout]-backed container between left-to-right and right-to-left through
 * [componentOrientation] must request a relayout, or its orientation-aware `LINE_START`/`LINE_END`
 * children keep the edges they were last laid out on and the change is invisible.
 *
 * The change is driven through the public API ([SwingNode] plus a style, applied again when the
 * orientation state it reads changes), and the following is observed off-screen: that the
 * container's `revalidate()` was called - counted by a [JPanel] subclass, since Swing's own relayout
 * plumbing is inert without a peer - and that the children then swapped horizontal edges.
 */
class LayoutOrientationTest {
    /** A [BorderLayout] panel that counts how many times a relayout was requested on it. */
    private class RevalidateCountingPanel(
        private val revalidateCount: AtomicInteger?,
    ) : JPanel(BorderLayout()) {
        override fun revalidate() {
            // Guard against super-constructor calls that run before the constructor parameter binds
            // (it is null on the JVM until super() returns).
            revalidateCount?.incrementAndGet()
            super.revalidate()
        }
    }

    @Test
    fun togglingComponentOrientationRequestsRelayoutAndSwapsLineStartLineEndEdges() = runComposeSwingTest {
        var rtl by mutableStateOf(false)
        val revalidateCount = AtomicInteger(0)

        setContent {
            SwingNode(
                factory = {
                    RevalidateCountingPanel(revalidateCount).also {
                        it.add(JLabel("leading").apply { name = "leading" }, BorderLayout.LINE_START)
                        it.add(JLabel("trailing").apply { name = "trailing" }, BorderLayout.LINE_END)
                    }
                },
                modifier =
                    SwingModifier.styleable {
                        componentOrientation(
                            if (rtl) ComponentOrientation.RIGHT_TO_LEFT else ComponentOrientation.LEFT_TO_RIGHT,
                        )
                    },
            )
        }

        val panel = onNodeOfType<RevalidateCountingPanel>()
        panel.assertProperty(true, "Under LTR, LINE_START should sit left of LINE_END.") {
            components.single { it.name == "leading" }.x < components.single { it.name == "trailing" }.x
        }

        // Flip orientation through state; the style is applied again with the new value.
        val countBeforeToggle = revalidateCount.get()
        rtl = true
        awaitIdle()
        val countAfterToggle = revalidateCount.get()

        assertTrue(
            countAfterToggle > countBeforeToggle,
            "Toggling componentOrientation must request a relayout (revalidate). " +
                "Count before=$countBeforeToggle after=$countAfterToggle - the container was " +
                "never invalidated, so a reactive RTL change would not re-lay-out.",
        )

        panel.assertProperty(true, "After toggling to RTL, LINE_START should sit right of LINE_END.") {
            components.single { it.name == "leading" }.x > components.single { it.name == "trailing" }.x
        }
    }
}
