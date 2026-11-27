// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import org.jetbrains.compose.swing.detekt.SwingNodeFactoryReusesComponentTest.Companion.clean
import org.jetbrains.compose.swing.detekt.SwingNodeFactoryReusesComponentTest.Companion.cleanFile
import org.junit.jupiter.params.provider.Arguments

/** The sources that [SwingNodeFactoryReusesComponentTest] expects no finding in. */
internal object SwingNodeFactoryReusesComponentPassed {
    @JvmStatic
    fun passed(): List<Arguments> =
        buildList {
            addAll(passedBuiltComponents())
            addAll(passedOwnedNames())
            addAll(passedOwnedReceivers())
            addAll(passedAddedComponents())
            addAll(passedNonAttachCalls())
            addAll(passedNonAttachCallsOnReceivers())
            addAll(passedExportedComponents())
            addAll(passedMembersAndDeferral())
            addAll(passedOtherCalls())
            addAll(passedOtherNodes())
        }

    private fun passedBuiltComponents(): List<Arguments> =
        listOf(
            clean("a new component", "SwingNode(factory = { JPanel() })"),
            clean("a custom factory function", "SwingNode(factory = { build() })"),
            clean("a custom factory function on a holder", "SwingNode(factory = { holder.build() })"),
            clean("a factory held in a name", "val factory = { JPanel() }\nSwingNode(factory = factory)"),
            clean("a callable reference", "SwingNode(factory = ::JPanel)"),
            clean("a call in an if branch", "SwingNode(factory = { if (flag) JPanel() else build() })"),
            clean(
                "a labeled return of a call",
                "SwingNode(factory = { if (flag) return@SwingNode build(); JPanel() })",
            ),
            clean("a trailing lambda, which is the content", "SwingNode(factory = { JPanel() }) { panel }"),
        )

    private fun passedOwnedNames(): List<Arguments> =
        listOf(
            clean("a local the lambda declares", "SwingNode(factory = { val p = JPanel(); p })"),
            clean("a holder the lambda declares", "SwingNode(factory = { val h = Holder(JPanel()); h.panel })"),
            clean(
                "a local that shadows an outer name",
                "SwingNode(factory = { val panel = JPanel(); panel })",
            ),
            clean(
                "a labeled return shadowed by a nested label",
                "SwingNode(factory = { run SwingNode@{ return@SwingNode panel }; JPanel() })",
            ),
            clean(
                "a for-loop variable used inside its loop",
                "SwingNode(factory = { for (panel in listOf(JPanel())) { return@SwingNode panel }; JPanel() })",
            ),
            clean(
                "a destructured for-loop variable used inside its loop",
                "SwingNode(factory = { for ((panel, _) in pairs) { return@SwingNode panel }; JPanel() })",
            ),
            clean(
                "a destructured lambda parameter used inside its lambda",
                "SwingNode(factory = { pairs.first().let { (panel, _) -> return@SwingNode panel } })",
            ),
            cleanFile(
                "a property of a value the factory builds, qualified by the package of its type",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                class Box(val panel: JPanel)

                fun show() {
                    SwingNode(factory = { val box = sample.Box(JPanel()); box.panel })
                }
                """,
            ),
            clean("an implicit it of a lambda the factory runs", "SwingNode(factory = { JPanel().let { it } })"),
            clean(
                "an implicit it returned from a lambda the factory runs",
                "SwingNode(factory = { JPanel().let { return@SwingNode it } })",
            ),
        )

    private fun passedOwnedReceivers(): List<Arguments> =
        listOf(
            clean("a this of a lambda the factory runs", "SwingNode(factory = { JPanel().run { this } })"),
            clean(
                "a this returned from a lambda the factory runs",
                "SwingNode(factory = { JPanel().run { return@SwingNode this } })",
            ),
            clean(
                "a labeled this of a lambda the factory runs, by call name",
                "SwingNode(factory = { JPanel().apply { return@SwingNode this@apply } })",
            ),
            clean(
                "a labeled this of a lambda the factory runs, by label",
                "SwingNode(factory = { with(JPanel()) outer@{ return@SwingNode this@outer } })",
            ),
            cleanFile(
                "the this of a receiver lambda inside the factory of a class member",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                class Mine : JPanel() {
                    fun mount() {
                        SwingNode(factory = { JPanel().apply { name = "x" } })
                        SwingNode(factory = { with(JPanel()) { this } })
                    }
                }
                """,
            ),
        )

