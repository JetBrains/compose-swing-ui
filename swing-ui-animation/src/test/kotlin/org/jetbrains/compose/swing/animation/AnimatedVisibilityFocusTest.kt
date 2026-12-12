// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.animation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.foundation.layout.Row
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.window.Window
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import java.awt.DefaultKeyboardFocusManager
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.event.FocusEvent
import javax.swing.JTextField
import kotlin.test.assertEquals

private class FocusRecordingField : JTextField() {
    val requests = ArrayList<FocusEvent.Cause>()
    var transferCount = 0
        private set

    override fun requestFocusInWindow(cause: FocusEvent.Cause): Boolean {
        requests += cause
        return true
    }

    override fun transferFocus() {
        transferCount++
    }
}

/** Runs [block] while the keyboard focus manager reports [owner] as the focus owner, without asking for focus. */
private inline fun reportingFocusOwner(
    owner: Component,
    block: () -> Unit,
) {
    val standing = KeyboardFocusManager.getCurrentKeyboardFocusManager()
    KeyboardFocusManager.setCurrentKeyboardFocusManager(
        object : DefaultKeyboardFocusManager() {
            override fun getFocusOwner(): Component = owner
        },
    )
    try {
        block()
    } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(standing)
    }
}

private const val FOCUS_WINDOW = "exit-focus-owner"

@Composable
private fun TwoTextFields(modifier: SwingModifier = SwingModifier) {
    Row(modifier = modifier) {
        TextField(
            state = rememberDocumentState(""),
            modifier = SwingModifier.testTag("first"),
        )
        TextField(
            state = rememberDocumentState(""),
            modifier = SwingModifier.testTag("second"),
        )
    }
}

class AnimatedVisibilityFocusTest {
    @ParameterizedTest(name = "focus starts inside exiting content: {0}")
    @ValueSource(booleans = [true, false])
    fun `the exit moves focus only if the exiting content owns it`(focusInside: Boolean) =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            var visible by mutableStateOf(true)
            setContent {
                Window(onCloseRequest = {}, title = FOCUS_WINDOW) {
                    Panel(PanelLayout.Flow()) {
                        SwingNode(
                            factory = { FocusRecordingField() },
                            modifier = SwingModifier.testTag("before"),
                        )
                        AnimatedVisibility(
                            visible = visible,
                            enter = EnterTransition.None,
                            exit = fadeOut(animationSpec = tween(160)),
                        ) {
                            TwoTextFields()
                        }
                        SwingNode(
                            factory = { FocusRecordingField() },
                            modifier = SwingModifier.testTag("after"),
                        )
                    }
                }
            }
            awaitIdle()
            val window = onWindowWithTitle(FOCUS_WINDOW)
            val first = window.onNodeWithTag("first").fetch()
            val before = window.onNodeWithTag("before").fetch<FocusRecordingField>()
            val owner = if (focusInside) first else before
            val after = window.onNodeWithTag("after").fetch<FocusRecordingField>()
            val root = first.focusCycleRootAncestor
            window.onNodeWithTag("second").assertProperty(
                true,
                "precondition: a tab from the first field lands inside the content",
            ) {
                root.focusTraversalPolicy.getComponentAfter(root, first) === this
            }
            after.requests.clear()
            val transfersBeforeExit = before.transferCount

            mainClock.autoAdvance = false
            reportingFocusOwner(owner) {
                visible = false
                mainClock.advanceTimeByFrame()
            }

            assertEquals(
                if (focusInside) listOf(FocusEvent.Cause.TRAVERSAL_FORWARD) else emptyList(),
                after.requests,
            )
            if (!focusInside) {
                assertEquals(transfersBeforeExit, before.transferCount, "the outside focus owner passed focus on")
            }
        }
}
