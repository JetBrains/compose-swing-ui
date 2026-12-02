// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.interaction.FocusRequester
import org.jetbrains.compose.swing.modifier.interaction.focusRequester
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.attachedChild
import org.jetbrains.compose.swing.style.TestLabelKind
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a chain, a style and the catalog do with a second declaration of an element that allows one value. */
class RedeclarationTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("refusals")
    fun aSecondDifferentDeclarationIsRefused(
        case: String,
        modifier: SwingModifier,
    ) = runComposeSwingTest {
        val error =
            assertFailsWith<IllegalStateException>(case) {
                setContent { Label("x", modifier = modifier) }
                awaitIdle()
            }

        assertConflictNames(error)
    }

    @Test
    fun twoBindingsOfOneKindAreRefusedWhereTheyReplaceTwoOfDifferentKinds() {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, JLabel())
        val value = Any()
        val otherAttach: (Any, JLabel) -> Unit = { _, _ -> check(true) }
        child.applyModifierDiff(
            SwingModifier
                .binding(JLabel::class.java, KEY, value, NoAttach, NoDetach)
                .binding(JLabel::class.java, KEY, value, otherAttach, NoDetach),
        )

        val error =
            assertFailsWith<IllegalStateException> {
                child.applyModifierDiff(
                    SwingModifier
                        .binding(JLabel::class.java, KEY, Any(), NoAttach, NoDetach)
                        .binding(JLabel::class.java, KEY, Any(), NoAttach, NoDetach),
                )
            }

        assertTrue("declared twice" in error.message.orEmpty(), "the error says why: ${error.message}")
        owner.dispose()
    }

    @Test
    fun aSecondDifferentFocusRequesterIsRefused() = runComposeSwingTest {
        val modifier = SwingModifier.focusRequester(FocusRequester()).focusRequester(FocusRequester())
        val error =
            assertFailsWith<IllegalStateException> {
                setContent {
                    Label("x", modifier = modifier)
                }
                awaitIdle()
            }

        assertTrue("focusRequester" in error.message.orEmpty(), "the error names the declaration: ${error.message}")
        assertTrue("declared twice" in error.message.orEmpty(), "the error says why: ${error.message}")
    }

    @Test
    fun removingAnEqualFocusRequesterLeavesTheTargetBoundUntilTheLastDeclarationLeaves() = runComposeSwingTest {
        val requester = FocusRequester()
        var declarations by mutableStateOf(2)
        setContent {
            val modifier =
                when (declarations) {
                    2 -> SwingModifier.focusRequester(requester).focusRequester(requester)
                    1 -> SwingModifier.focusRequester(requester)
                    else -> SwingModifier
                }
            SwingNode(factory = { FocusTarget() }, modifier = modifier)
        }
        assertTrue(requester.requestFocus())

        declarations = 1
        awaitIdle()
        assertTrue(requester.requestFocus())

        declarations = 0
        awaitIdle()
        assertFalse(requester.requestFocus())
    }

    private class FocusTarget : JLabel() {
        override fun requestFocusInWindow(): Boolean = true
    }

    @Test
    fun aChainAndAStyleChangingFromAToBInOnePassSettleAtB() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            Label(
                "x",
                modifier =
                    SwingModifier.then(Value(KEY, value)).styleable(TestLabelKind) { OneValueProperty.provide(value) },
            )
        }
        awaitIdle()
        value = "b"
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("b") { getClientProperty(KEY) }
    }

    @Test
    fun aConflictAPassClearsBeforeTheCompositionSettlesIsNotReported() = runComposeSwingTest {
        var chain by mutableStateOf("a")
        var style by mutableStateOf("a")
        setContent {
            SideEffect { if (style != chain) style = chain }
            Label(
                "x",
                modifier =
                    SwingModifier.then(Value(KEY, chain)).styleable(TestLabelKind) { OneValueProperty.provide(style) },
            )
        }
        awaitIdle()
        chain = "b"
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("b") { getClientProperty(KEY) }
    }

    @Test
    fun equalDeclarationsInOneModifierAndOneStyleKeepTheirValue() = runComposeSwingTest {
        val writes = mutableListOf<Any?>()
        val counted =
            ComponentPropertyDescriptor<JLabel, Any?>(
                "countedValue",
                read = { it.getClientProperty("countedValue") },
                write = { label, value ->
                    writes += value
                    label.putClientProperty("countedValue", value)
                },
            )
        val countedProperty = stylePropertyOf(counted)
        setContent {
            Label(
                "x",
                modifier =
                    SwingModifier
                        .then(Value(KEY, "a"))
                        .then(Value(KEY, "a"))
                        .property(counted, "d")
                        .property(counted, "d")
                        .styleable(TestLabelKind) {
                            OtherValueProperty.provide("c")
                            OtherValueProperty.provide("c")
                            countedProperty.provide("d")
                            countedProperty.provide("d")
                        },
            )
        }
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty("c") { getClientProperty(OTHER) }
        onNodeOfType<JLabel>().assertProperty("d") { getClientProperty("countedValue") }
        assertEquals(listOf<Any?>("d"), writes)
    }

    private fun assertConflictNames(error: IllegalStateException) {
        assertEquals(
            "$KEY is declared twice on this component with different values; a component holds one: " +
                "declare it once.",
            error.message,
        )
    }

    private class Value(
        private val slot: String,
        private val value: String,
    ) : SwingModifier.NodeElement<JLabel, Value.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java

        override val key: Any get() = slot

        override val name: String get() = KEY

        override val allowsRedeclaration: Boolean get() = false

        override fun create(): Node = Node()

        override fun update(node: Node) {
            node.component.putClientProperty(slot, value)
        }

        override fun equals(other: Any?): Boolean = other is Value && other.slot == slot && other.value == value

        override fun hashCode(): Int = 31 * slot.hashCode() + value.hashCode()

        class Node : SwingModifier.ComponentNode<JLabel>()
    }

    companion object {
        private const val KEY = "oneValue"
        private const val OTHER = "otherValue"

        @JvmStatic
        fun refusals(): List<Arguments> = listOf(
            Arguments.of("two in one chain", SwingModifier.then(Value(KEY, "a")).then(Value(KEY, "b"))),
            Arguments.of(
                "two in one style",
                SwingModifier.styleable(TestLabelKind) {
                    OneValueProperty.provide("a")
                    OneValueProperty.provide("b")
                },
            ),
            Arguments.of(
                "two bindings in one modifier",
                SwingModifier
                    .binding(JLabel::class.java, KEY, Any(), NoAttach, NoDetach)
                    .binding(JLabel::class.java, KEY, Any(), NoAttach, NoDetach),
            ),
            Arguments.of(
                "two bindings in one style",
                SwingModifier.styleable(TestLabelKind) {
                    BindingProperty.provide("first")
                    BindingProperty.provide("second")
                },
            ),
        )

        private val NoAttach: (Any, JLabel) -> Unit = { _, _ -> }
        private val NoDetach: (Any, JLabel) -> Unit = { _, _ -> }
        private val BindingProperty =
            stylePropertyOf<String> {
                BindingElement(JLabel::class.java, KEY, it, NoAttach, NoDetach)
            }

        private val OneValueProperty = stylePropertyOf<String> { Value(KEY, it) }
        private val OtherValueProperty = stylePropertyOf<String> { Value(OTHER, it) }
    }
}