    private fun passedAddedComponents(): List<Arguments> =
        listOf(
            clean("a new component added", "SwingNode(factory = { JPanel().apply { add(JLabel(\"x\")) } })"),
            clean("a call added", "SwingNode(factory = { JPanel().apply { add(build()) } })"),
            clean(
                "a call on a holder added",
                "SwingNode(factory = { JPanel().apply { add(holder.build()) } })",
            ),
            clean(
                "a local component added",
                "SwingNode(factory = { JPanel().apply { val inner = JLabel(); add(inner) } })",
            ),
            clean(
                "a component of the lambda added",
                "SwingNode(factory = { JPanel().apply { listOf(JLabel()).forEach { add(it) } } })",
            ),
            clean("an add on a container declared outside", "SwingNode(factory = { panel.add(child); JPanel() })"),
            clean(
                "an add in with on a container declared outside",
                "SwingNode(factory = { with(panel) { add(child) }; JPanel() })",
            ),
            clean(
                "an add through it on a container declared outside",
                "SwingNode(factory = { panel.let { it.add(child) }; JPanel() })",
            ),
            clean(
                "an add in a listener",
                "SwingNode(factory = { JPanel().apply { addHierarchyListener { add(child) } } })",
            ),
            clean(
                "an add in a local function",
                "SwingNode(factory = { JPanel().apply { fun later() { add(child) } } })",
            ),
            clean(
                "an add to a list",
                "SwingNode(factory = { mutableListOf<JLabel>().apply { add(child) }; JPanel() })",
            ),
            clean(
                "an add in a function that is not a node",
                "notNode(factory = { JPanel().apply { add(child) } })",
            ),
        )

    private fun passedNonAttachCalls(): List<Arguments> =
        listOf(
            cleanFile(
                "an add of a component to a container method that is not Container.add",
                """
                package sample

                import javax.swing.JLabel
                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                class CopyPanel : JPanel() {
                    fun add(prototype: JLabel) {
                        super.add(JLabel(prototype.text))
                    }
                }

                fun show(prototype: JLabel) {
                    SwingNode(factory = { CopyPanel().apply { add(prototype) } })
                }
                """,
            ),
            cleanFile(
                "an add of a component to a container method of a compiled library that is not Container.add",
                """
                package sample

                import javax.swing.JLabel
                import org.jetbrains.compose.swing.detekt.fixture.LibraryCopyPanel
                import org.jetbrains.compose.swing.node.SwingNode

                fun show(prototype: JLabel) {
                    SwingNode(factory = { LibraryCopyPanel().apply { add(prototype) } })
                }
                """,
            ),
            cleanFile(
                "an add of a component to a container method of a library in a javax package that is not the JDK",
                """
                package sample

                import javax.example.LibraryCopyPanel
                import javax.swing.JLabel
                import org.jetbrains.compose.swing.node.SwingNode

                fun show(prototype: JLabel) {
                    SwingNode(factory = { LibraryCopyPanel().apply { add(prototype) } })
                }
                """,
            ),
        )

    private fun passedNonAttachCallsOnReceivers(): List<Arguments> =
        listOf(
            cleanFile(
                "an action added to a tool bar",
                """
                package sample

                import javax.swing.Action
                import javax.swing.JToolBar
                import org.jetbrains.compose.swing.node.SwingNode

                fun show(action: Action) {
                    SwingNode(factory = { JToolBar().apply { add(action) } })
                }
                """,
            ),
            clean(
                "an add to an outside container in with whose arguments are named in reverse",
                "SwingNode(factory = { JPanel().apply { with(block = { add(child) }, receiver = panel) } })",
            ),
            clean(
                "a component declared outside passed as the constraint",
                "SwingNode(factory = { JPanel().apply { add(JLabel(), child) } })",
            ),
        )

