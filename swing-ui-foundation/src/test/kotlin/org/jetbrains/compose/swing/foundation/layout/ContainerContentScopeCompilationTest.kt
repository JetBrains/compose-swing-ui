// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import org.jetbrains.compose.swing.test.InProcessCompilerHarness
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Pins what an external consumer of the public layout API can compile: subclassing the host, implementing
 * the policy operations and declaring a policy as a function literal, and that the content of every container
 * with a scope of its own hides the `weight` of the row around it. Content without a receiver passes the
 * enclosing scopes through, as in androidx.
 *
 * A caller cannot be shown a rejected program by a running test, so these compile one with the official
 * Kotlin compiler driven in-process and read the diagnostics it emits.
 */
class ContainerContentScopeCompilationTest {
    @Test
    fun aConsumerCanSubclassThePublicHostAndComposeScopedContent() {
        compile(
            """
            class ApplicationPanel : ConstrainedPanel() {
                override fun isOpaque(): Boolean = super.isOpaque()
            }

            fun host() = ApplicationPanel().setContent {
                Label("Content", modifier = SwingModifier.fillMaxWidth())
            }
            """,
        ).assertCompiled()
    }

    @Test
    fun aConsumerCanOverrideMeasureInBoundsAndPreferredSize() {
        compile(
            """
            class ConsumerPolicy : MeasurePolicy {
                override fun MeasureScope.measure(
                    measurables: List<Measurable>,
                    constraints: Constraints,
                ): MeasureResult = layout(constraints.maxWidth, constraints.maxHeight) {}

                override fun MeasureScope.measureAtAssignedSize(
                    measurables: List<Measurable>,
                    width: Int,
                    height: Int,
                ): MeasureResult = layout(width, height) {}

                override fun IntrinsicMeasureScope.preferredSize(
                    measurables: List<IntrinsicMeasurable>,
                    assignedWidth: Int?,
                ): Dimension = Dimension(40, 20)
            }

            fun host() = ConstrainedPanel(ConsumerPolicy()).setContent {
                Label("Content", modifier = SwingModifier.fillMaxWidth())
            }
            """,
        ).assertCompiled()
    }

    @Test
    fun aConsumerCanDeclareAMeasurePolicyAsAFunctionLiteral() {
        compile(
            """
            val samPolicy: MeasurePolicy = MeasurePolicy { _, constraints ->
                layout(constraints.maxWidth, constraints.maxHeight) {}
            }
            """,
        ).assertCompiled()
    }

    @Test
    fun aMenuItemComposedBesideAComponentInThePanelsContentIsFlaggedAsAnotherTarget() {
        val result =
            compile(
                """
                fun host() =
                    ConstrainedPanel().setContent {
                        Label("Content")
                        MenuItem(text = "x", onClick = {})
                    }
                """,
            )

        result.assertCompiled()
        assertTrue(
            "calling a Swing Menu Composable composable function where a Swing Composable composable was expected" in
                result.output,
            "the menu item is flagged inside component content, but the output was:\n${result.output}",
        )
    }

    @Test
    fun aSwingContainersContentInsideARowHidesItsWeight() {
        // Containers of Swing components, with `%s` standing for the child they hold.
        val swingHosts =
            listOf(
                "Panel { %s }",
                "ConstrainedPanel().setContent { %s }",
                "Panel(PanelLayout.Border()) { %s }",
                "Layer { %s }",
                "ScrollPane { %s }",
                "SplitPane { %s }",
                "TabbedPane(selectedIndex = 0, onSelectedIndexChange = {}) { %s }",
                "LayeredPane { %s }",
                "DesktopPane { %s }",
                "Window(onCloseRequest = {}) { %s }",
                "Dialog(onCloseRequest = {}) { %s }",
                "ListBox(items = listOf(\"x\"), itemContent = { %s })",
                """Table(rows = listOf("x"), """ +
                    """columns = { column(header = "h", value = { it }, cellContent = { %s }) })""",
                """Table(rows = listOf("x"), columns = { column(header = "h", value = { it }) }) { %s }""",
                "Tree(root = \"x\", children = { emptyList() }, nodeContent = { %s })",
            )
        assertWeightHiddenInEveryHost(
            swingHosts,
            child = "Label(\"x\", modifier = SwingModifier.%s)",
        )
    }

    @Test
    fun aHostWithoutAReceiverKeepsTheEnclosingScopesInReach() {
        compile(
            """
            @Composable
            fun Nested() {
                TabbedPane(selectedIndex = 0, onSelectedIndexChange = {}) {
                    Label("a", modifier = SwingModifier.tab("a", header = { Label("h", modifier = SwingModifier.tab("h")) }))
                }
                Window(onCloseRequest = {}) { MenuBar { MenuBar {} } }
                PopupMenu(anchor = rememberPopupAnchor(), expanded = true, onDismiss = {}) {
                    Menu("m") { MenuItem("x", onClick = {}, modifier = SwingModifier.$SHADOW) }
                }
                PopupMenu(anchor = rememberPopupAnchor(), expanded = true, onDismiss = {}) {
                    MenuNode(factory = { JMenu() }) { MenuItem("x", onClick = {}, modifier = SwingModifier.$SHADOW) }
                }
            }
            """,
        ).assertCompiled()
    }

