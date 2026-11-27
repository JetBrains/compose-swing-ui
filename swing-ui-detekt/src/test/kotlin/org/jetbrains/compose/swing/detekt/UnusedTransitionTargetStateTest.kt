// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.animation.UnusedTransitionTargetState
import kotlin.test.Test
import kotlin.test.assertEquals

class UnusedTransitionTargetStateTest {
    private fun lint(source: String) = composeSwingRule("UnusedTransitionTargetState").lint(source)

    private fun assertReported(source: String) =
        assertEquals(1, lint(source).size, "expected one finding for:\n$source")

    private fun assertClean(source: String) =
        assertEquals(emptyList(), lint(source), "expected no finding for:\n$source")

    @Test
    fun `reports a lambda that ignores the state it is handed`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { if (visible) 1f else 0f }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a transition call imported by wildcard next to an unrelated wildcard`() {
        assertReported(
            """
            package sample
            import androidx.compose.runtime.*
            import org.jetbrains.compose.swing.animation.core.*

            fun show(transition: Transition<Boolean>) {
                transition.animateInt { 0 }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a lambda that names the state and never reads it`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateInt

            fun show(transition: Transition<State>) {
                transition.animateInt { state -> if (visible) 1 else 0 }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a lambda that discards the state`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateValue

            fun show(transition: Transition<State>) {
                transition.animateValue(converter) { _ -> Offset }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports an empty lambda`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a call made without a receiver`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun Transition<State>.show() {
                animateFloat(label = "alpha") { 1f }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a lambda that reads the state through it`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { if (it == Visible) 1f else 0f }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a lambda that reads the state by name`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateInt

            fun show(transition: Transition<State>) {
                transition.animateInt { state -> state.size }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a lambda that reads the state it is destructured into`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { (alpha, _) -> alpha }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over an animation spec that precedes the state lambda`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat({ spring() }) { it.alpha }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a call that takes no lambda`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat(converter, spec, label, targetValueByState)
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a call to something else that takes a lambda`() {
        assertClean(
            """
            package sample

            fun show() {
                animatable.animateTo(1f) { listOf("done") }
                animateFloatAsState(1f) { listOf("done") }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports an animateColor lambda that ignores the state`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.animateColor
            import org.jetbrains.compose.swing.animation.core.Transition

            fun show(transition: Transition<State>) {
                transition.animateColor { if (visible) Red else Blue }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over an animateColor lambda that reads the state`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.animateColor
            import org.jetbrains.compose.swing.animation.core.Transition

            fun show(transition: Transition<State>) {
                transition.animateColor { if (it) Red else Blue }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over an infinite transition color animation`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.animateColor

            fun show() {
                infinite.animateColor(Red, Blue, spec) 
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a call whose name only starts with animate`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition

            fun show(transition: Transition<State>) {
                transition.animateOffset { Offset }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over an it read only by a nested lambda`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { items.forEach { use(it) }; 1f }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a name shadowed by a nested lambda parameter`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { state -> items.forEach { state -> use(state) }; 1f }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a name shadowed by a nested function parameter`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { state -> fun (state: Int) = state; 1f }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a name that is only a qualified selector`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { state -> other.state }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a read of the name before a nested lambda`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { state -> items.forEach { use(state) }; 1f }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over an it read beside a nested lambda`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { items.forEach { use(it) }; if (it) 1f else 0f }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a lambda that declares the state as an underscore`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat { _ -> 1f }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a state lambda passed under its name`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat(label = "alpha", targetValueByState = { if (visible) 1f else 0f })
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a state lambda passed under its name that reads the state`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun show(transition: Transition<State>) {
                transition.animateFloat(label = "alpha", targetValueByState = { if (it) 1f else 0f })
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a member with the imported animation name`() {
        val source =
            """
            package sample
            import org.jetbrains.compose.swing.animation.core.animateFloat

            class Meter {
                fun animateFloat(done: () -> Float) = done()
            }

            fun read(meter: Meter) = meter.animateFloat { 1f }
            """.trimIndent()
        assertClean(source)
        assertEquals(emptyList(), analysisRule.lintWithContext(environment, source))
    }

    @Test
    fun `reports the real transition extension through an import alias`() {
        val source =
            """
            package sample
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat as opacity

            @Composable
            fun fade(transition: Transition<Boolean>) = transition.opacity { 1f }
            """.trimIndent()
        assertReported(source)
        assertEquals(1, analysisRule.lintWithContext(environment, source).size)
    }

    @Test
    fun `reports the transition returned by the library factory`() {
        val source =
            """
            package sample
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.animation.core.animateFloat
            import org.jetbrains.compose.swing.animation.core.updateTransition

            @Composable
            fun fade(visible: Boolean) {
                val transition = updateTransition(visible)
                transition.animateFloat { if (visible) 1f else 0f }
            }
            """.trimIndent()
        assertReported(source)
        assertEquals(1, analysisRule.lintWithContext(environment, source).size)
    }

    @Test
    fun `analysis resolves a receiver returned by application code`() {
        val source =
            """
            package sample
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.animation.core.animateFloat

            fun <T> current(transition: Transition<T>) = transition
            @Composable
            fun fade(transition: Transition<Boolean>) = current(transition).animateFloat { 1f }
            """.trimIndent()
        assertClean(source)
        assertEquals(1, analysisRule.lintWithContext(environment, source).size)
    }

    private companion object {
        val environment = createEnvironment()
        val analysisRule get() = AnalysisComposeSwingRuleAdapter(Config.empty, UnusedTransitionTargetState)
    }
}
