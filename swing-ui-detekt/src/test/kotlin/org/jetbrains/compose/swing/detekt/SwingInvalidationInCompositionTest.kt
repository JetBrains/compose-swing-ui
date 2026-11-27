// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.api.Finding
import dev.detekt.test.TestConfig
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SwingInvalidationInCompositionTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a layout or paint request in composable code`(
        label: String,
        body: String,
        positions: List<String>,
    ) {
        val code = source(body)
        assertEquals(positions, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a request outside composable code or on another receiver`(
        label: String,
        body: String,
    ) {
        val code = source(body)
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `names the call, the reason and the way out`() {
        val finding = lint(source("label.revalidate()")).single()

        assertEquals(
            "Calling `revalidate` while composing reaches Swing before the changes apply, even if Compose abandons " +
                "the pass. Apply the change through its composable, a modifier or a node updater. " +
                "In a custom setter, call `revalidate()` when preferred size changes or `repaint()` " +
                "for a paint-only change.",
            finding.message,
        )
    }

    @Test
    fun `explains why a layout request in an effect can hide a missing request`() {
        assertEquals(
            "Calling `revalidate` in an effect can repeat a setter's request or hide a missing request in the " +
                "setter. Apply the change through its composable, a modifier or a node updater. In a custom setter, " +
                "call `revalidate()` when preferred size changes or `repaint()` for a paint-only change.",
            lint(source("SideEffect { label.revalidate() }")).single().message,
        )
    }

    @Test
    fun `does not report a repaint in an effect`() {
        val code =
            """
            package sample

            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.SideEffect
            import javax.swing.JPanel

            @Composable
            fun show(chart: JPanel) {
                SideEffect {
                    chart.repaint()
                }
            }
            """.trimIndent()

        assertEquals(emptyList(), lint(code).textsIn(code))
    }

    @Test
    fun `configured layout calls follow the composition and effect boundaries`() {
        val code =
            source(
                """
                panel.requestLayout(1)
                SideEffect { panel.requestLayout(2) }
                plain.requestLayout(3)
                button.addActionListener { panel.requestLayout(4) }
                SwingNode(factory = { JLabel() }, update = {
                    panel.requestLayout(5)
                    set(1) { panel.requestLayout(6) }
                })
                """.trimIndent(),
            )
        val config = TestConfig("additionalReportedFunctions" to listOf("sample.requestLayout"))

        assertEquals(emptyList(), lint(code).textsIn(code))
        assertEquals(
            listOf("requestLayout(1)", "requestLayout(2)", "requestLayout(5)"),
            lint(code, config).textsIn(code),
        )
    }

    @Test
    fun `listing the Swing repaint method preserves its effect exemption`() {
        val code = source("panel.repaint()\nSideEffect { panel.repaint() }")
        val config = TestConfig("additionalReportedFunctions" to listOf("java.awt.Component.repaint"))

        val findings = lint(code, config)

        assertEquals(listOf("repaint()"), findings.textsIn(code))
        val location = findings.single().entity.location
        assertEquals("panel.repaint()", code.lines()[location.source.line - 1].trim())
    }

    private fun lint(
        code: String,
        config: Config = Config.empty,
    ): List<Finding> {
        val rule = detektRuleFactory("SwingInvalidationInComposition")(config)
        return assertIs<AnalysisComposeSwingRuleAdapter>(rule)
            .lintWithContext(
                environment,
                code,
                COMPOSABLE_STUBS,
                NODE_UPDATER_STUBS,
                UPDATING_NODE_STUBS,
                """
            package androidx.compose.runtime

            interface RecomposeScope {
                fun invalidate()
            }

            interface DisposableEffectResult

            class DisposableEffectScope {
                fun onDispose(onDisposeEffect: () -> Unit): DisposableEffectResult = object : DisposableEffectResult {}
            }

            @Composable
            inline fun <T> remember(calculation: () -> T): T = calculation()

            @Composable
            fun SideEffect(effect: () -> Unit) {}

            @Composable
            fun DisposableEffect(key1: Any?, effect: DisposableEffectScope.() -> DisposableEffectResult) {}
        """,
            )
    }

    companion object {
        private val environment = createEnvironment()

        private fun source(body: String): String =
            """
            package sample

            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.DisposableEffect
            import androidx.compose.runtime.LaunchedEffect
            import androidx.compose.runtime.RecomposeScope
            import androidx.compose.runtime.SideEffect
                        import androidx.compose.runtime.remember
            import java.awt.Component
            import java.awt.Container
            import javax.swing.JButton
            import javax.swing.JComponent
            import javax.swing.JLabel
            import javax.swing.JPanel
            import org.jetbrains.compose.swing.node.SwingNode

            class Plain {
                fun invalidate() {}

                fun repaint() {}

                fun requestLayout(flags: Int) {}
            }

            class Gauge : JPanel() {
                fun repaint(reason: String) {}
            }

            fun Component.repaintLater() {}

            fun Component.requestLayout(flags: Int) {}

            fun notComposable(label: JLabel) {
                label.revalidate()
            }

            @Composable
            fun show(
                label: JLabel,
                panel: JPanel,
                button: JButton,
                component: Component,
                container: Container,
                jComponent: JComponent,
                plain: Plain,
                gauge: Gauge,
                scope: RecomposeScope,
            ) {
                $body
            }
            """.trimIndent()

        private fun case(
            label: String,
            body: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, body, positions.toList())

        private fun clean(
            label: String,
            body: String,
        ): Arguments = Arguments.of(label, body)

        @JvmStatic
        fun reported(): List<Arguments> = reportedNames() + reportedSites()

        private fun reportedNames(): List<Arguments> =
            listOf(
                case("a revalidate on a label", "label.revalidate()", "revalidate()"),
                case("a repaint on a label", "label.repaint()", "repaint()"),
                case("a repaint of an area", "label.repaint(0, 0, 1, 1)", "repaint(0, 0, 1, 1)"),
                case("an invalidate on a panel", "panel.invalidate()", "invalidate()"),
                case("a validate on a panel", "panel.validate()", "validate()"),
                case("a doLayout on a panel", "panel.doLayout()", "doLayout()"),
                case(
                    "a paintImmediately on a label",
                    "label.paintImmediately(0, 0, 1, 1)",
                    "paintImmediately(0, 0, 1, 1)",
                ),
                case("a revalidate on a Swing component type", "jComponent.revalidate()", "revalidate()"),
                case("a repaint on an AWT component type", "component.repaint()", "repaint()"),
                case("a validate on a container type", "container.validate()", "validate()"),
                case("a doLayout on a container type", "container.doLayout()", "doLayout()"),
                case("a revalidate on a button", "button.revalidate()", "revalidate()"),
                case("a revalidate on a nullable receiver", "label.takeIf { true }?.revalidate()", "revalidate()"),
                case("consecutive requests", "label.revalidate()\nlabel.repaint()", "revalidate()", "repaint()"),
            )

        private fun reportedSites(): List<Arguments> =
            listOf(
                case("an implicit receiver in with", "with(label) { revalidate() }", "revalidate()"),
                case("an implicit receiver in apply", "panel.apply { doLayout() }", "doLayout()"),
                case("a request in an inline lambda", "label.let { it.repaint() }", "repaint()"),
                case("a request in remember", "remember { label.also { it.revalidate() } }", "revalidate()"),
                case("a request in a conditional", "if (label.isVisible) label.repaint()", "repaint()"),
                case("a request in SideEffect", "SideEffect { label.revalidate() }", "revalidate()"),
                case("a request in LaunchedEffect", "LaunchedEffect(Unit) { label.revalidate() }", "revalidate()"),
                case(
                    "a request in DisposableEffect",
                    "DisposableEffect(Unit) { label.revalidate(); onDispose {} }",
                    "revalidate()",
                ),
                case(
                    "a revalidate directly in a node update lambda",
                    "SwingNode(factory = { JLabel() }, update = { label.revalidate() })",
                    "revalidate()",
                ),
                case(
                    "a repaint beside a set block in a node update lambda",
                    "SwingNode(factory = { JLabel() }, update = { label.repaint(); set(1) { } })",
                    "repaint()",
                ),
                case(
                    "a request in onDispose",
                    "DisposableEffect(Unit) { onDispose { label.revalidate() } }",
                    "revalidate()",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = passedReceivers() + passedSites()

        private fun passedReceivers(): List<Arguments> =
            listOf(
                clean("RecomposeScope.invalidate", "scope.invalidate()"),
                clean("an invalidate of a class that is not a component", "plain.invalidate()"),
                clean("a repaint of a class that is not a component", "plain.repaint()"),
                clean("an extension function that is not a member", "label.repaintLater()"),
                clean("a repaint declared by a component subclass unrelated to Swing", "gauge.repaint(\"x\")"),
                clean("a call with another name", "label.updateUI()"),
                clean("a request that is only referenced", "val request = label::revalidate"),
            )

        private fun passedSites(): List<Arguments> =
            listOf(
                clean("a function that is not composable", "notComposable(label)"),
                clean("an onClick callback", "button.addActionListener { label.revalidate() }"),
                clean("a listener object", "label.addPropertyChangeListener { label.repaint() }"),
                clean("a lambda handed to a thread", "Thread { label.repaint() }.start()"),
                clean("a callback variable", "val onClick: () -> Unit = { label.revalidate() }"),
                clean("a local function", "fun refresh() { label.revalidate() }"),
                clean("a node factory lambda", "SwingNode(factory = { JLabel().also { it.revalidate() } })"),
                clean(
                    "a node update lambda",
                    "SwingNode(factory = { JLabel() }, update = { set(1) { revalidate() } })",
                ),
                clean(
                    "an update block in a node update lambda",
                    "SwingNode(factory = { JLabel() }, update = { update(1) { repaint() } })",
                ),
                clean(
                    "an effect lambda with a callback inside",
                    "SideEffect { button.addActionListener { label.revalidate() } }",
                ),
            )
    }
}
