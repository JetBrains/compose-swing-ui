// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.core

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.GraphicsEnvironment
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * Behavioral tests for content mounted inside content that names its parent, when the two move to another
 * window together.
 *
 * Every case realizes a real top-level peer, so each skips (reports SKIPPED) on a headless environment.
 */
class SetContentNestedMoveTest {
    @Test
    fun contentMountedInsideContentNamingAWindowKeepsItsCompositionWhenTheyMoveTogether() = runSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val first = realizedFrame()
        val second = realizedFrame()
        try {
            var innerDisposed = false
            val named = soleContentNaming(first) { Label(text = "outer") }
            val inner = JPanel().also { named.panel.add(it) }
            val recorder = CompositionRecorder()
            inner.setContent {
                recorder.Read()
                DisposableEffect(Unit) {
                    onDispose { innerDisposed = true }
                }
                Label(text = "inner")
            }
            awaitUntil("the inner content composes") { labelTexts(inner) == listOf("inner") }
            val composedOnce = recorder.remembered

            second.contentPane.add(named.panel)
            second.pack()
            awaitQueuedTurns()

            assertSame(
                composedOnce,
                recorder.remembered,
                "content inside content naming a window must keep its composition when they move together",
            )
            assertFalse(innerDisposed, "the move must not end the inner content")

            first.dispose()

            awaitUntil("closing the named window ends the content mounted inside the moved content") {
                innerDisposed
            }
        } finally {
            second.dispose()
            first.dispose()
        }
    }

    @Test
    fun closingTheWindowTheyMovedToEndsContentMountedInsideAndLetsTheNamedWindowEndItsRecomposer() = runSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val first = realizedFrame()
        val second = realizedFrame()
        try {
            var innerDisposed = false
            val named = soleContentNaming(first) { Label(text = "outer") }
            val inner = JPanel().also { named.panel.add(it) }
            inner.setContent {
                DisposableEffect(Unit) {
                    onDispose { innerDisposed = true }
                }
                Label(text = "inner")
            }
            awaitUntil("the inner content composes") { labelTexts(inner) == listOf("inner") }

            second.contentPane.add(named.panel)
            second.pack()
            awaitQueuedTurns()

            assertFalse(innerDisposed, "the move must not end the inner content")

            second.dispose()

            awaitUntil("closing the window they moved to ends the inner content") { innerDisposed }
            awaitUntil("closing the window they moved to ends the outer content") {
                labelTexts(named.panel).isEmpty()
            }
            awaitUntil("the emptied named window ends its recomposer") { first.findRecomposer() == null }
        } finally {
            second.dispose()
            first.dispose()
        }
    }

    @Test
    fun contentMountedInsideContentNamingAHostContextOutlivesTheWindowTheyMovedOutOf() = runSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val hostFrame = realizedFrame()
        val first = realizedFrame()
        val second = realizedFrame()
        try {
            val host = hostIn(hostFrame)
            // Gives the first window the recomposer the outer content registers with.
            JPanel().also { first.contentPane.add(it) }.setContent { Label(text = "other") }
            val outer = JPanel().also { first.contentPane.add(it) }
            outer.setContent(parent = host.context) { Label(text = "outer") }
            val inner = JPanel().also { outer.add(it) }
            var text by mutableStateOf("before")
            inner.setContent { Label(text = text) }
            awaitUntil("the inner content composes") { labelTexts(inner) == listOf("before") }

            second.contentPane.add(outer)
            second.pack()
            awaitQueuedTurns()

            first.dispose()
            awaitQueuedTurns()

            assertEquals(listOf("before"), labelTexts(inner), "closing the window they left must not end the content")
            text = "after"
            awaitUntil("the inner content recomposes") { labelTexts(inner) == listOf("after") }
        } finally {
            second.dispose()
            first.dispose()
            hostFrame.dispose()
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2])
    fun contentNestedInsideMovedContentNamingAHostContextKeepsTheLocalsWhenTheyMoveTogether(depth: Int) = runSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val hostFrame = realizedFrame()
        val first = realizedFrame()
        val second = realizedFrame()
        try {
            val host = hostIn(hostFrame)
            // Gives the first window the recomposer the outer content registers with.
            JPanel().also { first.contentPane.add(it) }.setContent { Label(text = "other") }
            val outer = JPanel().also { first.contentPane.add(it) }
            outer.setContent(parent = host.context) { Label(text = "outer") }
            var parent = outer
            repeat(depth - 1) {
                val middle = JPanel()
                parent.add(middle)
                middle.setContent { Label(text = "middle") }
                parent = middle
            }
            val inner = JPanel().also { parent.add(it) }
            val recorder = CompositionRecorder()
            var innerDisposed = false
            inner.setContent {
                recorder.Read()
                DisposableEffect(Unit) {
                    onDispose { innerDisposed = true }
                }
                Label(text = "inner")
            }
            awaitUntil("the inner content composes") { labelTexts(inner) == listOf("inner") }
            val composedOnce = recorder.remembered
            assertEquals("from-host", recorder.greeting, "inner content must read the host's locals before the move")

            second.contentPane.add(outer)
            second.pack()
            awaitQueuedTurns()

            if (depth == 1) {
                assertFalse(innerDisposed, "the move must not end the inner content")
                assertSame(
                    composedOnce,
                    recorder.remembered,
                    "content nested inside content that names a host context must keep its composition when they move",
                )
            }
            assertEquals(
                "from-host",
                recorder.greeting,
                "content nested inside content that names a host context must keep the host's locals when they move",
            )
        } finally {
            second.dispose()
            first.dispose()
            hostFrame.dispose()
        }
    }

    @Test
    fun closingANamedWindowLeavesContentMovedOutOfTheMovedContentWithinAnotherWindow() = runSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val first = realizedFrame()
        val second = realizedFrame()
        try {
            var text by mutableStateOf("before")
            val named = soleContentNaming(first) { Label(text = "moved") }
            second.contentPane.add(named.panel)
            awaitQueuedTurns()
            val inner = JPanel().also { named.panel.add(it) }
            inner.setContent { Label(text = text) }
            awaitUntil("the inner content composes") { labelTexts(inner) == listOf("before") }

            second.contentPane.add(inner)
            awaitQueuedTurns()
            first.dispose()
            awaitQueuedTurns()
            text = "after"

            awaitUntil("the content standing in the other window still recomposes") {
                labelTexts(inner) == listOf("after")
            }
        } finally {
            second.dispose()
            first.dispose()
        }
    }

    @Test
    fun nestedContentRejoinsAfterItsEnclosingPanelMovesOffTheNamedRecomposer() = runSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val first = realizedFrame()
        val second = realizedFrame()
        try {
            first.setContent { Label(text = "first") }
            val namedRecomposer = assertNotNull(first.findRecomposer())
            childOf(second).setContent { Label(text = "second") }
            val secondRecomposer = assertNotNull(second.findRecomposer())
            val named = childOf(second)
            named.setContent(parent = namedRecomposer) { Label(text = "named") }
            val moved = JPanel().also { named.add(it) }
            moved.setContent { Label(text = "moved") }
            val inner = JPanel().also { moved.add(it) }
            var text by mutableStateOf("before")
            inner.setContent { Label(text = text) }
            assertSame(namedRecomposer, inner.findRecomposer())
            assertEquals(listOf("before"), labelTexts(inner))

            second.contentPane.add(moved)
            first.dispose()
            awaitUntil("closing the first window disposes the content still naming it") { labelTexts(named).isEmpty() }

            text = "after"
            awaitUntil("the inner content still recomposes in the second window") {
                labelTexts(inner) == listOf("after")
            }
            assertSame(secondRecomposer, moved.findRecomposer())
            assertSame(secondRecomposer, inner.findRecomposer())
        } finally {
            second.dispose()
            first.dispose()
        }
    }

    @Test
    fun contentMovedOutOfANamedParentStartsItsWindowsFirstRecomposer() = runSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val first = realizedFrame()
        val second = realizedFrame()
        try {
            first.setContent { Label(text = "first") }
            val namedRecomposer = assertNotNull(first.findRecomposer())
            val named = childOf(second)
            named.setContent(parent = namedRecomposer) { Label(text = "named") }
            val moved = JPanel().also { named.add(it) }
            var text by mutableStateOf("before")
            moved.setContent { Label(text = text) }
            assertSame(namedRecomposer, moved.findRecomposer())
            assertEquals(listOf("before"), labelTexts(moved))
            assertNull(second.findRecomposer())

            second.contentPane.add(moved)
            first.dispose()
            awaitUntil("closing the first window disposes the content still naming it") { labelTexts(named).isEmpty() }

            text = "after"
            awaitUntil("the moved content recomposes on its own window") {
                labelTexts(moved) == listOf("after")
            }
            assertSame(assertNotNull(second.findRecomposer()), moved.findRecomposer())
        } finally {
            second.dispose()
            first.dispose()
        }
    }
}
