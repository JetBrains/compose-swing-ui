// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.lang.ref.WeakReference
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NestedStyleLookupRetentionTest {
    @Test
    fun aProviderDoesNotRetainTheKeysOfRemovedChildrenThatLookedThemUp() = runComposeSwingTest {
        val keyCount = 5
        var mounted by mutableIntStateOf(0)
        val keys = ArrayList<WeakReference<NestedStyleKey<ProbeScope>>>()
        setContent {
            ProbeContainer(null, { provideNestedStyle(Probes) { ProbeFirst.provide("provided") } }) {
                repeat(mounted) { KeyedChild { key -> keys += WeakReference(key) } }
            }
        }
        awaitIdle()

        mounted = keyCount
        awaitIdle()
        mounted = 0
        awaitIdle()

        assertTrue(keys.size == keyCount, "each child created its own key")
        assertTrue(
            keys.all { isCollected(it) },
            "the provider does not retain the key of a child that was removed after looking it up",
        )
    }

    @Test
    fun aRestyleThatFailsToCreateItsDelegateReleasesItsUnpublishedNestedKey() = runComposeSwingTest {
        var fail by mutableStateOf(false)
        var failedKey: WeakReference<NestedStyleKey<ProbeScope>>? = null
        val failingProperty = stylePropertyOf<Unit> { FailingDelegate }
        val style =
            SwingStyle<ProbeContainerScope> {
                if (fail) {
                    val key = NestedStyleKey<ProbeScope>("Unpublished")
                    failedKey = WeakReference(key)
                    provideNestedStyle(key) { ProbeFirst.provide("unpublished") }
                    failingProperty.provide(Unit)
                }
                provideNestedStyle(Probes) { ProbeFirst.provide("published") }
            }
        setContent {
            ProbeContainer(null, style) { ProbeLeaf("child", SwingStyle, NestedProbe) }
        }
        onProbe("child").assertProperty("published") { first }

        assertFailsWith<IllegalStateException> {
            Snapshot.withMutableSnapshot { fail = true }
            awaitIdle()
        }
        assertTrue(isCollected(checkNotNull(failedKey)), "the failed resolve never published the new key")
        onProbe("child").assertProperty("published") { first }
    }

    @Composable
    private fun KeyedChild(onKey: (NestedStyleKey<ProbeScope>) -> Unit) {
        val kind =
            remember {
                val key = NestedStyleKey<ProbeScope>("Fresh")
                onKey(key)
                probeKind { applyNestedStyle(key) }
            }
        ProbeLeaf(null, SwingStyle, kind)
    }

    /** Whether [reference] is cleared, asking for a collection several times, since one `System.gc()` is a hint. */
    private suspend fun ComposeSwingTest.isCollected(reference: WeakReference<*>): Boolean {
        repeat(20) {
            if (reference.get() == null) return true
            System.gc()
            awaitIdle()
        }
        return reference.get() == null
    }

    private data object FailingDelegate :
        SwingModifier.NodeElement<Component, SwingModifier.ComponentNode<Component>>() {
        override val targetType: Class<Component> get() = Component::class.java

        override fun create(): SwingModifier.ComponentNode<Component> = error("The delegate could not be created")

        override fun update(node: SwingModifier.ComponentNode<Component>) = Unit
    }
}
