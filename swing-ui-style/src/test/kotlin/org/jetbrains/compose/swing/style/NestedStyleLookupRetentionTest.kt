// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.lang.management.ManagementFactory
import java.lang.ref.WeakReference
import javax.management.ObjectName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NestedStyleLookupRetentionTest {
    @Test
    fun aProviderDoesNotRetainTheKeysOfRemovedChildrenThatLookedThemUp() = runComposeSwingTest {
        var mounted by mutableIntStateOf(0)
        val keys = ArrayList<WeakReference<NestedStyleKey<ProbeScope>>>()
        setContent {
            ProbeContainer(null, style = { provideNestedStyle(Probes) { ProbeFirst.provide("provided") } }) {
                repeat(mounted) { KeyedChild { key -> keys += WeakReference(key) } }
            }
        }
        awaitIdle()

        mounted = 5
        awaitIdle()
        mounted = 0
        awaitIdle()

        assertEquals(5, keys.size)
        val server = ManagementFactory.getPlatformMBeanServer()
        val diagnostics = ObjectName("com.sun.management:type=DiagnosticCommand")
        val fullCollector =
            ManagementFactory.getGarbageCollectorMXBeans().firstOrNull {
                it.name in setOf("G1 Old Generation", "MarkSweepCompact", "PS MarkSweep")
            }
        assumeTrue(server.isRegistered(diagnostics) && fullCollector != null, "A verifiable full GC is required")
        val collector = checkNotNull(fullCollector)
        val collections = collector.collectionCount
        // The live-object histogram requests a full collection.
        server.invoke(
            diagnostics,
            "gcClassHistogram",
            arrayOf(emptyArray<String>()),
            arrayOf("[Ljava.lang.String;"),
        )
        assumeTrue(collector.collectionCount > collections, "The JVM did not run a full GC")
        assertTrue(
            keys.all { it.get() == null },
            "the provider does not retain the key of a child that was removed after looking it up",
        )
    }

    @Composable
    private fun KeyedChild(onKey: (NestedStyleKey<ProbeScope>) -> Unit) {
        val kind =
            remember {
                val key = NestedStyleKey<ProbeScope>("Fresh")
                onKey(key)
                probeKind { applyNestedStyle(key) }
            }
        ProbeLeaf(null, style = SwingStyle, kind = kind)
    }
}
