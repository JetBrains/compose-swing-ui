// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.TestConfig
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SwingComponentTreeChangedInCompositionTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a hand-made change to a container's children or layout in composable code`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report code that is not composable code or not a container`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `says what is wrong, why it matters and what to do`() {
        val finding = lint(source("panel.add(label)")).single()

        assertEquals(
            "This call changes a container's children or layout by hand inside composable code. " +
                "The composition keeps its own record of each node's children, so a change it did not make leaves " +
                "the component tree out of step with it, and later updates land on the wrong child or fail. " +
                "Declare children in the node's content block. When wrapping a Swing widget that creates its " +
                "own children, let the widget manage them.",
            finding.message,
        )
    }

    @Test
    fun `configured calls follow the resolved tree mutation and its execution site`() {
        val code =
            source(
                """
                val host = HostPanel()
                host.addToCenter(label)
                SideEffect { host.addToCenter(button) }
                SwingNode(factory = { HostPanel().apply { addToCenter(JLabel("factory")) } }, update = {
                    set(1) { addToCenter(panel) }
                })
                button.addActionListener { host.addToCenter(JLabel("callback")) }
                OtherPanel().addToCenter(shelf)
                EmptyPanel().addToCenter(host)
                """.trimIndent(),
                """
                open class HostPanel : JPanel() {
                    open fun addToCenter(child: Component): Component = add(child)
                }
                class OtherPanel : JPanel() {
                    fun addToCenter(child: Component): Component = add(child)
                }
                class EmptyPanel : HostPanel() {
                    override fun addToCenter(child: Component): Component = child
                }
                """.trimIndent(),
            )
        val config = TestConfig("additionalReportedFunctions" to listOf("sample.HostPanel.addToCenter"))

        assertEquals(emptyList(), lint(code).textsIn(code))
        assertEquals(
            listOf("addToCenter(label)", "addToCenter(button)", "addToCenter(panel)"),
            lint(code, config).textsIn(code),
        )
    }

    @Test
    fun `listing the Swing layout setter preserves the updater receiver exemption`() {
        val code = source(ownNode("set(1) { setLayout(BorderLayout()) }"))
        val config = TestConfig("additionalReportedFunctions" to listOf("java.awt.Container.setLayout"))

        assertEquals(emptyList(), lint(code, config).textsIn(code))
    }

    private fun lint(
        code: String,
        config: Config = Config.empty,
    ) = assertIs<AnalysisComposeSwingRuleAdapter>(detektRuleFactory("SwingComponentTreeChangedInComposition")(config))
        .lintWithContext(
            environment,
            code,
            COMPOSABLE_STUBS,
            """
package androidx.compose.runtime

@Composable
fun SideEffect(effect: () -> Unit) {}

@Composable
inline fun <T> remember(calculation: () -> T): T = calculation()
""",
            NODE_UPDATER_STUBS,
            UPDATING_NODE_STUBS,
        )

    companion object {
        private val environment = createEnvironment()

        private fun outerNode(update: String) =
            "with(panel) { SwingNode(factory = { java.awt.Canvas() }, update = { $update }) }"

        private fun ownNode(update: String) = "SwingNode(factory = { JPanel() }, update = { $update })"

        private fun source(
            body: String,
            top: String = "",
        ): String =
            """
            package sample

            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.DisposableEffect
            import androidx.compose.runtime.LaunchedEffect
            import androidx.compose.runtime.SideEffect
            import androidx.compose.runtime.remember
            import java.awt.BorderLayout
            import java.awt.Component
            import java.awt.Container
            import javax.swing.JButton
            import javax.swing.JLabel
            import javax.swing.JMenu
            import javax.swing.JMenuItem
            import javax.swing.JPanel
            import org.jetbrains.compose.swing.node.SwingNode
            import org.jetbrains.compose.swing.node.reconcileWithChildren

            class Shelf : JPanel() {
                fun add(name: String): Int = 0
            }

            class ComponentCollector {
                fun add(component: Component) {}

                fun setLayout(layout: Any) {}
            }

            $top

            @Composable
            fun show(
                panel: JPanel,
                label: JLabel,
                button: JButton,
                collector: ComponentCollector,
                shelf: Shelf,
                items: MutableList<String>,
            ) {
                $body
            }
            """.trimIndent()

        private fun case(
            label: String,
            body: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, source(body), positions.toList())

        private fun clean(
            label: String,
            body: String,
            top: String = "",
        ): Arguments = Arguments.of(label, source(body, top))

        @JvmStatic
        fun reported(): List<Arguments> = reportedInComposable + reportedInNodeBlocks

        private val reportedInComposable: List<Arguments> =
            listOf(
                case("add", "panel.add(label)", "add(label)"),
                case("add with constraints", "panel.add(label, BorderLayout.NORTH)", "add(label, BorderLayout.NORTH)"),
                case("remove a component", "panel.remove(label)", "remove(label)"),
                case("remove by index", "panel.remove(0)", "remove(0)"),
                case("removeAll", "panel.removeAll()", "removeAll()"),
                case("setLayout", "panel.setLayout(BorderLayout())", "setLayout(BorderLayout())"),
                case("the layout property", "panel.layout = BorderLayout()", "panel.layout = BorderLayout()"),
                case(
                    "the layout property through a safe call",
                    "val maybe: JPanel? = panel\nmaybe?.layout = BorderLayout()",
                    "maybe?.layout = BorderLayout()",
                ),
                case("setComponentZOrder", "panel.setComponentZOrder(label, 0)", "setComponentZOrder(label, 0)"),
                case("a call on the implicit receiver", "panel.apply { add(label) }", "add(label)"),
                case("a container typed as Container", "val c: Container = panel\nc.add(label)", "add(label)"),
                case(
                    "a subclass declaring its own add",
                    "JMenu(\"File\").add(JMenuItem(\"Open\"))",
                    "add(JMenuItem(\"Open\"))",
                ),
                case(
                    "a removeAll overridden by an anonymous container subclass",
                    "val p = object : JPanel() { override fun removeAll() { super.removeAll() } }\np.removeAll()",
                    "removeAll()",
                ),
                case(
                    "a call through an overridable add",
                    "open class Base : JPanel() { override fun add(comp: Component): Component = comp }\n" +
                        "class Child : Base() { override fun add(comp: Component): Component = super.add(comp, 0) }\n" +
                        "val target: Base = Child()\ntarget.add(label)",
                    "add(label)",
                ),
                case("a remember calculation", "remember { JPanel().apply { add(label) } }", "add(label)"),
                case("a composable lambda", "val content: @Composable () -> Unit = { panel.add(label) }", "add(label)"),
                case("SideEffect", "SideEffect { panel.add(label) }", "add(label)"),
                case("LaunchedEffect", "LaunchedEffect(Unit) { panel.removeAll() }", "removeAll()"),
                case(
                    "DisposableEffect and onDispose",
                    "DisposableEffect(Unit) {\npanel.remove(label)\nonDispose { panel.removeAll() }\n}",
                    "remove(label)",
                    "removeAll()",
                ),
            )

        private val reportedInNodeBlocks: List<Arguments> =
            listOf(
                case(
                    "a node update lambda",
                    "SwingNode(factory = { JPanel() }, update = { panel.add(label) })",
                    "add(label)",
                ),
                case(
                    "a set block of a node update",
                    "SwingNode(factory = { JPanel() }, update = { set(1) { panel.add(label) } })",
                    "add(label)",
                ),
                case(
                    "the layout of another container in a set block",
                    "SwingNode(factory = { JPanel() }, update = { set(1) { panel.layout = BorderLayout() } })",
                    "panel.layout = BorderLayout()",
                ),
                case(
                    "the layout of an outer container in a set block",
                    outerNode("set(1) { layout = BorderLayout() }"),
                    "layout = BorderLayout()",
                ),
                case(
                    "the layout of an outer container in an update block",
                    outerNode("update(1) { layout = BorderLayout() }"),
                    "layout = BorderLayout()",
                ),
                case(
                    "the layout of an outer container in a reconcile block",
                    outerNode("reconcile { layout = BorderLayout() }"),
                    "layout = BorderLayout()",
                ),
                case(
                    "the layout of an outer container in a reconcileWithChildren block",
                    outerNode("reconcileWithChildren { layout = BorderLayout() }"),
                    "layout = BorderLayout()",
                ),
                case(
                    "a setLayout on an outer container in a set block",
                    outerNode("set(1) { setLayout(BorderLayout()) }"),
                    "setLayout(BorderLayout())",
                ),
                case(
                    "a setLayout on an outer container in a reconcileWithChildren block",
                    outerNode("reconcileWithChildren { setLayout(BorderLayout()) }"),
                    "setLayout(BorderLayout())",
                ),
                case(
                    "the layout of another container through the component of a reconcileWithChildren scope",
                    ownNode("reconcileWithChildren { panel.layout = BorderLayout() }"),
                    "panel.layout = BorderLayout()",
                ),
                case(
                    "the layout of an inner container in an apply of a set block",
                    "SwingNode(factory = { JPanel() }, update = {\n" +
                        "set(1) { JPanel().apply { layout = BorderLayout() } }\n})",
                    "layout = BorderLayout()",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = passedPlain + passedOwnNode

        private val passedPlain: List<Arguments> =
            listOf(
                clean("a list's add", "items.add(\"a\")"),
                clean("a list's remove", "items.remove(\"a\")"),
                clean("a list's removeAll", "items.removeAll(emptyList())"),
                clean("an add on a type that is not a container", "collector.add(label)"),
                clean("a setLayout on a type that is not a container", "collector.setLayout(BorderLayout())"),
                clean("an add of a container subclass unrelated to Swing", "shelf.add(\"a\")"),
                clean(
                    "a final add override that only returns its argument",
                    "class Local : JPanel() { override fun add(comp: Component): Component = comp }\n" +
                        "Local().add(label)",
                ),
                clean(
                    "an overridable add override that only returns its argument on a constructed receiver",
                    "open class PassivePanel : JPanel() { override fun add(child: Component): Component = child }\n" +
                        "PassivePanel().add(label)",
                ),
                clean(
                    "an empty removeAll override",
                    "val panel = object : JPanel() { override fun removeAll() {} }\npanel.removeAll()",
                ),
                clean(
                    "an add declared by a local class that is not a container",
                    "class Local { fun add(component: Component) {} }\nLocal().add(label)",
                ),
                clean("a read of the layout property", "val current = panel.layout"),
                clean("an assignment to another property", "panel.name = \"x\""),
                clean("an assignment to a local", "var count = 1\ncount = 2"),
                clean(
                    "an assignment of a layout property on a type that is not a container",
                    "Holder().layout = 1",
                    "class Holder { var layout: Any? = null }",
                ),
                clean("a listener callback", "button.addActionListener { panel.add(label) }"),
                clean(
                    "a listener callback that sets the layout",
                    "button.addActionListener { panel.layout = BorderLayout() }",
                ),
                clean("a callback handed to another thread", "Thread { panel.removeAll() }.start()"),
                clean("a node factory", "SwingNode(factory = { JPanel().also { it.add(label) } })"),
                clean(
                    "a node factory that sets the layout",
                    "SwingNode(factory = { JPanel().apply { layout = BorderLayout() } })",
                ),
            )

        private val passedOwnNode: List<Arguments> =
            listOf(
                clean(
                    "the layout of the node in a set block",
                    "SwingNode(factory = { JPanel() }, update = { set(1) { this.layout = BorderLayout() } })",
                ),
                clean(
                    "the layout of the node by its implicit receiver in a set block",
                    "SwingNode(factory = { JPanel() }, update = { set(1) { layout = BorderLayout() } })",
                ),
                clean(
                    "a setLayout on the node in a set block",
                    "SwingNode(factory = { JPanel() }, update = { set(1) { setLayout(BorderLayout()) } })",
                ),
                clean(
                    "the layout of the node in an update block",
                    ownNode("update(1) { this.layout = BorderLayout() }"),
                ),
                clean(
                    "the layout of the node in a reconcile block",
                    ownNode("reconcile { layout = BorderLayout() }"),
                ),
                clean(
                    "the layout of the node by a labeled this in a nested run of a set block",
                    ownNode("set(1) { run { this@set.layout = BorderLayout() } }"),
                ),
                clean(
                    "a setLayout on the node by a labeled this in a set block",
                    ownNode("set(1) { this@set.setLayout(BorderLayout()) }"),
                ),
                clean(
                    "the layout of the node by the component of a reconcileWithChildren scope",
                    ownNode("reconcileWithChildren { component.layout = BorderLayout() }"),
                ),
                clean(
                    "the layout of the node by this and the component of a reconcileWithChildren scope",
                    ownNode("reconcileWithChildren { this.component.layout = BorderLayout() }"),
                ),
                clean(
                    "a setLayout on the component of a reconcileWithChildren scope",
                    ownNode("reconcileWithChildren { component.setLayout(BorderLayout()) }"),
                ),
                clean(
                    "the layout of the node by a labeled scope in a reconcileWithChildren block",
                    ownNode("reconcileWithChildren { this@reconcileWithChildren.component.layout = BorderLayout() }"),
                ),
                clean(
                    "a function that is not composable",
                    "",
                    top =
                        "fun build(panel: JPanel, label: JLabel) {\n" +
                            "    panel.add(label)\n    panel.setLayout(BorderLayout())\n}",
                ),
            )
    }
}
