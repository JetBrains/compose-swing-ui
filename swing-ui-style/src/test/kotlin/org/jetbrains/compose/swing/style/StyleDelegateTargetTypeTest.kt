// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JButton
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Target constraints of a node element a style declares apply as in a modifier, on every update. */
class StyleDelegateTargetTypeTest {
    @Test
    fun aLaterElementOfTheSameClassNamingATypeTheComponentIsNotFailsAtItsUpdate() = runComposeSwingTest {
        var targetsButton by mutableStateOf(false)
        val updates = mutableListOf<String>()
        setContent {
            Label(
                "target",
                style = {
                    val target = if (targetsButton) JButton::class.java else JLabel::class.java
                    Retargeting.provide(TargetTypeElement(target, updates))
                },
            )
        }
        awaitIdle()
        assertEquals(listOf("update"), updates)

        val failure =
            assertFailsWith<IllegalStateException> {
                Snapshot.withMutableSnapshot { targetsButton = true }
                awaitIdle()
            }

        assertEquals(
            "Modifier element TargetTypeElement requires a javax.swing.JButton target, but the component is a " +
                "javax.swing.JLabel",
            failure.message,
        )
        assertEquals(listOf("update"), updates, "the retained node did not run the update of a refused element")
    }

    private data class TargetTypeElement<T : Component>(
        override val targetType: Class<T>,
        val updates: MutableList<String>,
    ) : SwingModifier.NodeElement<T, SwingModifier.ComponentNode<T>>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("targetType" to targetType, "updates" to updates)

        override fun create(): SwingModifier.ComponentNode<T> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<T>) {
            updates += "update"
        }
    }

    private companion object {
        val Retargeting = stylePropertyOf<TargetTypeElement<*>> { it }
    }
}
