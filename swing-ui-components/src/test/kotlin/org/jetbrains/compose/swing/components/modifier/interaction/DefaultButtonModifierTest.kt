// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.modifier.interaction

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.DisposableHandle
import org.jetbrains.compose.swing.TestRecomposer
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.menu.libraryHierarchyListeners
import org.jetbrains.compose.swing.countTests
import org.jetbrains.compose.swing.fixtures.components.modifier.interaction.DefaultButtonFixture
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.rawSwingTests
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.setContent
import org.junit.jupiter.api.TestFactory
import java.awt.Component
import java.awt.Container
import java.awt.event.HierarchyEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JRootPane
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * End-to-end tests for the `defaultButton` modifier mounted under a real [JRootPane]. They assert the
 * observable wiring - the root pane's default button - that pressing Enter would activate, which a bare
 * `JPanel` test root cannot express because it has no root pane.
 */
class DefaultButtonModifierTest {
    private val rootPane: JRootPane = JRootPane()
    private val root: JComponent = rootPane.contentPane as JComponent

    private suspend fun setContent(
        test: TestRecomposer,
        content: @Composable () -> Unit,
    ): DisposableHandle {
        val handle = root.setContent(parent = test.recomposer, content = content)
        test.awaitIdle()
        return handle
    }

    /** The single button the composition mounted under the root pane's content pane. */
    private fun theButton(from: Component = root): JButton {
        fun find(component: Component): JButton? = when (component) {
            is JButton -> component
            is Container -> component.components.firstNotNullOfOrNull(::find)
            else -> null
        }
        return find(from) ?: error("the composition mounted no button")
    }

    @Test
    fun defaultButtonBecomesRootPaneDefault() = runSwingTest {
        val test = TestRecomposer(this)
        var handle: DisposableHandle? = null
        try {
            handle = setContent(test) { Button("OK", onClick = { }, modifier = SwingModifier.defaultButton()) }
            assertSame(
                theButton(),
                rootPane.defaultButton,
                "the modifier should make the button the root pane default",
            )
        } finally {
            handle?.dispose()
            test.cancel()
        }
    }

    @Test
    fun clearingDefaultButtonReleasesRootPaneDefault() = runSwingTest {
        val test = TestRecomposer(this)
        var handle: DisposableHandle? = null
        try {
            var isDefault by mutableStateOf(true)
            handle =
                setContent(test) {
                    Button("OK", onClick = { }, modifier = SwingModifier.defaultButton(isDefault))
                }
            assertSame(
                theButton(),
                rootPane.defaultButton,
                "the button should start as the root pane default",
            )

            isDefault = false
            test.awaitIdle()
            assertNull(rootPane.defaultButton, "clearing the flag should release the root pane default")
        } finally {
            handle?.dispose()
            test.cancel()
        }
    }

    @Test
    fun removingDefaultButtonModifierReleasesRootPaneDefault() = runSwingTest {
        val test = TestRecomposer(this)
        var handle: DisposableHandle? = null
        try {
            var present by mutableStateOf(true)
            handle =
                setContent(test) {
                    Button(
                        "OK",
                        onClick = { },
                        modifier = if (present) SwingModifier.defaultButton() else SwingModifier,
                    )
                }
            assertSame(
                theButton(),
                rootPane.defaultButton,
                "the button should start as the root pane default",
            )

            present = false
            test.awaitIdle()
            // The element left the chain, so its reset releases the root pane's default button.
            assertNull(rootPane.defaultButton, "removing the modifier should release the root pane default")
        } finally {
            handle?.dispose()
            test.cancel()
        }
    }

    @Test
    fun defaultButtonFollowsTheButtonToAnotherRootPane() = runSwingTest {
        val test = TestRecomposer(this)
        var handle: DisposableHandle? = null
        try {
            val host = JPanel().also(root::add)
            handle =
                host.setContent(parent = test.recomposer) {
                    Button("OK", onClick = { }, modifier = SwingModifier.defaultButton())
                }
            test.awaitIdle()
            val button = theButton()
            assertSame(button, rootPane.defaultButton, "the button should start as the root pane default")

            val otherRootPane = JRootPane()
            root.remove(host)
            otherRootPane.contentPane.add(host)

            assertSame(
                button,
                otherRootPane.defaultButton,
                "the default should follow the button to the root pane it moved to",
            )
            assertNull(rootPane.defaultButton, "the root pane the button left should hold no default")
        } finally {
            handle?.dispose()
            test.cancel()
        }
    }

