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

class SwingNodeFactoryReusesComponentTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("org.jetbrains.compose.swing.detekt.SwingNodeFactoryReusesComponentReported#reported")
    fun `reports a factory that hands back a component declared outside it`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, positionsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("org.jetbrains.compose.swing.detekt.SwingNodeFactoryReusesComponentPassed#passed")
    fun `does not report a factory that builds its component`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), positionsIn(code), label)
    }

    @Test
    fun `says what to do instead`() {
        val finding = lint(inShow("SwingNode(factory = { panel })")).single()

        assertEquals(
            "This `factory` returns a component it did not build. A node that is released and rebuilt calls " +
                "`factory` again, so the new node gets the same component another node still holds. Build the " +
                "component inside `factory`. To show a component that the caller keeps, use `movableComponentOf`. " +
                "To configure a part its parent built and keeps, use " +
                "`ExistingSwingNode`.",
            finding.message,
        )
    }

    @Test
    fun `says what to do about an added component`() {
        val finding = lint(inShow("SwingNode(factory = { JPanel().apply { add(child) } })")).single()

        assertEquals(
            "This `factory` adds a component it did not build to the container it creates. " +
                "When the node is rebuilt, its old container loses the component. " +
                "Declare the child in composable content. " +
                "To show a component that the caller keeps, use `movableComponentOf`.",
            finding.message,
        )
    }

    @Test
    fun `says what to do about an exported component`() {
        val finding = lint(inShow("SwingNode(factory = { JPanel().also { holder.kept = it } })")).single()

        assertEquals(
            "This `factory` hands the component it builds to code outside it. " +
                "A reference kept outside the node goes stale when `factory` runs again for a rebuilt node. " +
                "Keep the component inside the node and expose what other code needs through a state holder " +
                "or a modifier. To show a component that the caller builds and keeps, use `movableComponentOf`.",
            finding.message,
        )
    }

    private fun positionsIn(code: String) =
        lint(code).map { positionOf(code, it.entity.location.text.start, it.entity.location.text.end) }

    private fun lint(code: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("SwingNodeFactoryReusesComponent"))
            .lintWithContext(
                environment,
                code,
                """
package org.jetbrains.compose.swing.node

import java.awt.Component

public fun <T : Component> SwingNode(factory: () -> T, update: () -> Unit = {}) {}

public fun <T : Component> SwingNode(factory: () -> T, update: () -> Unit = {}, content: () -> Unit) {}

public fun <T : Component> MenuNode(factory: () -> T, update: () -> Unit = {}) {}
""",
                """
package other

import javax.swing.JPanel

fun SwingNode(factory: () -> JPanel) {}
""",
                """
package sample

import javax.swing.JPanel

val shared = JPanel()
""",
            )

    companion object {
        private val environment = createEnvironment()

        internal fun case(
            label: String,
            body: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, inShow(body), positions.toList())

        internal fun clean(
            label: String,
            body: String,
        ): Arguments = Arguments.of(label, inShow(body))

        internal fun inShow(body: String): String =
            """
package sample

import javax.swing.JLabel
import javax.swing.JPanel
import org.jetbrains.compose.swing.node.MenuNode
import org.jetbrains.compose.swing.node.SwingNode

class Holder(val panel: JPanel) {
    val inner: Holder get() = this

    val component = JPanel()

    var kept: JPanel? = null

    fun build(): JPanel = JPanel()
}

fun build(): JPanel = JPanel()

fun notNode(factory: () -> JPanel) {}

inline fun runNow(block: () -> Unit) = block()

inline fun runLater(noinline block: () -> Unit) {}

inline fun runLaterCross(crossinline block: () -> Unit) {}

fun show(panel: JPanel, holder: Holder, flag: Boolean, pairs: List<Pair<JPanel, Int>>, child: JLabel) {
$body
}"""

        internal fun file(
            label: String,
            code: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, code.trimIndent(), positions.toList())

        internal fun cleanFile(
            label: String,
            code: String,
        ): Arguments = Arguments.of(label, code.trimIndent())
    }
}
