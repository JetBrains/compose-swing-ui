// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.modifier.appearance.name
import org.jetbrains.compose.swing.modifier.datatransfer.SharedTransferHandler
import org.jetbrains.compose.swing.modifier.datatransfer.clipboard
import org.jetbrains.compose.swing.modifier.datatransfer.draggable
import org.jetbrains.compose.swing.modifier.datatransfer.dropTarget
import org.jetbrains.compose.swing.modifier.datatransfer.onExportDone
import org.jetbrains.compose.swing.modifier.interaction.inputVerifier
import org.jetbrains.compose.swing.modifier.interaction.orderedFocusTraversal
import org.jetbrains.compose.swing.style.TestNodeKind
import org.jetbrains.compose.swing.style.emptyBorder
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.style.toolTip
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Color
import java.awt.Insets
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.TransferHandler
import javax.swing.border.EmptyBorder
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A declaration that writes its component during the apply - a modifier's own write, a property declaration
 * or a style - reports the throw of a property-change listener on the written bean once, with the value
 * already stored by Swing. Every write of a declaration whose listener does not throw lands, and withdrawing
 * the declaration restores the component.
 */
class DirectWriteListenerTest {
    companion object {
        @JvmStatic
        fun directWrites(): List<Arguments> = listOf(
            DirectWrite(
                "inputVerifier",
                failingProperty = "inputVerifier",
                mount = { TextField(state = rememberDocumentState("initial"), modifier = it) },
                writes = listOf(SwingModifier.inputVerifier { true } to { assertNotNull(it.inputVerifier) }),
                restoration =
                    Restoration(
                        snapshot = { },
                        assertRestored = { component, _ -> assertNull(component.inputVerifier) },
                    ),
            ),
            borderWrite(),
            styledBorderWrite(),
            focusTraversalWrite("focusCycleRoot"),
            focusTraversalWrite("focusTraversalPolicyProvider"),
            focusTraversalWrite("focusTraversalPolicy"),
            declaredBackgroundWrite(),
            nameWrite(),
            toolTipWrite(),
            transferWrite("draggable", SwingModifier.draggable(TransferHandler.COPY) { null }),
            transferWrite("dropTarget", SwingModifier.dropTarget(TransferHandler.COPY, onDrop = { true })),
            transferWrite("clipboard", SwingModifier.clipboard(transferable = { null }, onPaste = { true })),
            transferWrite("onExportDone", SwingModifier.onExportDone { _, _ -> }),
        ).map { Arguments.of(it) }

        private fun borderWrite() = DirectWrite(
            "border",
            failingProperty = "border",
            mount = { Label("", modifier = it) },
            writes =
                listOf(
                    SwingModifier.property(TestBorderDescriptor, EmptyBorder(1, 1, 1, 1)) to
                        { assertEquals(Insets(1, 1, 1, 1), it.insets) },
                    SwingModifier.property(TestBorderDescriptor, EmptyBorder(2, 2, 2, 2)) to
                        { assertEquals(Insets(2, 2, 2, 2), it.insets) },
                    SwingModifier.property(TestBorderDescriptor, EmptyBorder(3, 3, 3, 3)) to
                        { assertEquals(Insets(3, 3, 3, 3), it.insets) },
                ),
            restoration =
                Restoration(
                    snapshot = { },
                    assertRestored = { component, _ -> assertNull(component.border) },
                ),
        )

        private fun styledBorderWrite() = DirectWrite(
            "border, style",
            failingProperty = "border",
            mount = { Label("", modifier = it) },
            writes =
                listOf(1, 2, 3).map { size ->
                    SwingModifier.styleable(TestNodeKind) { emptyBorder(size) } to
                        { component: JComponent -> assertEquals(Insets(size, size, size, size), component.insets) }
                },
            restoration =
                Restoration(
                    snapshot = { },
                    assertRestored = { component, _ -> assertNull(component.border) },
                ),
        )

        private fun nameWrite() = DirectWrite(
            "name",
            failingProperty = "name",
            mount = { Label("", modifier = it) },
            writes =
                listOf("declared", "changed", "changed again").map { value ->
                    SwingModifier.name(value) to { component: JComponent -> assertEquals(value, component.name) }
                },
            restoration =
                Restoration(
                    snapshot = { },
                    assertRestored = { component, _ -> assertNull(component.name) },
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

        private fun declaredBackgroundWrite() = DirectWrite(
            "background",
            failingProperty = "background",
            mount = { Label("", modifier = it) },
            writes =
                listOf(Color.RED, Color.BLUE, Color.GREEN).map { color ->
                    SwingModifier.property(ComponentProperties.background, color) to
                        { component: JComponent -> assertEquals(color, component.background) }
                },
            restoration =
                Restoration(
                    snapshot = { it.background to it.isBackgroundSet },
                    assertRestored = { component, (background, wasSet) ->
                        assertEquals(background, component.background)
                        assertEquals(wasSet, component.isBackgroundSet)
                    },
                ),
        )

        private fun transferWrite(
            label: String,
            declared: SwingModifier,
        ) = DirectWrite(
            "transferHandler, $label",
            failingProperty = "transferHandler",
            mount = { TextField(state = rememberDocumentState("initial"), modifier = it) },
            writes = listOf(declared to { assertIs<SharedTransferHandler>(it.transferHandler) }),
            restoration =
                Restoration(
                    snapshot = { it.transferHandler },
                    assertRestored = { component, original -> assertSame(original, component.transferHandler) },
                ),
        )

        /** The one write lands although the listener on [failingProperty] throws. */
        private fun focusTraversalWrite(failingProperty: String) = DirectWrite(
            "orderedFocusTraversal, $failingProperty",
            failingProperty = failingProperty,
            mount = { Panel(modifier = it) {} },
            writes =
                listOf(
                    SwingModifier.orderedFocusTraversal() to {
                        assertTrue((it as JPanel).isFocusCycleRoot)
                        assertTrue(it.isFocusTraversalPolicyProvider)
                        assertTrue(it.isFocusTraversalPolicySet)
                    },
                ),
            restoration =
                Restoration(
                    snapshot = { },
                    assertRestored = { component, _ ->
                        assertEquals(false, (component as JPanel).isFocusCycleRoot)
                        assertEquals(false, component.isFocusTraversalPolicyProvider)
                        assertEquals(false, component.isFocusTraversalPolicySet)
                    },
                ),
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("directWrites")
    fun aPropertyListenerThatThrowsDuringTheWriteIsReportedOnceAndTheValueStands(case: DirectWrite<*>) {
        case.writes.take(2).forEachIndexed { index, (declared, assertDeclared) ->
            runComposeSwingTest {
                val failure = IllegalStateException("the listener throws")
                val listener = mockk<PropertyChangeListener>()
                every { listener.propertyChange(any()) } throws failure
                val previous = case.writes.getOrNull(index - 1)?.first ?: SwingModifier
                var declaration by mutableStateOf(previous)
                setContent { case.mount(declaration) }
                awaitIdle()
                val component = case.target.find(this)
                val bean = case.target.listenerOn(component)
                bean.addPropertyChangeListener(case.failingProperty, listener)
                try {
                    declaration = declared
                    val reported = assertFailsWith<IllegalStateException> { awaitIdle() }

                    // The recomposer's coroutine may recover its stack trace on a copy of the original failure.
                    assertSame(failure, generateSequence<Throwable>(reported) { it.cause }.last())
                    verify(exactly = 1) { listener.propertyChange(any()) }
                    assertDeclared(component)
                } finally {
                    bean.removePropertyChangeListener(case.failingProperty, listener)
                }
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("directWrites")
    fun everyValueAListenedToDeclarationWritesLandsAndWithdrawingItRestoresTheComponent(case: DirectWrite<*>) =
        runComposeSwingTest { assertWritesLandAndWithdrawalRestores(case) }

    private suspend fun <S> ComposeSwingTest.assertWritesLandAndWithdrawalRestores(case: DirectWrite<S>) {
        val listener = mockk<PropertyChangeListener>(relaxed = true)
        var declaration by mutableStateOf<SwingModifier>(SwingModifier)
        setContent { case.mount(declaration) }
        awaitIdle()
        val component = case.target.find(this)
        val original = case.restoration.snapshot(component)
        case.target.listenerOn(component).addPropertyChangeListener(case.failingProperty, listener)

        case.writes.forEach { (declared, assertDeclared) ->
            declaration = declared
            awaitIdle()
            assertDeclared(component)
        }
        verify(atLeast = 1) { listener.propertyChange(any()) }

        declaration = SwingModifier
        awaitIdle()
        case.restoration.assertRestored(component, original)
    }
}
