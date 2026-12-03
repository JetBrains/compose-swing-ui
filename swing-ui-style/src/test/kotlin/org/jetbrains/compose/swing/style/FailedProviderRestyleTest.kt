// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** What descendants see of a provider whose restyle fails. */
class FailedProviderRestyleTest {
    @Test
    fun aProviderWhoseRestyleFailsLeavesItsDescendantsOnTheLastSuccessfulPublication() = runComposeSwingTest {
        var failing by mutableStateOf(false)
        setContent {
            Panel(
                style = {
                    if (failing) {
                        provideNestedStyle(AllComponents) { enabled(false) }
                        FailingProperty.provide(Unit)
                    }
                },
            ) {
                Label("label")
            }
        }
        awaitIdle()
        onNodeWithText("label").assertProperty(true) { isEnabled }

        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { failing = true }
            awaitIdle()
        }

        onNodeWithText("label").assertProperty(true, "the failed resolve published nothing") { isEnabled }
    }

    @Test
    fun aProviderWhoseLayoutUpdateFailsPublishesNothingToItsDescendants() = runComposeSwingTest {
        var failing by mutableStateOf(false)
        var tick by mutableStateOf(0)
        val failingInset = stylePropertyOf<Int> { Inset(it) { error("The layout update failed") } }
        setContent {
            SwingNode(factory = { JPanel(InsetLayout()) }) {
                Panel(
                    style = {
                        if (failing) {
                            provideNestedStyle(AllComponents) { enabled(false) }
                            failingInset.provide(1)
                        }
                    },
                ) {
                    Label("label", style = { if (tick > 0) toolTip("restyled") })
                }
            }
        }
        awaitIdle()
        onNodeWithText("label").assertProperty(true) { isEnabled }

        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { failing = true }
            awaitIdle()
        }
        onNodeWithText("label").assertProperty(true, "the failed layout update published nothing") { isEnabled }

        tick = 1
        awaitIdle()
        onNodeWithText("label").assertProperty(true, "the next resolve of the label sees no published style") {
            isEnabled
        }
    }

    private class Failing : SwingModifier.NodeElement<Component, Failing.Node>() {
        override val targetType: Class<Component> get() = Component::class.java

        override val key: Any get() = "failing"

        override val name: String get() = "failing"

        override fun create(): Node = Node()

        override fun update(node: Node): Unit = error("The custom element failed")

        override fun equals(other: Any?): Boolean = other is Failing

        override fun hashCode(): Int = 1

        class Node : SwingModifier.ComponentNode<Component>()
    }

    private companion object {
        val FailingProperty = stylePropertyOf<Unit> { Failing() }
    }
}
