// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith

/** How the styles a [SwingNode] declares through `styleable` combine with its own modifier chain. */
class SwingNodeStyleTest {
    @Test
    fun aTrailingStyleOverridesTheCallerModifierAndAnEmptyStyleRestoresIt() = runComposeSwingTest {
        var styled by mutableStateOf(true)
        var callerValue by mutableStateOf("modifier")
        val ownStyle = SwingStyle<ProbeScope> { ProbeFirst.provide("style") }
        setContent {
            SwingNode(
                factory = { StyleProbe() },
                modifier =
                    SwingModifier
                        .property(FirstDescriptor, callerValue)
                        .styleable(PlainProbe, if (styled) ownStyle else SwingStyle),
            )
        }

        onNodeOfType<StyleProbe>().assertProperty("style") { first }
        callerValue = "changed"
        awaitIdle()
        onNodeOfType<StyleProbe>().assertProperty("style") { first }
        styled = false
        awaitIdle()
        onNodeOfType<StyleProbe>().assertProperty("changed") { first }
        styled = true
        awaitIdle()
        onNodeOfType<StyleProbe>().assertProperty("style") { first }
    }

    @Test
    fun aStyleKindWhoseDefaultWritesAPropertyAppliesItWithNoProvider() = runComposeSwingTest {
        val kind = probeKind { ProbeFirst.provide("kind default") }
        setContent {
            SwingNode(factory = { StyleProbe() }, modifier = SwingModifier.styleable(kind, SwingStyle))
        }

        onNodeOfType<StyleProbe>().assertProperty("kind default") { first }
    }

    @Test
    fun aTrailingStyleOverridesAStableEarlierStyleableAndAnEmptyStyleRestoresIt() = runComposeSwingTest {
        var declared by mutableStateOf(false)
        val kind = SwingStyleKind<ComponentStyleScope, Unit>({ base, _ -> base })
        val own = SwingStyle<ComponentStyleScope> { background(Color.RED) }
        val modifier = SwingModifier.styleable { background(Color.BLUE) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier = modifier.styleable(kind, if (declared) own else SwingStyle),
            )
        }

        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
        declared = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }
        declared = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
    }

    @Test
    fun aStyleKindRequiringANarrowerTypeThanTheComponentIsRejectedWithNoPublisher() {
        val kind = SwingStyleKind<ComponentStyleScope, Unit>({ base, _ -> base }, SwingStyle, JLabel::class.java)
        val failure =
            assertFailsWith<IllegalArgumentException> {
                runComposeSwingTest {
                    setContent {
                        SwingNode(factory = { JPanel() }, modifier = SwingModifier.styleable(kind, SwingStyle))
                    }
                }
            }
        assertContains(
            failure.message.orEmpty(),
            "styleable(style) needs a javax.swing.JLabel, but the component is a javax.swing.JPanel",
        )
    }
}
