// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.DirectWrite
import org.jetbrains.compose.swing.modifier.Restoration
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.assertAPropertyListenerThatThrowsIsReportedAndALaterChangeStillApplies
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Insets
import javax.swing.JComponent
import javax.swing.JLabel
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A style that writes its component during the apply reports the throw of a property-change listener on the
 * written bean instead of ending the apply, and the write that withdraws it afterwards still lands.
 */
class DirectWriteListenerStyleTest {
    companion object {
        @JvmStatic
        fun directWrites(): List<Arguments> = listOf(borderWrite(), toolTipWrite()).map { Arguments.of(it) }

        private fun borderWrite() = DirectWrite(
            "border",
            failingProperty = "border",
            mount = { Label("", modifier = it) },
            writes =
                listOf(
                    SwingModifier then BorderElement(BorderSpec.Empty(1, 1, 1, 1)) to
                        { assertEquals(Insets(1, 1, 1, 1), it.insets) },
                    SwingModifier then BorderElement(BorderSpec.Empty(2, 2, 2, 2)) to
                        { assertEquals(Insets(2, 2, 2, 2), it.insets) },
                    SwingModifier then BorderElement(BorderSpec.Empty(3, 3, 3, 3)) to
                        { assertEquals(Insets(3, 3, 3, 3), it.insets) },
                ),
            restoration =
                Restoration(
                    snapshot = { },
                    assertRestored = { component, _ -> assertNull(component.border) },
                ),
        )

        private fun toolTipWrite() = DirectWrite(
            "toolTip",
            failingProperty = "ToolTipText",
            mount = { Label("", modifier = it) },
            writes =
                listOf("declared", "changed", "changed again").map { text ->
                    SwingModifier.styleable(TestNodeKind) { toolTip(text) } to
                        { component: JComponent -> assertEquals(text, (component as JLabel).toolTipText) }
                },
            restoration =
                Restoration(
                    snapshot = { },
                    assertRestored = { component, _ -> assertNull((component as JLabel).toolTipText) },
                ),
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("directWrites")
    fun aPropertyListenerThatThrowsDuringTheWriteIsReportedAndALaterChangeStillApplies(case: DirectWrite<*>) =
        runComposeSwingTest { assertAPropertyListenerThatThrowsIsReportedAndALaterChangeStillApplies(case) }
}
