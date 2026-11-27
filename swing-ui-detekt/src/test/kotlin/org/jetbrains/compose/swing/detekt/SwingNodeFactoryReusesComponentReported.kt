// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import org.jetbrains.compose.swing.detekt.SwingNodeFactoryReusesComponentTest.Companion.case
import org.jetbrains.compose.swing.detekt.SwingNodeFactoryReusesComponentTest.Companion.file
import org.junit.jupiter.params.provider.Arguments

/** The sources, with the positions, that [SwingNodeFactoryReusesComponentTest] expects a finding in. */
object SwingNodeFactoryReusesComponentReported {
    @JvmStatic
    fun reported(): List<Arguments> =
        buildList {
            addAll(reportedNames())
            addAll(reportedPropertyAccesses())
            addAll(reportedBranchesAndReturns())
            addAll(reportedWrappers())
            addAll(reportedAddedComponents())
            addAll(reportedExportedComponents())
            addAll(reportedOuterScopes())
            addAll(reportedPackageQualifiedProperties())
            addAll(reportedThisOfClasses())
            addAll(reportedThisOfReceivers())
            addAll(reportedImports())
            addAll(reportedLocalAliases())
            addAll(reportedEnclosingMembers())
            add(
                case(
                    "a component added in a lambda of an inline function",
                    "SwingNode(factory = { JPanel().apply { runNow { add(child) } } })",
                    "child #2",
                ),
            )
        }

    private fun reportedNames(): List<Arguments> =
        listOf(
            case("a captured name", "SwingNode(factory = { panel })", "panel #3"),
            case("a captured name passed positionally", "SwingNode({ panel })", "panel #3"),
            case("a captured name in a MenuNode", "MenuNode(factory = { panel })", "panel #3"),
            case("a parenthesized name", "SwingNode(factory = { (panel) })", "panel #3"),
            case("a name with an explicit type argument", "SwingNode<JPanel>(factory = { panel })", "panel #3"),
            case(
                "the node's qualified name",
                "org.jetbrains.compose.swing.node.SwingNode(factory = { panel })",
                "panel #3",
            ),
        )

    private fun reportedPropertyAccesses(): List<Arguments> =
        listOf(
            case("a property access", "SwingNode(factory = { holder.panel })", "holder.panel"),
            case(
                "a safe property access",
                "SwingNode(factory = { holder?.panel ?: JPanel() })",
                "holder?.panel",
            ),
            case(
                "a property access on a property access",
                "SwingNode(factory = { holder.inner.panel })",
                "holder.inner.panel",
            ),
        )

    private fun reportedBranchesAndReturns(): List<Arguments> =
        listOf(
            case(
                "an if with one captured branch",
                "SwingNode(factory = { if (flag) panel else JPanel() })",
                "panel #3",
            ),
            case(
                "a when with one captured branch",
                "SwingNode(factory = { when (flag) { true -> JPanel(); else -> panel } })",
                "panel #3",
            ),
            case(
                "a try with a captured catch",
                "SwingNode(factory = { try { JPanel() } catch (e: Exception) { panel } })",
                "panel #3",
            ),
            case(
                "both branches captured",
                "SwingNode(factory = { if (flag) panel else holder.panel })",
                "panel #3",
                "holder.panel",
            ),
            case(
                "a labeled return",
                "SwingNode(factory = { if (flag) return@SwingNode panel; JPanel() })",
                "panel #3",
            ),
            case("a return through an explicit label", "SwingNode(factory = f@{ return@f panel })", "panel #3"),
            case(
                "a labeled return inside a nested lambda without a label",
                "SwingNode(factory = { listOf(1).forEach { return@SwingNode panel }; JPanel() })",
                "panel #3",
            ),
            case(
                "a return to a factory label that an inner call name shares",
                "SwingNode(factory = run@{ run inner@{ return@run panel }; JPanel() })",
                "panel #3",
            ),
            case(
                "an outer name beside a local of the same name",
                "SwingNode(factory = { val panel = if (flag) return@SwingNode panel else JPanel(); panel })",
                "panel #4",
            ),
        )

    private fun reportedAddedComponents(): List<Arguments> =
        buildList {
            addAll(reportedAddedInScopes())
            addAll(reportedAddedInBranches())
            addAll(reportedAddedInMenus())
            addAll(reportedAddedThroughOverrides())
        }

    private fun reportedAddedInScopes(): List<Arguments> =
        listOf(
            case(
                "a component added in apply",
                "SwingNode(factory = { JPanel().apply { add(child) } })",
                "child #2",
            ),
            case(
                "a component added with a constraint",
                "SwingNode(factory = { JPanel().apply { add(child, java.awt.BorderLayout.CENTER) } })",
                "child #2",
            ),
            case(
                "a component added with a name",
                "SwingNode(factory = { JPanel().apply { add(\"name\", child) } })",
                "child #2",
            ),
            case(
                "a component added through it",
                "SwingNode(factory = { JPanel().also { it.add(child) } })",
                "child #2",
            ),
            case(
                "a component added to a local",
                "SwingNode(factory = { val p = JPanel(); p.add(child); p })",
                "child #2",
            ),
            case(
                "a component added in with",
                "SwingNode(factory = { with(JPanel()) { add(child); this } })",
                "child #2",
            ),
            case(
                "a property added",
                "SwingNode(factory = { JPanel().apply { add(holder.panel) } })",
                "holder.panel",
            ),
            case(
                "an asserted component added",
                "SwingNode(factory = { JPanel().apply { add(child!!) } })",
                "child!!",
            ),
        )

