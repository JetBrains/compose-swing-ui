// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.runtime.ComposeFqNames
import org.jetbrains.kotlin.name.FqName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PreferFoundationLayoutTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a declaration that implements a layout manager`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, positionsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report code that implements no layout manager`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), positionsIn(code), label)
    }

    @Test
    fun `does not report in a module without the Compose runtime`() {
        val previous = ComposeFqNames.runtime
        try {
            ComposeFqNames.runtime = FqName("com.example.compose.missing")

            assertEquals(emptyList(), positionsIn(declare("abstract class Placer : LayoutManager")))
        } finally {
            ComposeFqNames.runtime = previous
        }
    }

    @Test
    fun `says what to do instead`() {
        val finding = lint(declare("abstract class Placer : LayoutManager")).single()

        assertEquals(
            "This declaration defines a layout by hand. A child's layout settings are harder to find. " +
                "Use `Row`, `Column` or `Box`, or `Layout` with a measure policy.",
            finding.message,
        )
    }

    private fun positionsIn(code: String) =
        lint(code).map { positionOf(code, it.entity.location.text.start, it.entity.location.text.end) }

    private fun lint(code: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("PreferFoundationLayout"))
            .lintWithContext(
                environment,
                code,
                """
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.Composable
import java.awt.Component

@Composable
fun <T : Component> SwingNode(factory: () -> T) {}
""",
                """
package other

interface LayoutManager
""",
            )

    companion object {
        private val environment = createEnvironment()

        private const val MEMBERS = """
    override fun addLayoutComponent(name: String?, comp: Component?) {}
    override fun removeLayoutComponent(comp: Component?) {}
    override fun preferredLayoutSize(parent: Container?): Dimension = Dimension()
    override fun minimumLayoutSize(parent: Container?): Dimension = Dimension()
    override fun layoutContainer(parent: Container?) {}
"""

        private fun declare(declaration: String): String =
            """
package sample

import androidx.compose.runtime.Composable
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.GridLayout
import java.awt.LayoutManager
import java.awt.LayoutManager2
import java.awt.LayoutManager as AwtLayout
import javax.swing.JPanel
import org.jetbrains.compose.swing.node.SwingNode

@Composable
fun Button(onClick: () -> Unit) {}

$declaration
"""

        private fun case(
            label: String,
            declaration: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, declare(declaration), positions.toList())

        private fun clean(
            label: String,
            declaration: String,
        ): Arguments = Arguments.of(label, declare(declaration))

        @JvmStatic
        fun reported(): List<Arguments> =
            listOf(
                case("a class", "class Placer : LayoutManager {$MEMBERS}", "Placer"),
                case("an abstract class", "abstract class Placer : LayoutManager", "Placer"),
                case("an interface", "interface Placer : LayoutManager", "Placer"),
                case("an object", "object Placer : LayoutManager {$MEMBERS}", "Placer"),
                case(
                    "an object literal",
                    "val placer = object : LayoutManager {$MEMBERS}",
                    "object",
                ),
                case("a LayoutManager2", "abstract class Placer : LayoutManager2", "Placer"),
                case(
                    "a class that lists the manager among other supertypes",
                    "abstract class Placer : Runnable, LayoutManager",
                    "Placer",
                ),
                case(
                    "a qualified supertype",
                    "abstract class Placer : java.awt.LayoutManager",
                    "Placer",
                ),
                case("an imported alias", "abstract class Placer : AwtLayout", "Placer"),
                case(
                    "a type alias of the manager",
                    "typealias SwingLayout = java.awt.LayoutManager\nabstract class Placer : SwingLayout",
                    "Placer",
                ),
                case(
                    "an object literal in a callback inside a composable",
                    """
@Composable
fun Screen() {
    Button(onClick = { val placer = object : LayoutManager {$MEMBERS} })
}
                    """,
                    "object",
                ),
                case(
                    "an object literal in a node factory",
                    """
@Composable
fun Screen() {
    SwingNode(factory = { JPanel().apply { layout = object : LayoutManager {$MEMBERS} } })
}
                    """,
                    "object",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> =
            listOf(
                clean(
                    "a delegated layout manager",
                    """
class LayoutCount(private val delegate: LayoutManager) : LayoutManager by delegate {
    var count = 0
    override fun layoutContainer(parent: Container) {
        count++
        delegate.layoutContainer(parent)
    }
}
                    """,
                ),
                clean(
                    "a delegated LayoutManager2",
                    "class LayoutCount(private val delegate: LayoutManager2) : LayoutManager2 by delegate",
                ),
                clean("a class with no supertype", "class Placer"),
                clean("a class with another supertype", "abstract class Placer : Runnable"),
                clean("a subclass of a layout class", "class Edge : BorderLayout()"),
                clean("a subclass of another layout class", "class Grid : GridLayout()"),
                clean("a layout manager type of the same name", "abstract class Placer : other.LayoutManager"),
                clean(
                    "a suppressed site",
                    """
@Suppress("PreferFoundationLayout")
abstract class Placer : LayoutManager
                    """,
                ),
                clean(
                    "a callback that installs an existing layout",
                    """
@Composable
fun Screen(panel: JPanel) {
    Button(onClick = { panel.layout = BorderLayout() })
}
                    """,
                ),
                clean(
                    "a node factory that passes a layout to a container",
                    """
@Composable
fun Screen() {
    SwingNode(factory = { JPanel(BorderLayout()) })
}
                    """,
                ),
                clean(
                    "a listener that lays out a container",
                    """
@Composable
fun Screen(panel: JPanel) {
    Button(onClick = { panel.layout.layoutContainer(panel) })
}
                    """,
                ),
            )
    }
}