    @Test
    fun aButtonNotDeclaredDefaultHoldsNoHierarchyListener() = runSwingTest {
        val test = TestRecomposer(this)
        var handle: DisposableHandle? = null
        try {
            var isDefault by mutableStateOf(false)
            handle =
                setContent(test) {
                    Button("OK", onClick = { }, modifier = SwingModifier.defaultButton(isDefault))
                }
            val button = theButton()
            assertEquals(0, button.libraryHierarchyListeners().size, "a false declaration should not listen")

            isDefault = true
            test.awaitIdle()
            assertEquals(1, button.libraryHierarchyListeners().size, "a true declaration should listen once")
            assertSame(button, rootPane.defaultButton, "the button should become the root pane default")

            isDefault = false
            test.awaitIdle()
            assertEquals(0, button.libraryHierarchyListeners().size, "clearing the flag should stop listening")
            assertNull(rootPane.defaultButton, "clearing the flag should release the root pane default")
        } finally {
            handle?.dispose()
            test.cancel()
        }
    }

    @Test
    fun movingAnIntermediatePanelToAnotherRootPaneMovesTheDefault() = runSwingTest {
        val test = TestRecomposer(this)
        var handle: DisposableHandle? = null
        try {
            val host = JPanel().also(root::add)
            handle =
                host.setContent(parent = test.recomposer) {
                    Panel { Button("OK", onClick = { }, modifier = SwingModifier.defaultButton()) }
                }
            test.awaitIdle()
            val button = theButton()
            val panel = button.parent
            assertSame(button, rootPane.defaultButton, "the button should start as the root pane default")

            val otherRootPane = JRootPane()
            otherRootPane.contentPane.add(panel)

            assertSame(
                button,
                otherRootPane.defaultButton,
                "the default should follow the panel to the root pane it moved to",
            )
            assertNull(rootPane.defaultButton, "the root pane the panel left should hold no default")
        } finally {
            handle?.dispose()
            test.cancel()
        }
    }

    @Test
    fun aButtonThatClaimedTheRootPaneKeepsItWhenAnotherButtonStopsBeingDefault() = runSwingTest {
        val test = TestRecomposer(this)
        var handle: DisposableHandle? = null
        try {
            var firstIsDefault by mutableStateOf(true)
            handle =
                setContent(test) {
                    Button("First", onClick = { }, modifier = SwingModifier.defaultButton(firstIsDefault))
                    Button("Second", onClick = { }, modifier = SwingModifier.defaultButton(false))
                }
            val second = JButton()
            rootPane.defaultButton = second

            firstIsDefault = false
            test.awaitIdle()

            assertSame(second, rootPane.defaultButton, "a later claim should survive the first button's release")
        } finally {
            handle?.dispose()
            test.cancel()
        }
    }

    @Test
    fun aHierarchyListenerDisposingTheButtonLeavesNoStaleDefault() = runSwingTest {
        val test = TestRecomposer(this)
        var handle: DisposableHandle? = null
        val thread = Thread.currentThread()
        val previous = thread.uncaughtExceptionHandler
        val reported = mutableListOf<Throwable>()
        thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, failure -> reported += failure }
        try {
            val host = JPanel()
            var isDefault by mutableStateOf(false)
            handle =
                host.setContent(parent = test.recomposer) {
                    Button("OK", onClick = { }, modifier = SwingModifier.defaultButton(isDefault))
                }
            test.awaitIdle()
            theButton(host).addHierarchyListener { event ->
                if (event.changeFlags and HierarchyEvent.PARENT_CHANGED.toLong() != 0L) {
                    handle?.dispose()
                    handle = null
                }
            }
            isDefault = true
            test.awaitIdle()

            root.add(host)
            test.awaitIdle()

            assertEquals(emptyList(), reported, "no failure should reach the uncaught-exception handler")
            assertNull(rootPane.defaultButton, "the disposed button should leave the root pane without a default")
        } finally {
            thread.uncaughtExceptionHandler = previous
            handle?.dispose()
            test.cancel()
        }
    }

    @TestFactory
    fun rawSwing() = DefaultButtonFixture.rawSwingTests()

    @TestFactory
    fun counts() = DefaultButtonFixture.countTests()
}
