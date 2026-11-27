// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SwingNodeMixedWithContentTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a body at its first node call`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        val source = "$HEADER\n$code"
        assertEquals(positions, positionsIn(source), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a body that emits only its node`(
        label: String,
        code: String,
    ) {
        val source = "$HEADER\n$code"
        assertEquals(emptyList(), positionsIn(source), label)
    }

    @Test
    fun `names the function and what to do`() {
        val finding = lint("$HEADER\n@Composable fun Show() { SwingNode { JPanel() }; Label(\"x\") }").single()

        assertEquals(
            "`Show` emits a raw Swing component together with other content. A Swing component placed directly " +
                "in a layout keeps its layout, state and listeners out of the composition's reach. " +
                "Move each component into its own composable that does nothing else, " +
                "and build `Show` from component composables and the library's layouts.",
            finding.message,
        )
    }

    @Test
    fun `reports a compiled library widget next to a node`() {
        val source =
            "$HEADER\nimport org.jetbrains.compose.swing.components.ProgressBar\n" +
                "@Composable fun Show() { SwingNode { JPanel() }; ProgressBar(0) }"

        assertEquals(listOf("SwingNode { JPanel() }"), positionsIn(source))
    }

    @Test
    fun `reports a compiled library menu group next to a menu node`() {
        val source =
            "$HEADER\nimport javax.swing.JMenuItem\n" +
                "import org.jetbrains.compose.swing.components.menu.RadioButtonMenuGroup\n" +
                "@Composable fun Show() {\n" +
                "    MenuNode(factory = { JMenuItem(\"Custom\") })\n" +
                "    RadioButtonMenuGroup(0, {}) { option(\"Compact\") }\n" +
                "}"

        assertEquals(listOf("MenuNode(factory = { JMenuItem(\"Custom\") })"), positionsIn(source))
    }

    private fun positionsIn(source: String): List<String> =
        lint(source).map { positionOf(source, it.entity.location.text.start, it.entity.location.text.end) }

    private fun lint(source: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("SwingNodeMixedWithContent"))
            .lintWithContext(
                environment,
                source,
                *CONTEXT_STUBS,
            )

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import javax.swing.JPanel
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.node.ExistingSwingNode
import org.jetbrains.compose.swing.node.ExistingSwingNode as Claim
import org.jetbrains.compose.swing.node.MenuNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.SwingNode as RawNode
import org.jetbrains.compose.swing.node.VirtualSwingNode
import org.jetbrains.compose.swing.window.Dialog
import sample.support.OnDemand
import sample.support.TextSlot
import sample.support.UnitSlot
import sample.support.deferred
import sample.support.immediate
import sample.support.later
import sample.support.rememberRenderer
"""

        @JvmStatic
        fun reported(): List<Arguments> =
            buildList {
                addAll(reportedNodePairs())
                addAll(reportedWithNestedOrBranchedContent())
                addAll(reportedWithDirectContentCalls())
                addAll(reportedLambdaScopes())
                addAll(reportedShapes())
            }

        private fun reportedNodePairs(): List<Arguments> =
            buildList {
                addAll(reportedSequentialAndBranchedNodes())
                addAll(reportedNestedAndMixedKindNodes())
            }

        private fun reportedSequentialAndBranchedNodes(): List<Arguments> =
            listOf(
                Arguments.of(
                    "sequential calls, once at the first",
                    """
                    @Composable fun Show() {
                        SwingNode { JPanel() }
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() } #1"),
                ),
                Arguments.of(
                    "repeated calls, once at the first",
                    """
                    @Composable fun Show() {
                        SwingNode { JPanel() }
                        SwingNode { JPanel() }
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() } #1"),
                ),
                Arguments.of(
                    "calls in separate when branches",
                    """
                    @Composable fun Show(a: Boolean) {
                        when (a) {
                            true -> SwingNode { JPanel() }
                            false -> MenuNode { JPanel() }
                        }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "calls in separate if branches",
                    """
                    @Composable fun Show(flag: Boolean) {
                        if (flag) SwingNode { JPanel() } else SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() } #1"),
                ),
            )

        private fun reportedNestedAndMixedKindNodes(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a call in the content lambda of another node",
                    """
                    @Composable fun Show() {
                        SwingNode({ JPanel() }) {
                            SwingNode { JPanel() }
                        }
                    }
                    """.trimIndent(),
                    listOf("SwingNode({ JPanel() }) {\n        SwingNode { JPanel() }\n    }"),
                ),
                Arguments.of(
                    "a MenuNode followed by a SwingNode",
                    """
                    @Composable fun Show() {
                        MenuNode { JPanel() }
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                    listOf("MenuNode { JPanel() }"),
                ),
                Arguments.of(
                    "a claim with child content and a SwingNode",
                    "@Composable fun Show() { ExistingSwingNode(JPanel()) { Label(\"x\") }; SwingNode { JPanel() } }",
                    listOf("ExistingSwingNode(JPanel()) { Label(\"x\") }"),
                ),
                Arguments.of(
                    "an ExistingSwingNode and a SwingNode",
                    "@Composable fun Show() { ExistingSwingNode(JPanel()); SwingNode { JPanel() } }",
                    listOf("ExistingSwingNode(JPanel())"),
                ),
            )

        private fun reportedLambdaScopes(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a node beside a Unit content slot invoked through a typealias",
                    "@Composable fun Show(content: UnitSlot) { SwingNode { JPanel() }; content() }",
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a node beside a lambda that an inline parameter takes",
                    """
                    @Composable fun Show() {
                        SwingNode { JPanel() }
                        immediate { Label("x") }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a node beside a lambda that a crossinline parameter takes",
                    """
                    @Composable fun Show() {
                        SwingNode { JPanel() }
                        later { Label("x") }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a node in a node's content lambda beside a composable",
                    "@Composable fun Show() { SwingNode({ JPanel() }) { SwingNode { JPanel() } }; Label(\"x\") }",
                    listOf("SwingNode({ JPanel() }) { SwingNode { JPanel() } }"),
                ),
            )

        private fun reportedWithNestedOrBranchedContent(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a node beside a content slot invocation in a layout",
                    """
                    @Composable fun Show(content: @Composable () -> Unit) {
                        Column { content(); SwingNode { JPanel() } }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a node before a library composable in a layout",
                    "@Composable fun Show() { Column { SwingNode { JPanel() }; Label(\"x\") } }",
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a lone node inside a layout",
                    "@Composable fun Show() { Column { SwingNode { JPanel() } } }",
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a node in one when branch and a composable in another",
                    """
                    @Composable fun Show(k: Int) {
                        when (k) {
                            0 -> SwingNode { JPanel() }
                            else -> Label("x")
                        }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a node in key beside a composable",
                    "@Composable fun Show(id: Int) { key(id) { SwingNode { JPanel() } }; Label(\"x\") }",
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a node beside the content of a VirtualSwingNode",
                    "@Composable fun Show() { VirtualSwingNode { Label(\"x\") }; SwingNode { JPanel() } }",
                    listOf("SwingNode { JPanel() }"),
                ),
            )

        private fun reportedWithDirectContentCalls(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a library composable before a node",
                    "@Composable fun Show() { Label(\"a\"); SwingNode { JPanel() } }",
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a node beside a helper that emits content through another helper",
                    """
                    @Composable fun EmitLabel() { Label("x") }
                    @Composable fun Helper() { EmitLabel() }
                    @Composable fun Show() { SwingNode { JPanel() }; Helper() }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a node before a content slot invocation",
                    "@Composable fun Show(content: @Composable () -> Unit) { SwingNode { JPanel() }; content() }",
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a claim beside a composable",
                    "@Composable fun Show() { ExistingSwingNode(JPanel()); Label(\"x\") }",
                    listOf("ExistingSwingNode(JPanel())"),
                ),
            )

        private fun reportedShapes(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a bare group of nodes in a layout",
                    "@Composable fun Show() { Column { SwingNode { JPanel() }; MenuNode { JPanel() } } }",
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a member composable",
                    """
                    class Host {
                        @Composable fun Show() { Label("x"); SwingNode { JPanel() } }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a local composable function",
                    """
                    fun host() {
                        @Composable fun Show() { Label("x"); SwingNode { JPanel() } }
                    }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "a composable getter",
                    """
                    val shown: Unit
                        @Composable get() {
                            Label("x")
                            SwingNode { JPanel() }
                        }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() }"),
                ),
                Arguments.of(
                    "two calls in a composable getter",
                    """
                    val shown: Unit
                        @Composable get() {
                            SwingNode { JPanel() }
                            SwingNode { JPanel() }
                        }
                    """.trimIndent(),
                    listOf("SwingNode { JPanel() } #1"),
                ),
                Arguments.of(
                    "an import alias of SwingNode",
                    "@Composable fun Show() { Label(\"x\"); RawNode { JPanel() } }",
                    listOf("RawNode { JPanel() }"),
                ),
                Arguments.of(
                    "an import alias of ExistingSwingNode beside a composable",
                    "@Composable fun Show() { Claim(JPanel()); Label(\"x\") }",
                    listOf("Claim(JPanel())"),
                ),
            )

        private fun passedClaimContent(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a claim with child content",
                    "@Composable fun Show() { ExistingSwingNode(JPanel()) { Label(\"Child\") } }",
                ),
                Arguments.of(
                    "claims with child content",
                    "@Composable fun Show() {\n" +
                        "    ExistingSwingNode(JPanel()) { Label(\"a\") }\n" +
                        "    ExistingSwingNode(JPanel())\n" +
                        "}",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            buildList {
                addAll(passedNodeOnly())
                addAll(passedWithNonEmittingCalls())
                addAll(passedClaimContent())
                addAll(passedSeparateRoots())
                addAll(passedLambdasPassedToCalls())
                addAll(passedStoredAndValueReturningSlots())
                addAll(passedNoinlineLambda())
                addAll(passedOtherScopes())
            }

        private fun passedNodeOnly(): List<Arguments> =
            listOf(
                Arguments.of("a call", "@Composable fun Show() { SwingNode { JPanel() } }"),
                Arguments.of(
                    "a node before the invocation of a plain function value",
                    "@Composable fun Show(action: () -> Unit) { SwingNode { JPanel() }; action() }",
                ),
                Arguments.of(
                    "a call inside a loop",
                    """
                    @Composable fun Show() {
                        for (i in 0..2) {
                            SwingNode { JPanel() }
                        }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a composable in the content lambda of the node",
                    "@Composable fun Show() { SwingNode({ JPanel() }) { Label(\"x\") } }",
                ),
                Arguments.of(
                    "a content slot in the content lambda of the node",
                    "@Composable fun Show(content: @Composable () -> Unit) { SwingNode({ JPanel() }) { content() } }",
                ),
                Arguments.of(
                    "a claim in the content lambda of the node",
                    "@Composable fun Show() { SwingNode({ JPanel() }) { ExistingSwingNode(JPanel()) } }",
                ),
                Arguments.of(
                    "claims and nothing else",
                    "@Composable fun Show() { ExistingSwingNode(JPanel()); ExistingSwingNode(JPanel()) }",
                ),
                Arguments.of(
                    "two calls split across two local composable functions",
                    """
                    @Composable fun Show() {
                        @Composable fun First() { SwingNode { JPanel() } }
                        @Composable fun Second() { SwingNode { JPanel() } }
                        First()
                        Second()
                    }
                    """.trimIndent(),
                ),
            )

        private fun passedWithNonEmittingCalls(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a node beside an open composable with an empty body",
                    """
                    open class Host {
                        @Composable open fun Content() {}
                    }
                    @Composable fun Show(host: Host) { SwingNode { JPanel() }; host.Content() }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a node beside a composable with no available body",
                    """
                    @Composable external fun Observe()
                    @Composable fun Show() { SwingNode { JPanel() }; Observe() }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a node with runtime composables that emit nothing",
                    """
                    @Composable fun Show(id: Int) {
                        val kept = remember { id }
                        SideEffect { }
                        key(kept) { SwingNode { JPanel() } }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a node beside a helper that only runs a side effect",
                    """
                    @Composable fun RunSideEffect() { SideEffect { } }
                    @Composable fun Show() { SwingNode { JPanel() }; RunSideEffect() }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a node beside a recursive helper that emits nothing",
                    """
                    @Composable fun Nested(again: Boolean) { if (again) Nested(false) }
                    @Composable fun Show() { SwingNode { JPanel() }; Nested(true) }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a node beside a separate root",
                    "@Composable fun Show() { SwingNode { JPanel() }; Dialog { Label(\"x\") } }",
                ),
                Arguments.of(
                    "a node beside a lambda that a value-returning call takes",
                    """
                    @Composable fun Show() {
                        val renderer = rememberRenderer { Label("x") }
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a node beside a lambda that a constructor takes",
                    "@Composable fun Show() { val demand = OnDemand { Label(\"x\") }; SwingNode { JPanel() } }",
                ),
            )

        private fun passedSeparateRoots(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a node beside a node in a separate root",
                    "@Composable fun Show() { SwingNode { JPanel() }; Dialog { SwingNode { JPanel() } } }",
                ),
                Arguments.of(
                    "nodes in separate roots",
                    "@Composable fun Show() { Dialog { SwingNode { JPanel() } }; Dialog { SwingNode { JPanel() } } }",
                ),
            )

        private fun passedLambdasPassedToCalls(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a node beside a node in a lambda that a value-returning call takes",
                    """
                    @Composable fun Show() {
                        val renderer = rememberRenderer { SwingNode { JPanel() } }
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a node beside a node in a lambda that a constructor takes",
                    """
                    @Composable fun Show() {
                        val demand = OnDemand { SwingNode { JPanel() } }
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                ),
            )

        private fun passedStoredAndValueReturningSlots(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a node beside a stored composable lambda",
                    """
                    @Composable fun Show() {
                        val body: @Composable () -> Unit = { Label("x") }
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a node beside the invocation of a value-returning content slot",
                    """
                    @Composable fun Show(text: @Composable () -> String) {
                        val s = text()
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a node beside the invocation of a value-returning slot behind a typealias",
                    """
                    @Composable fun Show(text: TextSlot) {
                        val s = text()
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                ),
            )

        private fun passedNoinlineLambda(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a node beside a lambda that a noinline parameter takes",
                    """
                    @Composable fun Show() {
                        val slot = deferred { Label("x") }
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                ),
            )

        private fun passedOtherScopes(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a layout with no node",
                    "@Composable fun Show() { Column { Label(\"x\") } }",
                ),
                Arguments.of(
                    "a call to a composable that wraps a node",
                    """
                    @Composable fun Wrapper() { SwingNode { JPanel() } }
                    @Composable fun Show() { Column { Label("x"); Wrapper() } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a local function that holds the composable while the outer body holds the node",
                    """
                    @Composable fun Show() {
                        @Composable fun Caption() { Label("x") }
                        SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a call inside an anonymous object",
                    """
                    @Composable fun Show() {
                        SwingNode { JPanel() }
                        val holder = object {
                            fun make() { Label("x") }
                        }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a composable lambda outside a named composable function",
                    """
                    fun setContent(content: @Composable () -> Unit) {}
                    fun host() { setContent { Column { SwingNode { JPanel() } } } }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "a function that is not composable",
                    "fun show() { SwingNode { JPanel() }; SwingNode { JPanel() } }",
                ),
                Arguments.of(
                    "a SwingNode declared in another package",
                    """
                    @Composable fun Show() {
                        SwingNode { JPanel() }
                        other.SwingNode { JPanel() }
                    }
                    """.trimIndent(),
                ),
                Arguments.of(
                    "an unresolved call",
                    "@Composable fun Show() { SwingNode { JPanel() }; Missing { JPanel() } }",
                ),
            )
    }
}

private val CONTEXT_STUBS: Array<String> =
    arrayOf(
        COMPOSABLE_STUBS,
        """
package androidx.compose.runtime

@Composable
public inline fun <T> remember(calculation: () -> T): T = calculation()

@Composable
public inline fun <T> key(vararg keys: Any?, block: @Composable () -> T): T = block()

@Composable
public fun SideEffect(effect: () -> Unit) {}
""",
        """
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.Composable
import java.awt.Component

@Composable
public fun <T : Component> SwingNode(factory: () -> T) {}

@Composable
public fun <T : Component> SwingNode(factory: () -> T, content: @Composable () -> Unit) {}

@Composable
public fun <T : Component> MenuNode(factory: () -> T) {}

@Composable
public fun <T : Component> ExistingSwingNode(component: T) {}

@Composable
public fun <T : Component> ExistingSwingNode(component: T, content: @Composable () -> Unit) {}

@Composable
public fun VirtualSwingNode(content: @Composable () -> Unit) {}
""",
        """
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable

@Composable
public external fun Column(content: @Composable () -> Unit): Unit
""",
        """
package org.jetbrains.compose.swing.components

import androidx.compose.runtime.Composable

@Composable
public external fun Label(text: String): Unit
""",
        """
package org.jetbrains.compose.swing.window

import androidx.compose.runtime.Composable

@Composable
public fun Dialog(content: @Composable () -> Unit) {}
""",
        """
package sample.support

import androidx.compose.runtime.Composable

@Composable
public fun rememberRenderer(content: @Composable () -> Unit): String = ""

public class OnDemand(content: @Composable () -> Unit)

public typealias TextSlot = @Composable () -> String

public typealias UnitSlot = @Composable () -> Unit

public inline fun deferred(noinline content: @Composable () -> Unit): String = ""

public inline fun immediate(content: @Composable () -> Unit): String = ""

public inline fun later(crossinline content: @Composable () -> Unit): String = ""
""",
        """
package other

import javax.swing.JPanel

fun SwingNode(factory: () -> JPanel) {}
""",
    )