    @Test
    fun anInternalFramesGlassPaneComposedInsideAContainerOfItsContentDoesNotCompile() {
        compile(
            """
            @Composable
            fun Nested() {
                DesktopPane {
                    InternalFrame(title = "a", bounds = Rectangle(), onClose = {}) {
                        Panel { GlassPane {} }
                    }
                }
            }
            """,
        ).assertRejected(listOf("GlassPane"))
    }

    @Test
    fun aGlassPaneComposedInsideAGlassPanesContentDoesNotCompile() {
        compile(
            """
            @Composable
            fun Nested() {
                Layer { GlassPane { GlassPane {} } }
            }
            """,
        ).assertRejected(listOf("GlassPane"))
    }

    @Test
    fun aScrollPanesPartComposedInsideATablesContentDoesNotCompile() {
        compile(
            """
            @Composable
            fun Nested() {
                ScrollPane {
                    Viewport {
                        Table(rows = listOf("x"), columns = { column(header = "h", value = { it }) }) { VerticalScrollbar() }
                    }
                }
            }
            """,
        ).assertRejected(listOf("VerticalScrollbar"))
    }

    @Test
    fun aWrapperHostingNoChildrenPassesTheRowsScopeThrough() {
        compile(
            """
            @Composable
            fun Wrapped() {
                Row {
                    androidx.compose.runtime.CompositionLocalProvider { Label("x", modifier = SwingModifier.weight(1f).$SHADOW) }
                    key(1) { Label("y", modifier = SwingModifier.weight(1f).$SHADOW) }
                }
            }
            """,
        ).assertCompiled()
    }

    @Test
    fun aHostsOwnDeclarationsAndTheApplicationStayReachableInItsContent() {
        compile(
            """
            fun main() =
                application {
                    Window(onCloseRequest = ::exitApplication) {
                        MenuBar { Menu("File") { MenuItem("Quit", onClick = ::exitApplication) } }
                        Layer {
                            GlassPane { Label("Busy") }
                            Row {
                                Button("Quit", onClick = ::exitApplication, modifier = SwingModifier.weight(1f))
                            }
                        }
                    }
                }
            """,
        ).assertCompiled()
    }

    private companion object {
        const val SHADOW = "shadow(radius = 8, color = Color.BLACK)"

        /**
         * Resolves the compiler plugin classpath once at startup, so a test task that does not hand the
         * harness one reports a single failure here rather than the same failure in every case below.
         */
        @JvmStatic
        @BeforeAll
        fun verifyComposePluginClasspathAvailable() {
            InProcessCompilerHarness.resolveComposePluginClasspath()
        }

        /**
         * Asserts, in one compile, that every one of [hosts] inside a `Row` rejects the row's `weight` declared
         * on [child], a template taking the modifier call.
         */
        fun assertWeightHiddenInEveryHost(
            hosts: List<String>,
            child: String,
        ) {
            fun snippet(modifier: String) =
                hosts.withIndex().joinToString("\n\n") { (index, host) ->
                    fun hosted() = host.replace("%s", child.replace("%s", modifier))
                    """
                    @Composable
                    fun Declared$index() {
                        Row { ${hosted()} }
                    }
                    """.trimIndent()
                }
            compile(snippet("weight(1f)")).assertRejected(hosts.map { "weight" })
        }

        fun compile(declarations: String) =
            InProcessCompilerHarness.compileSnippet(
                "ContainerContentScopeSnippet.kt",
                """
                import androidx.compose.runtime.Composable
                import androidx.compose.runtime.key
                import org.jetbrains.compose.swing.components.*
                import org.jetbrains.compose.swing.components.button.*
                import org.jetbrains.compose.swing.components.desktop.*
                import org.jetbrains.compose.swing.components.layout.*
                import org.jetbrains.compose.swing.components.menu.*
                import org.jetbrains.compose.swing.components.selection.*
                import org.jetbrains.compose.swing.foundation.graphics.*
                import org.jetbrains.compose.swing.foundation.layout.*
                import org.jetbrains.compose.swing.modifier.SwingModifier
                import org.jetbrains.compose.swing.node.*
                import org.jetbrains.compose.swing.window.*
                import java.awt.Color
                import java.awt.Dimension
                import java.awt.Rectangle
                import java.awt.image.BufferedImage
                import javax.swing.JMenu
                import javax.swing.JPanel

                """.trimIndent() + declarations.trimIndent(),
            )
    }
}