    private fun passedExportedComponents(): List<Arguments> =
        listOf(
            clean(
                "a component stored in a local the lambda declares",
                "SwingNode(factory = { var mine: JPanel? = null; JPanel().also { mine = it } })",
            ),
            clean(
                "a value that is not a component stored",
                "var label: String? = null\nSwingNode(factory = { JPanel().apply { label = name } })",
            ),
            clean(
                "a component stored in a listener",
                "var saved: JPanel? = null\n" +
                    "SwingNode(factory = { JPanel().apply { addHierarchyListener { saved = this@apply } } })",
            ),
            clean(
                "a component declared outside stored",
                "var saved: JPanel? = null\nSwingNode(factory = { panel.also { saved = it }; JPanel() })",
            ),
            clean(
                "an alias of a component declared outside stored",
                "SwingNode(factory = { val alias = panel; holder.kept = alias; JPanel() })",
            ),
            clean(
                "a new component stored",
                "SwingNode(factory = { JPanel().also { holder.kept = JPanel() } })",
            ),
        )

    private fun passedMembersAndDeferral(): List<Arguments> =
        listOf(
            cleanFile(
                "a member the fresh component declares stored and added without a qualifier",
                """
                    package sample

                    import javax.swing.JLabel
                    import javax.swing.JPanel
                    import org.jetbrains.compose.swing.node.SwingNode

                    class Pane : JPanel() {
                        lateinit var child: JLabel
                        val own = JLabel()
                    }

                    fun show() {
                        SwingNode(factory = { Pane().apply { val leaf = JLabel(); child = leaf } })
                        SwingNode(factory = { Pane().apply { child = JLabel(); add(child) } })
                        SwingNode(factory = { Pane().apply { child = JLabel(); add(this.child) } })
                        SwingNode(factory = { Pane().apply { add(own) } })
                        SwingNode(factory = { with(Pane()) { add(own); this } })
                    }
                    """,
            ),
            clean(
                "an alias of a component the factory builds",
                "SwingNode(factory = { JPanel().apply { val leaf = JLabel(); add(leaf) } })",
            ),
            clean(
                "an add in a lambda of a noinline parameter",
                "SwingNode(factory = { JPanel().apply { runLater { add(child) } } })",
            ),
            clean(
                "an add in a lambda of a crossinline parameter",
                "SwingNode(factory = { JPanel().apply { runLaterCross { add(child) } } })",
            ),
            clean(
                "a component stored in a lambda of a noinline parameter",
                "SwingNode(factory = { JPanel().apply { runLater { holder.kept = this@apply } } })",
            ),
        )

    private fun passedOtherCalls(): List<Arguments> =
        listOf(
            clean("a function that is not a node", "notNode(factory = { panel })"),
            clean(
                "a return to the call name of a parenthesized inner lambda",
                "SwingNode(factory = run@{ run(({ return@run panel })); JPanel() })",
            ),
            clean(
                "a return to the call name of a backticked inner lambda",
                "SwingNode(factory = run@{ `run` { return@run panel }; JPanel() })",
            ),
        )

    private fun passedOtherNodes(): List<Arguments> =
        listOf(
            cleanFile(
                "a qualified name of another package",
                """
                package sample

                import javax.swing.JPanel

                fun show(panel: JPanel) {
                    other.SwingNode(factory = { panel })
                }
                """,
            ),
            cleanFile(
                "a node of the same name in another package",
                """
                package sample

                import javax.swing.JPanel
                import other.SwingNode

                fun show(panel: JPanel) {
                    SwingNode(factory = { panel })
                }
                """,
            ),
            cleanFile(
                "a wildcard import of the node package beside an explicit import of another SwingNode",
                """
                package sample

                import javax.swing.JPanel
                import other.SwingNode
                import org.jetbrains.compose.swing.node.*

                fun show(panel: JPanel) {
                    SwingNode(factory = { panel })
                }
                """,
            ),
            cleanFile(
                "a local function that shadows the imported node",
                """
                package sample

                import javax.swing.JPanel
                import org.jetbrains.compose.swing.node.SwingNode

                fun show(panel: JPanel) {
                    fun SwingNode(factory: () -> JPanel) {}
                    SwingNode(factory = { panel })
                }
                """,
            ),
        )
}
