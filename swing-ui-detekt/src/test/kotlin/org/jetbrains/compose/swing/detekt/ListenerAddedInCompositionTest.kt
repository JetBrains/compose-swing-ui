// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.KotlinEnvironmentContainer
import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ListenerAddedInCompositionTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a listener added in composable code or a node update`(
        label: String,
        body: String,
        positions: List<String>,
    ) {
        val code = composable(body)
        assertEquals(positions, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a listener added elsewhere`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `names the call and the modifier to use`() {
        val finding = lint(composable("button.addActionListener { onClick() }")).single()

        assertEquals(
            "`addActionListener` registers a listener by hand. The listener can keep an old callback or stay on " +
                "the component after its node is released. Use `SwingModifier.actionListener` on the component.",
            finding.message,
        )
    }

    @Test
    fun `recommends the Core registration for an action listener without Components`() {
        val code = composable("button.addActionListener { onClick() }")
        val finding = lint(code, environment.withoutComponents()).single()

        assertEquals(
            "`addActionListener` registers a listener by hand. The listener can keep an old callback or stay on " +
                "the component after its node is released. Use `SwingModifier.listener` with a registration for " +
                "this event.",
            finding.message,
        )
    }

    @Test
    fun `ignores a factory listener on the returned component without Components`() {
        val code = composable("SwingNode(factory = { JButton().apply { addActionListener { onClick() } } })")

        assertEquals(emptyList(), lint(code, environment.withoutComponents()))
    }

    @Test
    fun `reports a member extension on a component declared in a class that is not a component`() {
        val code =
            """
            $HEADER

            class Host {
                fun JButton.addCustomListener() {}

                @Composable
                fun Show(button: JButton) {
                    button.addCustomListener()
                }
            }
            """.trimIndent()

        val findings = lint(code)
        assertEquals(listOf("addCustomListener()"), findings.textsIn(code))
        assertEquals(
            "`addCustomListener` registers a listener from composable code. Recomposition can add it repeatedly. " +
                "Use `SwingModifier.listener` with a registration for this event.",
            findings.single().message,
        )
    }

    @Test
    fun `does not report a listener that the same effect removes on dispose`() {
        val code =
            composable(
                """
                DisposableEffect(button) {
                    val listener = java.awt.event.ActionListener { onClick() }
                    button.addActionListener(listener)
                    onDispose { button.removeActionListener(listener) }
                }
                """.trimIndent(),
            )

        assertEquals(emptyList(), lint(code).textsIn(code))
    }

    @Test
    fun `reports a listener when the effect removes a different one on dispose`() {
        val code =
            composable(
                """
                DisposableEffect(button) {
                    val first = java.awt.event.ActionListener { onClick() }
                    val second = java.awt.event.ActionListener { onClick() }
                    button.addActionListener(first)
                    onDispose { button.removeActionListener(second) }
                }
                """.trimIndent(),
            )

        assertEquals(listOf("addActionListener(first)"), lint(code).textsIn(code))
    }

    @Test
    fun `reports a backticked listener call and names it without backticks`() {
        val code = composable("panel.`addMouseListener`(null)")
        val finding = lint(code).single()

        assertEquals(listOf("`addMouseListener`(null)"), lint(code).textsIn(code))
        assertEquals(true, finding.message.startsWith("`addMouseListener` registers a listener"))
    }

    @Test
    fun `does not report a backticked listener call outside composition`() {
        val code =
            """
            $HEADER

            fun handler(panel: JPanel) {
                panel.`addMouseListener`(null)
            }
            """.trimIndent()

        assertEquals(emptyList(), lint(code).textsIn(code))
    }

    private fun lint(
        code: String,
        analysisEnvironment: KotlinEnvironmentContainer = environment,
    ) = assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("ListenerAddedInComposition"))
        .lintWithContext(
            analysisEnvironment,
            code,
            COMPOSABLE_STUBS,
            NODE_UPDATER_STUBS,
            UPDATING_NODE_STUBS,
            """
package androidx.compose.runtime

class DisposableEffectResult

class State<T>(val value: T)

@Composable
fun <T> rememberUpdatedState(value: T): State<T> = State(value)

class DisposableEffectScope {
    fun onDispose(onDisposeEffect: () -> Unit): DisposableEffectResult = DisposableEffectResult()
}

@Composable
fun DisposableEffect(key1: Any?, effect: DisposableEffectScope.() -> DisposableEffectResult) {}

@Composable
fun SideEffect(effect: () -> Unit) {}

@Composable
inline fun <T> remember(calculation: () -> T): T = calculation()
""",
        )

    companion object {
        private val environment = createEnvironment()

        private const val HEADER = """
package sample

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import java.awt.TrayIcon
import java.beans.PropertyChangeSupport
import javax.swing.JButton
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.Timer
import org.jetbrains.compose.swing.node.MenuNode
import org.jetbrains.compose.swing.node.SwingNode

class Registry {
    fun addChangeListener(action: () -> Unit) {}
}

@Composable
fun Wrapper(content: @Composable () -> Unit) {}

fun runLater(block: () -> Unit) {}
"""

        private fun composable(body: String): String =
            """
            $HEADER

            @Composable
            fun Show(
                button: JButton,
                frame: JFrame,
                panel: JPanel,
                tray: TrayIcon,
                timer: Timer,
                support: PropertyChangeSupport,
                registry: Registry,
                onClick: () -> Unit,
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
            code: String,
        ): Arguments = Arguments.of(label, code)

        private fun cleanBody(
            label: String,
            body: String,
        ): Arguments = clean(label, composable(body))

        @JvmStatic
        fun reported(): List<Arguments> = reportedFirst() + reportedRest() + reportedInFactories()

        private fun reportedFirst(): List<Arguments> =
            listOf(
                case(
                    "a listener added to a component parameter in the body",
                    "button.addActionListener { onClick() }",
                    "addActionListener { onClick() }",
                ),
                case(
                    "a window listener",
                    "frame.addWindowListener(null)",
                    "addWindowListener(null)",
                ),
                case(
                    "a listener added to a component created in the body",
                    "JPanel().addMouseListener(null)",
                    "addMouseListener(null)",
                ),
                case(
                    "a listener added on an implicit receiver",
                    "with(panel) { addComponentListener(null) }",
                    "addComponentListener(null)",
                ),
                case(
                    "a listener added in a calculation of remember",
                    "remember { panel.addMouseMotionListener(null) }",
                    "addMouseMotionListener(null)",
                ),
                case(
                    "a listener added in a calculation of rememberSaveable",
                    "rememberSaveable { panel.addMouseMotionListener(null) }",
                    "addMouseMotionListener(null)",
                ),
                case(
                    "a listener added in a calculation of retain",
                    "retain { panel.addMouseMotionListener(null) }",
                    "addMouseMotionListener(null)",
                ),
                case(
                    "a listener added in the content of a composable lambda",
                    "Wrapper { button.addChangeListener(null) }",
                    "addChangeListener(null)",
                ),
                case(
                    "a listener added in a DisposableEffect",
                    "DisposableEffect(button) { button.addActionListener { onClick() }; onDispose {} }",
                    "addActionListener { onClick() }",
                ),
            )

        private fun reportedRest(): List<Arguments> =
            listOf(
                case(
                    "a listener added in a SideEffect",
                    "SideEffect { panel.addFocusListener(null) }",
                    "addFocusListener(null)",
                ),
                case(
                    "a property change listener",
                    "panel.addPropertyChangeListener(null)",
                    "addPropertyChangeListener(null)",
                ),
                case(
                    "a listener added in a set block of a node update",
                    "SwingNode(factory = { JButton() }, " +
                        "update = { set(onClick) { value -> addActionListener { value() } } })",
                    "addActionListener { value() }",
                ),
                case(
                    "a listener added in an update block of a node update",
                    "SwingNode(factory = { JPanel() }, update = { update(onClick) { addMouseListener(null) } })",
                    "addMouseListener(null)",
                ),
                case(
                    "a listener added directly in a menu node update",
                    "MenuNode(factory = { JButton() }, update = { button.addActionListener { onClick() } })",
                    "addActionListener { onClick() }",
                ),
                case(
                    "a listener added in an update block after an init block",
                    "SwingNode(factory = { JPanel() }, " +
                        "update = { init { }; update(onClick) { addMouseListener(null) } })",
                    "addMouseListener(null)",
                ),
                case(
                    "a listener added in an inline lambda inside a reconcile block",
                    "SwingNode(factory = { JPanel() }, " +
                        "update = { reconcile { listOf(1).forEach { addMouseListener(null) } } })",
                    "addMouseListener(null)",
                ),
                case(
                    "each listener of several",
                    "button.addActionListener { onClick() }; panel.addMouseListener(null)",
                    "addActionListener { onClick() }",
                    "addMouseListener(null)",
                ),
            )

        private fun reportedInFactories(): List<Arguments> =
            listOf(
                case(
                    "a listener added to the factory result in also",
                    "SwingNode(factory = { JButton().also { it.addActionListener { onClick() } } })",
                    "addActionListener { onClick() }",
                ),
                case(
                    "a factory listener reading the latest callback",
                    "val latest = androidx.compose.runtime.rememberUpdatedState(onClick)\n" +
                        "SwingNode(factory = { JButton().apply { addActionListener { latest.value() } } })",
                    "addActionListener { latest.value() }",
                ),
                case(
                    "a listener on the local returned by the factory",
                    "MenuNode(factory = { val item = JButton(); item.addChangeListener { }; item })",
                    "addChangeListener { }",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = passedInComposition + passedOutsideComposition

        private val passedInComposition: List<Arguments> =
            listOf(
                cleanBody(
                    "a paired registration on a window without a modifier for the event",
                    "DisposableEffect(frame) { val listener = object : java.awt.event.WindowAdapter() {}\n" +
                        "frame.addWindowListener(listener); onDispose { frame.removeWindowListener(listener) } }",
                ),
                cleanBody("a call on a receiver that is not a component", "tray.addActionListener { onClick() }"),
                cleanBody("a call on a timer", "timer.addActionListener { onClick() }"),
                cleanBody("a call on a property change support", "support.addPropertyChangeListener(null)"),
                cleanBody("a listener function of an unrelated class", "registry.addChangeListener { onClick() }"),
                cleanBody("a call that is not an add listener", "panel.add(JButton())"),
                cleanBody("a remove call", "button.removeActionListener(null)"),
                cleanBody(
                    "a listener added in a callback held in a value",
                    "val callback = { button.addActionListener { onClick() } }",
                ),
                cleanBody(
                    "a listener added in a lambda handed to another function",
                    "runLater { panel.addMouseListener(null) }",
                ),
                cleanBody(
                    "a listener on a child of the factory result",
                    "SwingNode(factory = { JPanel().apply { add(JButton().apply { addActionListener { } }) } })",
                ),
                cleanBody(
                    "a listener on a captured component in a factory",
                    "SwingNode(factory = { JButton().also { button.addActionListener { } } })",
                ),
                cleanBody(
                    "a deferred action in a factory",
                    "SwingNode(factory = { JButton().apply { runLater { addActionListener { } } } })",
                ),
                cleanBody(
                    "a component registration without a matching modifier",
                    "SwingNode(factory = { javax.swing.JSlider().apply { addAncestorListener(null) } })",
                ),
                cleanBody(
                    "an unrelated overload of a supported event",
                    "class Button : JButton() { fun addActionListener(value: Int) {} }\n" +
                        "SwingNode(factory = { Button().apply { addActionListener(1) } })",
                ),
                cleanBody(
                    "a listener added inside a listener",
                    "val callback = { button.addActionListener { panel.addMouseListener(null) } }",
                ),
                cleanBody(
                    "a listener added in a lambda inside a node update block",
                    "SwingNode(factory = { JPanel() }, update = { init { runLater { addMouseListener(null) } } })",
                ),
                cleanBody(
                    "a listener installed before the first updater write",
                    "SwingNode(factory = { JButton() }, update = { init { addActionListener { onClick() } } })",
                ),
                cleanBody(
                    "a listener installed through also before the first updater write",
                    "SwingNode(factory = { JButton() }, update = { init { this.also { it.addActionListener { } } } })",
                ),
                cleanBody(
                    "a listener added to a captured component in an init block",
                    "SwingNode(factory = { JPanel() }, update = { init { button.addActionListener { onClick() } } })",
                ),
                cleanBody(
                    "a listener added in a lambda nested in an init block",
                    "SwingNode(factory = { JPanel() }, update = { init { with(button) { addActionListener { } } } })",
                ),
            )

        private val passedOutsideComposition: List<Arguments> =
            listOf(
                clean(
                    "a member extension on a non-component declared in a component",
                    """
                    $HEADER

                    class Host : JPanel() {
                        fun Registry.addCustomListener() {}

                        @Composable
                        fun Show(registry: Registry) {
                            registry.addCustomListener()
                        }
                    }
                    """.trimIndent(),
                ),
                clean(
                    "a listener added in a function that is not composable",
                    "$HEADER\nfun setUp(button: JButton) { button.addActionListener { } }",
                ),
                clean(
                    "a listener added in a class initializer",
                    "$HEADER\nclass Setup(button: JButton) { init { button.addActionListener { } } }",
                ),
                clean(
                    "a listener added in a property initializer",
                    "$HEADER\nval ready = JButton().also { it.addActionListener { } }",
                ),
                clean(
                    "a listener added in an effect of a function that is not composable",
                    "$HEADER\nfun setUp(button: JButton) { SideEffect { button.addActionListener { } } }",
                ),
            )
    }
}

internal fun KotlinEnvironmentContainer.withoutComponents(): KotlinEnvironmentContainer {
    val componentClasses = LabelStyleScope::class.java.protectionDomain.codeSource
    val components = Path.of(componentClasses.location.toURI())
    return KotlinEnvironmentContainer(javaSourceRoots, jvmClasspathRoots.filterNot { it == components })
}
