// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.SideEffect
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.layout.layoutConstraint
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.BorderLayout
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal val FillingBox: ContainerContent = {
    Box(modifier = SwingModifier.placed()) { Leaf(LeafPlacement.FillWidth) }
}

class PreferencesAtWidthFixtureTest {
    @Test
    fun theWidthSettingBorderSlotsAppendTheirRawConstraint() =
        runComposeSwingTest {
            val regions = mapOf("BorderLayout NORTH" to BorderLayout.NORTH, "BorderLayout SOUTH" to BorderLayout.SOUTH)
            val checked = mutableSetOf<String>()
            setContent {
                for ((name, region) in regions) {
                    PreferenceSlots.getValue(name)(320) {
                        val chain = SwingModifier.testTag("initial")
                        val placed = chain.placed()
                        SideEffect {
                            assertEquals(chain.layoutConstraint(region), placed)
                            checked += region
                        }
                    }
                }
            }
            awaitIdle()
            assertEquals(regions.values.toSet(), checked)
        }

    @Test
    fun aTextAreaGivenTwoWidthsWithinOneEventIsReported() {
        val leaf =
            mapOf<String, StockLeaf>(
                "HalfWidthFirstPanel" to {
                    SwingNode(factory = ::HalfWidthFirstPanel, modifier = SwingModifier.placed())
                },
            )
        val failure =
            assertFailsWith<AssertionError> {
                assertPreferencesSettle(mapOf("Box" to FillingBox), slots = mapOf("BorderLayout NORTH" to leaf))
            }
        assertContains(failure.message.orEmpty(), "JTextArea is given another width")
    }

    @Test
    fun aSlotNameOutsideThePreferenceSlotsFails() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                assertPreferencesSettle(
                    mapOf("Box" to FillingBox),
                    slots = mapOf("BorderLayout North" to DefaultLeaves),
                )
            }
        assertContains(failure.message.orEmpty(), "BorderLayout North")
    }
}

private class HalfWidthFirstPanel : JPanel(BorderLayout()) {
    init {
        add(ResizeCountingTextArea())
    }

    override fun doLayout() {
        getComponent(0).setSize(width / 2, height)
        super.doLayout()
    }
}
