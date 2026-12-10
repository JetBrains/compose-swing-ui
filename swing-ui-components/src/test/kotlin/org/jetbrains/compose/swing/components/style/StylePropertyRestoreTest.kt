// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.style.RemovalOrder
import org.jetbrains.compose.swing.style.TestTextNodeKind
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import javax.swing.JTextField
import javax.swing.text.Caret
import javax.swing.text.DefaultCaret

class StylePropertyRestoreTest {
    @ParameterizedTest(name = "{0}, {1}, {2}")
    @MethodSource("caretOverlaps")
    fun caretPropertiesShareModifierAndStyleBaseline(
        property: CaretPropertyCase,
        replacement: CaretReplacement,
        order: RemovalOrder,
    ) = runComposeSwingTest {
        CaretOverlap(this, property, replacement, ordinaryModifier = false).verify(order)
    }

    @ParameterizedTest(name = "{0}, {1}, {2}")
    @MethodSource("caretOverlaps")
    fun customPropertiesShareModifierAndStyleBaseline(
        property: CaretPropertyCase,
        replacement: CaretReplacement,
        order: RemovalOrder,
    ) = runComposeSwingTest {
        CaretOverlap(this, property, replacement, ordinaryModifier = true).verify(order)
    }

    private class CaretOverlap(
        private val test: ComposeSwingTest,
        private val property: CaretPropertyCase,
        private val replacement: CaretReplacement,
        private val ordinaryModifier: Boolean,
    ) {
        private val declaredCaret = DefaultCaret()
        private val freshCaretValue = property.readCaret(declaredCaret)
        private var modifierValue: Int? by mutableStateOf(null)
        private var styleValue: Int? by mutableStateOf(null)

        suspend fun verify(order: RemovalOrder) {
            test.setContent {
                val currentStyleValue = styleValue
                TextField(
                    rememberDocumentState("selection"),
                    modifier = SwingModifier.caretModifier(),
                    style = {
                        currentStyleValue?.let {
                            property.declare(this, it)
                            if (replacement == CaretReplacement.Declaration) caret(declaredCaret)
                        }
                    },
                )
            }

            val field = test.onNodeOfType<JTextField>()
            val original = field.fetch().caret
            val baseline = property.readCaret(original)
            if (ordinaryModifier) field.assertProperty(property.read(JTextField()), actual = property.read)

            attach(field, styleFirst = false)
            assertAndWithdraw(field, order, original, baseline)

            attach(field, styleFirst = true)
            assertAndWithdraw(field, order, original, baseline)
        }

        private fun SwingModifier.caretModifier(): SwingModifier = if (ordinaryModifier) {
            modifierValue?.let { then(property.element(it)) } ?: this
        } else {
            styleable(TestTextNodeKind) {
                modifierValue?.let { property.declare(this, it) }
            }
        }

        private suspend fun attach(
            field: SwingNodeInteraction<JTextField>,
            styleFirst: Boolean,
        ) {
            when {
                styleFirst -> {
                    styleValue = property.styleValue
                    test.awaitIdle()
                }

                !ordinaryModifier -> {
                    modifierValue = property.modifierValue
                    test.awaitIdle()
                    field.assertProperty(property.modifierValue, actual = property.read)
                }
            }
            styleValue = property.styleValue
            modifierValue = property.modifierValue
            test.awaitIdle()
        }

        private suspend fun assertAndWithdraw(
            field: SwingNodeInteraction<JTextField>,
            order: RemovalOrder,
            original: Caret,
            baseline: Int,
        ) {
            val kept = assertReplacement(field)
            if (order != RemovalOrder.StyleWithdrawnFirst) {
                modifierValue = if (order == RemovalOrder.ModifierRemovedFirst) null else property.changedModifierValue
                test.awaitIdle()
                field.assertProperty(kept, actual = property.read)
            }
            styleValue = null
            test.awaitIdle()
            field.assertProperty(modifierValue ?: baseline, actual = property.read)
            if (replacement == CaretReplacement.Declaration) field.assertProperty(true) { caret === original }

            modifierValue = null
            test.awaitIdle()
            field.assertProperty(baseline, actual = property.read)
            if (replacement == CaretReplacement.Declaration) field.assertProperty(true) { caret === original }
        }

        private suspend fun assertReplacement(field: SwingNodeInteraction<JTextField>): Int {
            val visible = property.styleValue
            field.assertProperty(visible, actual = property.read)
            if (replacement == CaretReplacement.None) return visible

            val view = field.fetch()
            val leaving = view.caret
            if (replacement == CaretReplacement.Declaration) field.assertProperty(true) { caret === declaredCaret }
            replacement.replace(view)
            test.awaitIdle()

            val declarationReapplied =
                replacement == CaretReplacement.UiReinstall || replacement == CaretReplacement.Declaration
            val expected = if (declarationReapplied) property.styleValue else freshCaretValue
            field.assertProperty(expected, actual = property.read)
            if (replacement == CaretReplacement.Declaration) {
                field.assertProperty(true) { caret === declaredCaret }
            } else {
                field.assertProperty(true) { caret !== leaving }
            }
            return if (ordinaryModifier && replacement != CaretReplacement.Declaration) {
                styleValue = property.changedModifierValue
                test.awaitIdle()
                styleValue = property.styleValue
                test.awaitIdle()
                field.assertProperty(visible, actual = property.read)
                visible
            } else {
                expected
            }
        }
    }

    companion object {
        @JvmStatic
        fun caretOverlaps(): List<Arguments> = CaretPropertyCase.entries.flatMap { property ->
            CaretReplacement.entries.flatMap { replacement ->
                RemovalOrder.entries.map { order -> Arguments.of(property, replacement, order) }
            }
        }
    }
}

enum class CaretReplacement {
    None,
    Direct,
    ThroughNull,
    UiReinstall,
    Declaration,
    ;

    internal fun replace(field: JTextField) {
        when (this) {
            None -> {
                return
            }

            Direct -> {
                field.caret = DefaultCaret()
            }

            ThroughNull -> {
                field.caret = null
                field.caret = DefaultCaret()
            }

            UiReinstall, Declaration -> {
                field.updateUI()
            }
        }
    }
}

enum class CaretPropertyCase(
    internal val modifierValue: Int,
    internal val changedModifierValue: Int,
    internal val styleValue: Int,
    internal val readCaret: (Caret) -> Int,
    internal val element: (Int) -> SwingModifier,
    internal val declare: TextStyleScope.(Int) -> Unit,
) {
    BlinkRate(0, 123, 456, { it.blinkRate }, ::CaretBlinkRateElement, TextStyleScope::caretBlinkRate),
    UpdatePolicy(
        DefaultCaret.NEVER_UPDATE,
        DefaultCaret.UPDATE_WHEN_ON_EDT,
        DefaultCaret.ALWAYS_UPDATE,
        { (it as DefaultCaret).updatePolicy },
        ::CaretUpdatePolicyElement,
        TextStyleScope::caretUpdatePolicy,
    ),
    ;

    internal val read: JTextField.() -> Int = { readCaret(caret) }
}
