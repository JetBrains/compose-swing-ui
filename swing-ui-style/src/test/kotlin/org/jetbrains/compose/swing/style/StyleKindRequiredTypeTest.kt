// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StyleKindRequiredTypeTest {
    @Test
    fun aStyleKindRequiringANarrowerTypeThanTheComponentIsRejectedWithNoPublisher() {
        val kind = SwingStyleKind<ComponentStyleScope, Unit>({ base, _ -> base }, SwingStyle, JLabel::class.java)
        val failure =
            assertFailsWith<IllegalStateException> {
                runComposeSwingTest {
                    setContent {
                        SwingNode(factory = { JPanel() }, modifier = SwingModifier.styleable(kind, SwingStyle))
                    }
                }
            }
        assertTrue("JLabel" in failure.message.orEmpty())
    }
}
