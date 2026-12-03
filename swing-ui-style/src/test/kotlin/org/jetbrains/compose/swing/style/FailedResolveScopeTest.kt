// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The scope a restyle keeps for the next one. */
class FailedResolveScopeTest {
    @Test
    fun aResolveWhoseDelegateFailsLeavesNoScopeForTheNextRestyle() = runComposeSwingTest {
        var mode by mutableIntStateOf(0)
        val scopesBuilt = mutableListOf<ComponentStyleScope>()
        val state = Any()
        val kind =
            SwingStyleKind<ComponentStyleScope, Any>({ base, _ ->
                scopesBuilt += base
                base
            })
        setContent {
            val style =
                remember {
                    SwingStyle<ComponentStyleScope> {
                        when (mode) {
                            1 -> error("The style failed")
                            2 -> FailingProperty.provide(Unit)
                        }
                    }
                }
            SwingNode(
                factory = { StyleProbe() },
                modifier = SwingModifier.styleable(kind, state, style),
                update = { set("probe") { this.name = it } },
            )
        }
        awaitIdle()

        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { mode = 1 }
            awaitIdle()
        }
        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { mode = 2 }
            awaitIdle()
        }
        val builtBeforeRetry = scopesBuilt.size
        Snapshot.withMutableSnapshot { mode = 0 }
        awaitIdle()

        assertEquals(
            builtBeforeRetry + 1,
            scopesBuilt.size,
            "the scope of the resolve whose delegate failed is not reused",
        )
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