    private fun reportedAddedInBranches(): List<Arguments> =
        listOf(
            case(
                "a cast component added",
                "SwingNode(factory = { JPanel().apply { add(child as JLabel) } })",
                "child as JLabel",
            ),
            case(
                "a component added in a branch",
                "SwingNode(factory = { JPanel().apply { if (flag) add(child) } })",
                "child #2",
            ),
            case(
                "a component added in repeat",
                "SwingNode(factory = { JPanel().apply { repeat(2) { add(child) } } })",
                "child #2",
            ),
        )

    private fun reportedAddedInMenus(): List<Arguments> =
        listOf(
            case(
                "a component added to a menu",
                "MenuNode(factory = { javax.swing.JMenu().apply { add(child) } })",
                "child #2",
            ),
            file(
                "a menu item added to a menu",
                """
                package sample

                import javax.swing.JMenuItem
                import javax.swing.JMenu
                import org.jetbrains.compose.swing.node.SwingNode

                fun show(item: JMenuItem) {
                    SwingNode(factory = { JMenu().apply { add(item) } })
                }
                """,
                "item #2",
            ),
            file(
                "a menu added to a menu bar",
                """
                package sample

                import javax.swing.JMenu
                import javax.swing.JMenuBar
                import org.jetbrains.compose.swing.node.SwingNode

                fun show(menu: JMenu) {
                    SwingNode(factory = { JMenuBar().apply { add(menu) } })
                }
                """,
                "menu #2",
            ),
            case(
                "components added",
                "SwingNode(factory = { JPanel().apply { add(child); add(holder.panel) } })",
                "child #2",
                "holder.panel",
            ),
            case(
                "a component added and another returned",
                "SwingNode(factory = { JPanel().apply { add(child) }; panel })",
                "child #2",
                "panel #3",
            ),
            case(
                "a component reached through a property chain",
                "SwingNode(factory = { holder.inner.component })",
                "holder.inner.component",
            ),
        )

    private fun reportedAddedThroughOverrides(): List<Arguments> =
        listOf(
            file(
                "a component added through an override of Container.add",
                """
                package sample

                import java.awt.Component
                import javax.swing.JLabel
                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                class TrackingPanel : JPanel() {
                    override fun add(comp: Component): Component = super.add(comp)
                }

                fun show(child: JLabel) {
                    SwingNode(factory = { TrackingPanel().apply { add(child) } })
                }
                """,
                "child #2",
            ),
            case(
                "a component added after a constraint that is a component",
                "SwingNode(factory = { JPanel().apply { add(holder.panel, child) } })",
                "holder.panel",
            ),
        )

    private fun reportedExportedComponents(): List<Arguments> =
        listOf(
            case(
                "an alias of a component the factory builds stored",
                "SwingNode(factory = { val p = JPanel(); val alias = p; holder.kept = alias; p })",
                "holder.kept = alias",
            ),
            case(
                "a component stored in a holder by also",
                "SwingNode(factory = { JPanel().also { holder.kept = it } })",
                "holder.kept = it",
            ),
            case(
                "a component stored in a local by also",
                "var p: JPanel? = null\nSwingNode(factory = { JPanel().also { p = it } })",
                "p = it",
            ),
            case(
                "a component stored by apply",
                "var saved: JPanel? = null\nSwingNode(factory = { JPanel().apply { saved = this } })",
                "saved = this",
            ),
            case(
                "a component stored by let",
                "var saved: JPanel? = null\nSwingNode(factory = { JPanel().let { saved = it; it } })",
                "saved = it",
            ),
            case(
                "a component stored by with",
                "var saved: JPanel? = null\nSwingNode(factory = { with(JPanel()) { saved = this; this } })",
                "saved = this",
            ),
            case(
                "a local component stored",
                "var saved: JPanel? = null\nSwingNode(factory = { val p = JPanel(); saved = p; p })",
                "saved = p",
            ),
            case(
                "a component stored in repeat",
                "var saved: JPanel? = null\n" +
                    "SwingNode(factory = { JPanel().apply { repeat(1) { saved = this@apply } } })",
                "saved = this@apply",
            ),
        )

    private fun reportedWrappers(): List<Arguments> =
        listOf(
            case("a non-null assertion", "SwingNode(factory = { panel!! })", "panel!!"),
            case("a cast", "SwingNode(factory = { panel as JPanel })", "panel as JPanel"),
            case(
                "a safe cast",
                "SwingNode(factory = { panel as? JPanel ?: JPanel() })",
                "panel as? JPanel",
            ),
            case("the captured left of an elvis", "SwingNode(factory = { panel ?: JPanel() })", "panel #3"),
            case("an elvis under a cast", "SwingNode(factory = { (panel ?: JPanel()) as JPanel })", "panel #3"),
            case(
                "an if under a non-null assertion",
                "SwingNode(factory = { (if (flag) panel else JPanel())!! })",
                "panel #3",
            ),
        )

