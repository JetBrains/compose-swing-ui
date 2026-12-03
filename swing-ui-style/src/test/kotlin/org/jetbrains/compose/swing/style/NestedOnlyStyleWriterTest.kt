// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import kotlin.test.Test

class NestedOnlyStyleWriterTest {
    @Test
    fun aChangedStyleThatOnlyProvidesANestedStyleWritesALaterEqualPropertyAgain() = runComposeSwingTest {
        var shade by mutableStateOf("a")
        setContent {
            val current = shade
            SwingNode(
                factory = { StyleProbe("probe") },
                modifier =
                    SwingModifier
                        .styleable(PlainProbeContainer) {
                            provideNestedStyle(Probes) { ProbeFirst.provide(current) }
                        }.property(SecondDescriptor, "later"),
            )
        }
        awaitIdle()
        onProbe("probe").clearWrites()

        shade = "b"
        awaitIdle()

        onProbe("probe").assertWrites(listOf("second=later"))
    }
}
