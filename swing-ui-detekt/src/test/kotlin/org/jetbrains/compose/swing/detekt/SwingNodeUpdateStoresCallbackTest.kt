// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.KotlinEnvironmentContainer
import dev.detekt.test.utils.createEnvironment
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SwingNodeUpdateStoresCallbackTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a callback stored on a component that listens to itself`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        val source = "$HEADER\n$code"
        assertEquals(positions, lint(source).textsIn(source), label)
    }

    @ParameterizedTest(name = "names {0}, Components present = {2}")
    @CsvSource(
        "addActionListener, `SwingModifier.actionListener`, true",
        "addActionListener, `SwingModifier.listener` with a `CallbackRegistration`, false",
        "addPropertyChangeListener, `SwingModifier.propertyChangeListener`, false",
        "addVetoableChangeListener, `SwingModifier.listener` with a `CallbackRegistration`, true",
    )
    fun `names the property, the component, the registration and the modifier`(
        registration: String,
        advice: String,
        includeComponents: Boolean,
    ) {
        val code =
            """
            class ActionButton : JButton() {
                var onClick: () -> Unit = {}

                init { $registration { onClick() } }
            }

            @Composable fun Show(onClick: () -> Unit) {
                SwingNode(factory = { ActionButton() }, update = { set(onClick) { this.onClick = it } })
            }
            """.trimIndent()

        val analysisEnvironment = if (includeComponents) environment else environment.withoutComponents()
        val finding = lint("$HEADER\n$code", analysisEnvironment).single()

        assertEquals(
            "`ActionButton` listens to its own events to call `onClick`. Swing components publish events to " +
                "listeners. Replace the callback property and self-registration with $advice in the composable. " +
                "The modifier calls the latest callback after recomposition and removes the listener on detach.",
            finding.message,
        )
    }

    companion object {
        private val environment = createEnvironment()

        internal const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import java.awt.event.ActionEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import org.jetbrains.compose.swing.detekt.fixture.LibraryButton
import org.jetbrains.compose.swing.node.MenuNode
import org.jetbrains.compose.swing.node.SwingNode

typealias Callback = () -> Unit
"""

        /** A composable that sets [assignment] on the component [component] builds. */
        internal fun show(
            component: String,
            assignment: String = "this.onClick = it",
            valueType: String = "() -> Unit",
            node: String = "SwingNode",
        ): String =
            """
            @Composable fun Show(callback: $valueType) {
                $node(factory = { $component() }, update = { set(callback) { $assignment } })
            }
            """.trimIndent()

        internal fun case(
            label: String,
            classes: String,
            composable: String,
            vararg reported: String,
        ): Arguments = Arguments.of(label, classes.trimIndent() + "\n\n" + composable, reported.toList())

        internal const val ACTION_BUTTON = """
            class ActionButton : JButton() {
                var onClick: () -> Unit = {}

                init {
                    putClientProperty("html.disable", true)
                    addActionListener { onClick() }
                }
            }
        """

        internal fun lint(
            source: String,
            analysisEnvironment: KotlinEnvironmentContainer = environment,
        ) = assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("SwingNodeUpdateStoresCallback"))
            .lintWithContext(analysisEnvironment, source, COMPOSABLE_STUBS, NODE_UPDATER_STUBS, UPDATING_NODE_STUBS)

        @JvmStatic
        fun reported(): List<Arguments> =
            reportedSites() + reportedHierarchies() + reportedShapes() + reportedReads() + reportedBlocks() +
                reportedConstruction() + reportedExplicitApplyReceiver() +
                reportedLabeledReceivers() +
                reportedNestedApply() + reportedReferences() + reportedHelpers()

        private const val KEYS = """
            class Keys(private val onPress: () -> Unit) {
                fun pressed(event: KeyEvent) { onPress() }
                fun fire() { onPress() }
            }
        """

        private fun reportedHelpers(): List<Arguments> =
            reportedListenerHelpers() + reportedInheritedHelpers() + reportedMemberReferenceToHelper() +
                reportedDirectPrivateListeners()

        private fun reportedListenerHelpers(): List<Arguments> =
            listOf(
                case(
                    "a private property whose lambda reads the callback, read in an object literal listener",
                    KEYS + """

                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val keys = Keys { onClick() }

                        init {
                            addKeyListener(object : KeyAdapter() {
                                override fun keyPressed(e: KeyEvent) { keys.pressed(e) }
                            })
                        }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a private property read in a lambda listener",
                    KEYS + """

                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val keys = Keys { onClick() }

                        init { addActionListener { keys.fire() } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a private property read in a listener registered inside apply",
                    KEYS + """

                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val keys = Keys { onClick() }

                        init { apply { addActionListener { keys.fire() } } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedInheritedHelpers(): List<Arguments> =
            listOf(
                case(
                    "a private property of a source superclass whose registration is in that superclass",
                    KEYS + """

                    open class Base : JButton() {
                        open var onClick: () -> Unit = {}

                        private val keys = Keys { onClick() }

                        init { addActionListener { keys.fire() } }
                    }

                    class Chip : Base() {
                        override var onClick: () -> Unit = {}
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a private property whose initializer reads the callback on this",
                    KEYS + """

                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val keys = Keys { this.onClick() }

                        init { addActionListener { keys.fire() } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a private property whose initializer reads the callback in an object literal",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val task = object : Runnable { override fun run() { onClick() } }

                        init { addActionListener { task.run() } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedMemberReferenceToHelper(): List<Arguments> =
            listOf(
                case(
                    "a function reference to a member that reads a private property",
                    KEYS + """

                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val keys = Keys { onClick() }

                        init { addActionListener(::fire) }

                        private fun fire(event: ActionEvent) { keys.fire() }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedDirectPrivateListeners(): List<Arguments> =
            listOf(
                case(
                    "a private listener passed directly to the registration",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val listener = java.awt.event.ActionListener { onClick() }

                        init { addActionListener(listener) }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a private object literal listener passed directly",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val listener = object : java.awt.event.ActionListener {
                            override fun actionPerformed(e: ActionEvent) { onClick() }
                        }

                        init { addActionListener(listener) }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a private listener passed qualified by this",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val listener = java.awt.event.ActionListener { onClick() }

                        init { addActionListener(this.listener) }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a private listener passed in parentheses",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        private val listener = java.awt.event.ActionListener { onClick() }

                        init { addActionListener((listener)) }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedConstruction(): List<Arguments> =
            listOf(
                case(
                    "a listener registered inside a scope function that runs at once",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { run { addActionListener { onClick() } } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a listener registered inside apply",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { apply { addActionListener { onClick() } } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a property that a subclass overrides",
                    """
                    open class Base : JButton() {
                        open var onClick: () -> Unit = {}

                        init { addActionListener { onClick() } }
                    }

                    class Sub : Base() {
                        override var onClick: () -> Unit = {}
                    }
                    """,
                    show("Sub"),
                    "this.onClick = it",
                ),
            )

        private fun reportedExplicitApplyReceiver(): List<Arguments> =
            listOf(
                case(
                    "a listener registered on an explicit this inside apply",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { apply { this.addActionListener { onClick() } } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a read on an explicit this of the apply receiver",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { apply { addActionListener { this.onClick() } } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedLabeledReceivers(): List<Arguments> =
            listOf(
                case(
                    "a listener registered on a labeled this of the class",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { this@Chip.addActionListener { this@Chip.onClick() } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a listener registered on a labeled this of the apply receiver",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { apply { this@apply.addActionListener { onClick() } } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedNestedApply(): List<Arguments> =
            listOf(
                case(
                    "a listener registered inside nested apply blocks",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { apply { apply { addActionListener { onClick() } } } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedReferences(): List<Arguments> =
            listOf(
                case(
                    "a function reference to a member of a source superclass",
                    """
                    open class Base : JButton() {
                        var onClick: () -> Unit = {}

                        protected fun fire(event: ActionEvent) { onClick() }
                    }

                    class Chip : Base() {
                        init { addActionListener(::fire) }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a function reference on an explicit this",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { addActionListener(this::fire) }

                        private fun fire(event: ActionEvent) { onClick() }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedSites(): List<Arguments> =
            listOf(
                case(
                    "an action button with a listener in init",
                    ACTION_BUTTON,
                    show("ActionButton"),
                    "this.onClick = it",
                ),
                case(
                    "a link label with a mouse listener in init",
                    """
                    class LinkLabel : JLabel() {
                        var onClick: () -> Unit = {}

                        init {
                            addMouseListener(object : MouseAdapter() {
                                override fun mousePressed(event: MouseEvent) { onClick() }
                            })
                        }
                    }
                    """,
                    show("LinkLabel", "onClick = it"),
                    "onClick = it",
                ),
            )

        private fun reportedHierarchies(): List<Arguments> =
            listOf(
                case(
                    "a subclass of a painted chart whose superclass listens",
                    """
                    abstract class PaintedChart<D : Any> : JComponent() {
                        var data: D? = null
                        var onClick: ((Int) -> Unit)? = null

                        init {
                            addMouseListener(object : MouseAdapter() {
                                override fun mousePressed(event: MouseEvent) { onClick?.invoke(0) }
                            })
                        }
                    }

                    class PieChart : PaintedChart<String>()
                    """,
                    show("PieChart", "this.onClick = it", "((Int) -> Unit)?"),
                    "this.onClick = it",
                ),
                case(
                    "a horizontal bar chart with listeners in init",
                    """
                    class HorizontalBars : JComponent() {
                        var onClick: ((Int) -> Unit)? = null

                        init {
                            addMouseListener(object : MouseAdapter() {
                                override fun mousePressed(event: MouseEvent) { onClick?.invoke(0) }
                            })
                        }
                    }
                    """,
                    show("HorizontalBars", "this.onClick = it", "((Int) -> Unit)?"),
                    "this.onClick = it",
                ),
            )

        private fun reportedShapes(): List<Arguments> =
            listOf(
                case(
                    "a listener in a secondary constructor",
                    """
                    class Chip : JButton {
                        var onClick: () -> Unit = {}

                        constructor() : super() {
                            addActionListener { onClick() }
                        }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a listener in a property initializer",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}
                        private val registered = addActionListener { onClick() }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a listener registered on an explicit this",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { this.addActionListener { this.onClick() } }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedReads(): List<Arguments> =
            listOf(
                case(
                    "a function reference to a member that reads the property",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init { addActionListener(::fire) }

                        private fun fire(event: ActionEvent) { onClick() }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
                case(
                    "a second listener that reads the property beside one that does not",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}

                        init {
                            addComponentListener(object : java.awt.event.ComponentAdapter() {})
                            addActionListener { onClick() }
                        }
                    }
                    """,
                    show("Chip"),
                    "this.onClick = it",
                ),
            )

        private fun reportedBlocks(): List<Arguments> =
            listOf(
                case(
                    "a function type behind an alias",
                    ACTION_BUTTON,
                    show("ActionButton", valueType = "Callback"),
                    "this.onClick = it",
                ),
                case(
                    "a node that is a MenuNode",
                    ACTION_BUTTON,
                    show("ActionButton", node = "MenuNode"),
                    "this.onClick = it",
                ),
                case(
                    "a callback of the component inside a larger block",
                    ACTION_BUTTON,
                    """
                    @Composable fun Show(text: String, onClick: () -> Unit) {
                        SwingNode(
                            factory = { ActionButton() },
                            update = {
                                set(text) { this.text = it }
                                update(onClick) { this.onClick = it }
                            },
                        )
                    }
                    """.trimIndent(),
                    "this.onClick = it",
                ),
                case(
                    "each assignment of two callbacks",
                    """
                    class Chip : JButton() {
                        var onClick: () -> Unit = {}
                        var onHover: () -> Unit = {}

                        init { addActionListener { onClick(); onHover() } }
                    }
                    """,
                    """
                    @Composable fun Show(onClick: () -> Unit, onHover: () -> Unit) {
                        SwingNode(
                            factory = { Chip() },
                            update = {
                                set(onClick) { this.onClick = it }
                                set(onHover) { this.onHover = it }
                            },
                        )
                    }
                    """.trimIndent(),
                    "this.onClick = it",
                    "this.onHover = it",
                ),
            )
    }
}