    private fun reportedOuterScopes(): List<Arguments> =
        listOf(
            case(
                "the outer lambda's it",
                "listOf(panel).forEach { SwingNode(factory = { it }) }",
                "it #4",
            ),
            case(
                "an implicit it past a lambda with parameters",
                "listOf(panel).forEach { SwingNode(factory = { JPanel().let { x -> return@SwingNode it } }) }",
                "it #4",
            ),
            case(
                "a for-loop variable after its loop",
                "SwingNode(factory = { for (panel in listOf(JPanel())) {}; panel })",
                "panel #4",
            ),
            case(
                "a destructured for-loop variable after its loop",
                "SwingNode(factory = { for ((panel, _) in pairs) {}; panel })",
                "panel #4",
            ),
            case(
                "a destructured lambda parameter after its lambda",
                "SwingNode(factory = { pairs.first().let { (panel, _) -> panel }; panel })",
                "panel #5",
            ),
        )

    private fun reportedPackageQualifiedProperties(): List<Arguments> =
        listOf(
            file(
                "a property of the same package qualified by the package",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                val panel = JPanel()

                fun show() {
                    SwingNode(factory = { sample.panel })
                }
                """,
                "sample.panel",
            ),
            file(
                "a property of another file qualified by the package",
                """
                package sample

                import org.jetbrains.compose.swing.node.SwingNode

                fun show() {
                    SwingNode(factory = { sample.shared })
                }
                """,
                "sample.shared",
            ),
        )

    private fun reportedThisOfClasses(): List<Arguments> =
        listOf(
            file(
                "the this of the enclosing class",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                class Mine : JPanel() {
                    fun mount() {
                        SwingNode(factory = { this })
                    }
                }
                """,
                "this",
            ),
            file(
                "a labeled this of the enclosing class",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                class Outer {
                    val panel = JPanel()

                    fun mount() {
                        SwingNode(factory = { this@Outer.panel })
                    }
                }
                """,
                "this@Outer.panel",
            ),
        )

    private fun reportedThisOfReceivers(): List<Arguments> =
        listOf(
            file(
                "the this of an extension receiver",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                fun JPanel.mount() {
                    SwingNode(factory = { this })
                }
                """,
                "this",
            ),
            file(
                "the this of a receiver lambda around the node",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                fun mount(panel: JPanel) {
                    with(panel) {
                        SwingNode(factory = { this })
                    }
                }
                """,
                "this",
            ),
        )

    private fun reportedLocalAliases(): List<Arguments> =
        listOf(
            file(
                "a component added through a local alias declared in the factory",
                """
                package sample

                import javax.swing.JLabel
                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                fun show(child: JLabel) {
                    SwingNode(factory = { val leaf = child; JPanel().apply { add(leaf) } })
                }
                """,
                "leaf #2",
            ),
            file(
                "a component handed back through a local alias",
                """
                package sample

                import javax.swing.JLabel
                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                fun show(panel: JPanel) {
                    SwingNode(factory = { val alias = panel; alias })
                }
                """,
                "alias #2",
            ),
        )

    private fun reportedEnclosingMembers(): List<Arguments> =
        listOf(
            file(
                "a member of the enclosing class added to the panel the factory builds",
                """
                package sample

                import javax.swing.JLabel
                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                class Owner {
                    val shared = JLabel()

                    fun mount() {
                        SwingNode(factory = { JPanel().apply { add(shared) } })
                    }
                }
                """,
                "shared #2",
            ),
            file(
                "a component stored in a member of the enclosing class",
                """
                package sample

                import javax.swing.JLabel
                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                class Owner {
                    var saved: JPanel? = null

                    fun mount() {
                        SwingNode(factory = { JPanel().apply { saved = this } })
                    }
                }
                """,
                "saved = this",
            ),
        )

    private fun reportedImports(): List<Arguments> =
        listOf(
            file(
                "an aliased import",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode as Node

                fun show(panel: JPanel) {
                    Node(factory = { panel })
                }
                """,
                "panel #2",
            ),
            file(
                "a wildcard import",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.*

                fun show(panel: JPanel) {
                    SwingNode(factory = { panel })
                }
                """,
                "panel #2",
            ),
            file(
                "a wildcard import before another wildcard import",
                """
                package sample

                import org.jetbrains.compose.swing.node.*
                import javax.swing.*

                fun show(panel: JPanel) {
                    SwingNode(factory = { panel })
                }
                """,
                "panel #2",
            ),
            file(
                "a wildcard import after another wildcard import",
                """
                package sample

                import javax.swing.*
                import org.jetbrains.compose.swing.node.*

                fun show(panel: JPanel) {
                    SwingNode(factory = { panel })
                }
                """,
                "panel #2",
            ),
        )
}
