// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import kotlin.test.Test

/** How the styles a [SwingNode] declares through `styleable` combine with its own modifier. */
class SwingNodeStyleTest {
    @Test
    fun aStyleKindWhoseDefaultWritesAPropertyAppliesItWithNoProvider() = runComposeSwingTest {
        val kind = probeKind { ProbeFirst.provide("kind default") }
        setContent {
            SwingNode(factory = { StyleProbe() }, modifier = SwingModifier.styleable(kind, SwingStyle))
        }

        onNodeOfType<StyleProbe>().assertProperty("kind default") { first }
    }
}
