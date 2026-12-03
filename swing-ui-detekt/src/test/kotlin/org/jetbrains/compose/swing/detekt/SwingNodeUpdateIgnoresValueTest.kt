// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SwingNodeUpdateIgnoresValueTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a set block that never reads its value`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a block that reads its value`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `says what is wrong, why, and the fix`() {
        val finding = lint(source("set(key) { refresh() }")).single()

        assertEquals(
            "This `set` block never reads its value, so the value only says that something changed. A composable " +
                "is a function of its parameters and the state it reads, so input taken from elsewhere goes around " +
                "Compose. Pass the value the component shows and apply it in the block, or read the state where the " +
                "work runs.",
            finding.message,
        )
    }

    private fun lint(code: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("SwingNodeUpdateIgnoresValue"))
            .lintWithContext(
                environment,
                code,
                """
                package other

                import org.jetbrains.compose.swing.node.SwingNodeUpdater
                import sample.Gauge

                fun SwingNode(factory: () -> Gauge, update: SwingNodeUpdater<Gauge>.() -> Unit) {}
                """.trimIndent(),
            )

    companion object {
        private val environment = createEnvironment()

        private fun source(
            update: String,
            node: String = "SwingNode",
        ): String =
            """
            package sample

            import androidx.compose.runtime.Composable
            import javax.swing.JMenu
            import javax.swing.JPanel
            import org.jetbrains.compose.swing.node.MenuNode
            import org.jetbrains.compose.swing.node.SwingNode

            class Gauge : JPanel() {
                var level: Int = 0

                fun refresh() {}
            }

            fun log(value: Any?) {}

            const val SETTLED: Int = 1

            object Ready

            @Composable
            fun show(
                key: Int,
                level: Int,
                pair: Pair<Int, Int>,
                items: List<Int>,
                ready: Ready?,
                refresh: Gauge.(Int) -> Unit,
            ) {
                $node(factory = { Gauge() }, update = { $update })
            }
            """.trimIndent()

        private fun case(
            label: String,
            update: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, source(update), positions.toList())

        private fun clean(
            label: String,
            update: String,
        ): Arguments = Arguments.of(label, source(update))

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(
                case("a block that ignores the implicit value", "set(key) { refresh() }", "set(key) { refresh() }"),
                case(
                    "a block that ignores its named value",
                    "set(key) { k -> refresh() }",
                    "set(key) { k -> refresh() }",
                ),
                case("a block whose value is unnamed", "set(key) { _ -> refresh() }", "set(key) { _ -> refresh() }"),
                case("an empty block", "set(key) {}", "set(key) {}"),
                case(
                    "a block whose it belongs to a nested lambda",
                    "set(key) { items.forEach { log(it) } }",
                    "set(key) { items.forEach { log(it) } }",
                ),
                case(
                    "a block that reads the declared argument instead of its value",
                    "set(level) { this.level = level }",
                    "set(level) { this.level = level }",
                ),
                case(
                    "only the block that ignores its value",
                    "set(level) { this.level = it }; set(key) { refresh() }",
                    "set(key) { refresh() }",
                ),
                case("a nullable object value", "set(ready) { refresh() }", "set(ready) { refresh() }"),
                case(
                    "a destructured value whose entries are all unnamed",
                    "set(pair) { (_, _) -> refresh() }",
                    "set(pair) { (_, _) -> refresh() }",
                ),
                Arguments.of(
                    "a menu node block",
                    source("set(key) { revalidate() }", node = "MenuNode").replace("Gauge()", "JMenu()"),
                    listOf("set(key) { revalidate() }"),
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            listOf(
                clean("a block that applies the value", "set(level) { this.level = it }"),
                clean("a block that names and applies the value", "set(level) { l -> this.level = l }"),
                clean("a block that compares the value", "set(level) { if (it > 0) refresh() }"),
                clean("a block that passes the value", "set(key) { log(it); refresh() }"),
                clean("a block that reads the value in a nested lambda", "set(key) { k -> items.forEach { log(k) } }"),
                clean("a destructured value that is read", "set(pair) { (first, _) -> this.level = first }"),
                clean("an update block, which the rule does not check", "update(key) { refresh() }"),
                clean("a Unit value, which never changes", "set(Unit) { refresh() }"),
                clean("a constant value, which never changes", "set(\"settled\") { refresh() }"),
                clean("a constant property value, which never changes", "set(SETTLED) { refresh() }"),
                clean("an enum entry, which never changes", "set(javax.swing.SortOrder.ASCENDING) { refresh() }"),
                clean("a block passed as a function value", "set(key, refresh)"),
                Arguments.of(
                    "a call of another SwingNode",
                    source("set(key) { refresh() }", node = "other.SwingNode"),
                ),
            )
    }
}
