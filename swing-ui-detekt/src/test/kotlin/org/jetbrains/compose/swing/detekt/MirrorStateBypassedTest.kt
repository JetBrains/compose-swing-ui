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

class MirrorStateBypassedTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a value that a node binds by hand`(
        label: String,
        code: String,
        sites: List<String>,
    ) {
        assertEquals(sites, lint(code).textsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report a value that the mirror or the component alone settles`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), lint(code).textsIn(code), label)
    }

    @Test
    fun `says what is wrong, why and what to do instead`() {
        val finding = lint(checkBox("set(held) { isSelected = it }")).single()

        assertEquals(
            "This node copies a value the component holds out of a listener and writes it back from the " +
                "composition, without a `MirrorState`. The component is a second writer of that value, and a " +
                "hand-written guard cannot tell the composition's own write from the user's, so a change the caller " +
                "does not adopt either stands against the declaration or is overwritten and lost. Keep the value in " +
                "a mirror state: report the component's change through it from the listener and declare the value " +
                "through it in the update.",
            finding.message,
        )
    }

    @Test
    fun `does not report a listener that reads a property of another component`() {
        val code =
            inSample(
                """
                @Composable
                fun Pair(enabled: Boolean, other: JPanel) {
                    var held by remember { mutableStateOf(enabled) }
                    SwingNode(
                        factory = { JPanel() },
                        modifier = SwingModifier.changeListener<JPanel> { held = other.isEnabled },
                        update = { set(enabled) { isEnabled = it } },
                    )
                }
                """.trimIndent(),
            )

        assertEquals(emptyList(), lint(code).textsIn(code))
    }

    private fun lint(code: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("MirrorStateBypassed"))
            .lintWithContext(
                environment,
                code,
                COMPOSABLE_STUBS,
                RUNTIME_STUBS,
                NODE_UPDATER_STUBS,
                MIRROR_NODE_STUBS,
                MODIFIER_STUBS,
                LISTENER_STUBS,
                UPDATER_REPORT_STUBS,
            )

    companion object {
        private val environment = createEnvironment()

        /** The state, remember and effect functions of the Compose runtime that the cases use. */
        private const val RUNTIME_STUBS = """
package androidx.compose.runtime

import kotlin.reflect.KProperty

interface State<T> { val value: T }

interface MutableState<T> : State<T> { override var value: T }

fun <T> mutableStateOf(value: T): MutableState<T> = object : MutableState<T> { override var value: T = value }

@Composable
fun <T> remember(calculation: () -> T): T = calculation()

operator fun <T> State<T>.getValue(thisObj: Any?, property: KProperty<*>): T = value

operator fun <T> MutableState<T>.setValue(thisObj: Any?, property: KProperty<*>, value: T) { this.value = value }

@Composable
fun SideEffect(effect: () -> Unit) {}
"""

        /** `SwingNode` with a modifier, the mirror and its declaration, beside [NODE_UPDATER_STUBS]. */
        private const val MIRROR_NODE_STUBS = """
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.Composable
import java.awt.Component
import org.jetbrains.compose.swing.modifier.SwingModifier

@Composable
fun <T : Component> SwingNode(
    factory: () -> T,
    modifier: SwingModifier = SwingModifier,
    update: SwingNodeUpdater<T>.() -> Unit = {},
) {}

class MirrorState<V>(initial: V) {
    val value: V = initial

    fun observed(published: V): Boolean = true

    fun write(block: () -> Unit): Unit = block()
}

@Composable
fun <V> rememberMirrorState(initial: V): MirrorState<V> = MirrorState(initial)

fun MirrorState<*>.report(onChanged: () -> Unit): Unit = onChanged()

fun <C : Component, V> SwingNodeUpdater<C>.declare(
    value: V,
    mirror: MirrorState<V>,
    read: C.() -> V,
    write: C.(V) -> Unit,
) {}
"""

        /** A `report` on the node updater, which is not the mirror's `report`. */
        private const val UPDATER_REPORT_STUBS = """
package org.jetbrains.compose.swing.node

fun <T : java.awt.Component> SwingNodeUpdater<T>.report(onUpdate: () -> Unit): Unit = onUpdate()
"""

        /** The `SwingModifier` chain that the listener modifiers extend. */
        private const val MODIFIER_STUBS = """
package org.jetbrains.compose.swing.modifier

interface SwingModifier {
    companion object : SwingModifier
}
"""

        /** The listener modifiers the cases use. */
        private const val LISTENER_STUBS = """
package org.jetbrains.compose.swing.modifier.listener

import java.awt.Component
import java.awt.event.MouseEvent
import org.jetbrains.compose.swing.modifier.SwingModifier

fun <T : Component> SwingModifier.actionListener(onAction: T.() -> Unit): SwingModifier = this

fun <T : Component> SwingModifier.changeListener(onChange: T.() -> Unit): SwingModifier = this

fun <T : Component> SwingModifier.documentListener(onChange: T.() -> Unit): SwingModifier = this

fun <T : Component> SwingModifier.mouseListener(onClick: T.(MouseEvent) -> Unit): SwingModifier = this
"""

        private fun inSample(body: String): String =
            """
            package sample

            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.LaunchedEffect
            import androidx.compose.runtime.SideEffect
            import androidx.compose.runtime.getValue
            import androidx.compose.runtime.mutableStateOf
            import androidx.compose.runtime.remember
            import androidx.compose.runtime.setValue
            import javax.swing.JButton
            import javax.swing.JCheckBox
            import javax.swing.JPanel
            import javax.swing.JSlider
            import javax.swing.JTextField
            import org.jetbrains.compose.swing.modifier.SwingModifier
            import org.jetbrains.compose.swing.modifier.listener.actionListener
            import org.jetbrains.compose.swing.modifier.listener.changeListener
            import org.jetbrains.compose.swing.modifier.listener.documentListener
            import org.jetbrains.compose.swing.modifier.listener.mouseListener
            import org.jetbrains.compose.swing.node.SwingNode
            import org.jetbrains.compose.swing.node.declare
            import org.jetbrains.compose.swing.node.rememberMirrorState
            import org.jetbrains.compose.swing.node.report

            @Composable
            fun TextField(value: String, onValueChange: (String) -> Unit) {}

            class Stars : JPanel() {
                var rating: Int = 0
            }

            """.trimIndent() + "\n" + body

        private fun checkBox(update: String): String =
            inSample(
                """
                @Composable
                fun Agree(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
                    var held by remember { mutableStateOf(checked) }
                    SwingNode(
                        factory = { JCheckBox("Agree") },
                        modifier = SwingModifier.actionListener<JCheckBox> {
                            held = isSelected
                            onCheckedChange(isSelected)
                        },
                        update = { $update },
                    )
                }
                """.trimIndent(),
            )

        private fun slider(update: String): String =
            inSample(
                """
                @Composable
                fun Volume(current: Int, onChange: (Int) -> Unit) {
                    SwingNode(
                        factory = { JSlider() },
                        modifier = SwingModifier.changeListener<JSlider> { onChange(value) },
                        update = { $update },
                    )
                }
                """.trimIndent(),
            )

        @JvmStatic
        fun reported(): List<Arguments> = reportedInUpdate() + reportedInEffects()

        private fun reportedInUpdate(): List<Arguments> =
            reportedCopyAndWriteForms() + reportedUpdateBlocksAndCallbacks() + reportedStateHoldersAndSources() +
                reportedGetterCalls()

        private fun reportedCopyAndWriteForms(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a state copy in a listener and a compared write in update",
                    checkBox("set(held) { if (isSelected != it) isSelected = it }"),
                    listOf("isSelected = it"),
                ),
                Arguments.of(
                    "a state copy in a listener and a plain write in update",
                    checkBox("set(held) { isSelected = it }"),
                    listOf("isSelected = it"),
                ),
                Arguments.of(
                    "a write through this",
                    checkBox("set(held) { this.isSelected = it }"),
                    listOf("this.isSelected = it"),
                ),
                Arguments.of(
                    "a write by a setter call",
                    checkBox("set(held) { setSelected(it) }"),
                    listOf("setSelected(it)"),
                ),
            )

        private fun reportedUpdateBlocksAndCallbacks(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a write in an update block",
                    checkBox("update(held) { isSelected = it }"),
                    listOf("isSelected = it"),
                ),
                Arguments.of(
                    "a callback call in a listener and an echo guard in update",
                    slider("set(current) { if (value != it) value = it }"),
                    listOf("value = it"),
                ),
                Arguments.of(
                    "a property written repeatedly, at the first write only",
                    checkBox("set(held) { isSelected = it }; update(held) { isSelected = !it }"),
                    listOf("isSelected = it"),
                ),
                Arguments.of(
                    "a copy registered in an init block of update",
                    inSample(
                        """
                        @Composable
                        fun Agree(checked: Boolean) {
                            var held by remember { mutableStateOf(checked) }
                            SwingNode(
                                factory = { JCheckBox("Agree") },
                                update = {
                                    init { addItemListener { held = isSelected } }
                                    set(held) { isSelected = it }
                                },
                            )
                        }
                        """.trimIndent(),
                    ),
                    listOf("isSelected = it"),
                ),
            )

        private fun reportedStateHoldersAndSources(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a copy into the value of a state held in a val",
                    inSample(
                        """
                        @Composable
                        fun Volume(initial: Int) {
                            val held = remember { mutableStateOf(initial) }
                            SwingNode(
                                factory = { JSlider() },
                                modifier = SwingModifier.changeListener<JSlider> { held.value = value },
                                update = { set(held.value) { value = it } },
                            )
                        }
                        """.trimIndent(),
                    ),
                    listOf("value = it"),
                ),
                Arguments.of(
                    "a property read through a cast of the event source",
                    inSample(
                        """
                        @Composable
                        fun Volume(initial: Int) {
                            var held by remember { mutableStateOf(initial) }
                            SwingNode(
                                factory = { JSlider() },
                                modifier = SwingModifier.mouseListener<JSlider> { held = (it.source as JSlider).value },
                                update = { set(held) { value = it } },
                            )
                        }
                        """.trimIndent(),
                    ),
                    listOf("value = it"),
                ),
                Arguments.of(
                    "a text field that copies its text and writes it back",
                    inSample(
                        """
                        @Composable
                        fun Name(initial: String) {
                            var held by remember { mutableStateOf(initial) }
                            SwingNode(
                                factory = { JTextField() },
                                modifier = SwingModifier.documentListener<JTextField> { held = text },
                                update = { set(held) { text = it } },
                            )
                        }
                        """.trimIndent(),
                    ),
                    listOf("text = it"),
                ),
            )

        private fun reportedGetterCalls(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a getter call copied into state",
                    inSample(
                        """
                        @Composable
                        fun Name(initial: String) {
                            var held by remember { mutableStateOf(initial) }
                            SwingNode(
                                factory = { JTextField() },
                                modifier = SwingModifier.documentListener<JTextField> { held = getText() },
                                update = { set(held) { setText(it) } },
                            )
                        }
                        """.trimIndent(),
                    ),
                    listOf("setText(it)"),
                ),
                Arguments.of(
                    "a getter call passed to a callback",
                    inSample(
                        """
                        @Composable
                        fun Volume(current: Int, onChange: (Int) -> Unit) {
                            SwingNode(
                                factory = { JSlider() },
                                modifier = SwingModifier.changeListener<JSlider> { onChange(getValue()) },
                                update = { set(current) { value = it } },
                            )
                        }
                        """.trimIndent(),
                    ),
                    listOf("value = it"),
                ),
                Arguments.of(
                    "a hand-written echo beside a report on the node updater",
                    checkBox("set(held) { isSelected = it }; report { held = false }"),
                    listOf("isSelected = it"),
                ),
            )

        private fun reportedInEffects(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a state copy that a side effect writes back to the component",
                    inSample(
                        """
                        @Composable
                        fun Volume(slider: JSlider) {
                            var held by remember { mutableStateOf(0) }
                            SwingNode(
                                factory = { slider },
                                modifier = SwingModifier.changeListener<JSlider> { held = value },
                            )
                            SideEffect { slider.value = held }
                        }
                        """.trimIndent(),
                    ),
                    listOf("held = value"),
                ),
                Arguments.of(
                    "a state copy that a launched effect writes back to the component",
                    inSample(
                        """
                        @Composable
                        fun Volume(slider: JSlider) {
                            var held by remember { mutableStateOf(0) }
                            SwingNode(
                                factory = { slider },
                                modifier = SwingModifier.changeListener<JSlider> { held = value },
                                update = {},
                            )
                            LaunchedEffect(held) { slider.value = held }
                        }
                        """.trimIndent(),
                    ),
                    listOf("held = value"),
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = passedMirrors() + passedOthers()

        private fun passedMirrors(): List<Arguments> =
            listOf(
                Arguments.of(
                    "the same node written with a mirror state",
                    inSample(
                        """
                        @Composable
                        fun Agree(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
                            val mirror = rememberMirrorState(checked)
                            SwingNode(
                                factory = { JCheckBox("Agree") },
                                modifier = SwingModifier.actionListener<JCheckBox> {
                                    mirror.report { onCheckedChange(isSelected) }
                                },
                                update = {
                                    init { addItemListener { mirror.observed(isSelected) } }
                                    declare(checked, mirror, JCheckBox::isSelected, JCheckBox::setSelected)
                                },
                            )
                        }
                        """.trimIndent(),
                    ),
                ),
                Arguments.of(
                    "a write inside a mirror write",
                    inSample(
                        """
                        @Composable
                        fun Agree(checked: Boolean) {
                            val mirror = rememberMirrorState(checked)
                            var held by remember { mutableStateOf(checked) }
                            SwingNode(
                                factory = { JCheckBox("Agree") },
                                modifier = SwingModifier.actionListener<JCheckBox> { held = isSelected },
                                update = { set(held) { mirror.write { isSelected = it } } },
                            )
                        }
                        """.trimIndent(),
                    ),
                ),
                Arguments.of(
                    "a library wrapper over state the caller holds",
                    inSample(
                        """
                        @Composable
                        fun Name() {
                            var text by remember { mutableStateOf("") }
                            TextField(value = text, onValueChange = { text = it })
                        }
                        """.trimIndent(),
                    ),
                ),
            )

        private fun passedOthers(): List<Arguments> =
            passedUnchangedProperties() + passedUnrelatedWritesAndNodes() + passedUnrelatedListenerReads() +
                passedUnwrittenOrUnresolvedComponents() + passedEffectsOnOtherComponents()

        private fun passedUnchangedProperties(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a property that the component never changes itself",
                    inSample(
                        """
                        @Composable
                        fun Rating(rating: Int, onPick: (Int) -> Unit) {
                            SwingNode(
                                factory = { Stars() },
                                modifier = SwingModifier.mouseListener<Stars> { onPick(it.x) },
                                update = { set(rating) { this.rating = it } },
                            )
                        }
                        """.trimIndent(),
                    ),
                ),
                Arguments.of(
                    "a state copy of a property that update does not write",
                    checkBox("set(\"label\") { text = it }"),
                ),
                Arguments.of(
                    "a listener that reads the property and neither copies nor calls back",
                    inSample(
                        """
                        @Composable
                        fun Agree(checked: Boolean) {
                            SwingNode(
                                factory = { JCheckBox("Agree") },
                                modifier = SwingModifier.actionListener<JCheckBox> { val now = isSelected },
                                update = { set(checked) { isSelected = it } },
                            )
                        }
                        """.trimIndent(),
                    ),
                ),
            )

        private fun passedUnrelatedWritesAndNodes(): List<Arguments> =
            listOf(
                Arguments.of(
                    "an update that writes a property the listener never reads",
                    slider("set(\"tip\") { toolTipText = it }"),
                ),
                Arguments.of(
                    "a node without a listener",
                    inSample(
                        """
                        @Composable
                        fun Agree(checked: Boolean) {
                            SwingNode(factory = { JCheckBox("Agree") }, update = { set(checked) { isSelected = it } })
                        }
                        """.trimIndent(),
                    ),
                ),
                Arguments.of(
                    "a side effect that writes the component from other state",
                    inSample(
                        """
                        @Composable
                        fun Volume(slider: JSlider, other: Int) {
                            var held by remember { mutableStateOf(0) }
                            SwingNode(
                                factory = { slider },
                                modifier = SwingModifier.changeListener<JSlider> { held = value },
                            )
                            SideEffect { slider.value = other }
                        }
                        """.trimIndent(),
                    ),
                ),
            )

        private fun passedEffectsOnOtherComponents(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a side effect that writes another component from the copied state",
                    inSample(
                        """
                        @Composable
                        fun Mirror(field: JTextField, label: JTextField) {
                            var text by remember { mutableStateOf("") }
                            SwingNode(
                                factory = { field },
                                modifier = SwingModifier.documentListener<JTextField> { text = this.text },
                            )
                            SideEffect { label.text = text }
                        }
                        """.trimIndent(),
                    ),
                ),
                Arguments.of(
                    "a side effect that writes a component that the node builds itself",
                    inSample(
                        """
                        @Composable
                        fun Mirror(label: JTextField) {
                            var text by remember { mutableStateOf("") }
                            SwingNode(
                                factory = { JTextField() },
                                modifier = SwingModifier.documentListener<JTextField> { text = this.text },
                            )
                            SideEffect { label.text = text }
                        }
                        """.trimIndent(),
                    ),
                ),
            )

        private fun passedUnrelatedListenerReads(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a listener that reads a property and calls a callback that does not receive it",
                    inSample(
                        """
                        @Composable
                        fun Action(label: String, onActivated: () -> Unit) {
                            SwingNode(
                                factory = { JButton() },
                                modifier = SwingModifier.actionListener<JButton> {
                                    check(text.isNotEmpty())
                                    onActivated()
                                },
                                update = { set(label) { text = it } },
                            )
                        }
                        """.trimIndent(),
                    ),
                ),
                Arguments.of(
                    "a getter call on a receiver that is not a component",
                    inSample(
                        """
                        class Source { fun getRating(): Int = 0 }

                        @Composable
                        fun Rating(rating: Int, onPick: (Int) -> Unit) {
                            val source = Source()
                            SwingNode(
                                factory = { Stars() },
                                modifier = SwingModifier.actionListener<Stars> { onPick(source.getRating()) },
                                update = { set(rating) { this.rating = it } },
                            )
                        }
                        """.trimIndent(),
                    ),
                ),
            )

        private fun passedUnwrittenOrUnresolvedComponents(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a state copy that nothing writes back",
                    inSample(
                        """
                        @Composable
                        fun Volume(slider: JSlider) {
                            var held by remember { mutableStateOf(0) }
                            SwingNode(
                                factory = { slider },
                                modifier = SwingModifier.changeListener<JSlider> { held = value },
                            )
                            SideEffect { val seen = held }
                        }
                        """.trimIndent(),
                    ),
                ),
                Arguments.of(
                    "a node whose component type does not resolve",
                    inSample(
                        """
                        @Composable
                        fun Agree(checked: Boolean) {
                            var held by remember { mutableStateOf(checked) }
                            SwingNode(
                                factory = { Missing() },
                                modifier = SwingModifier.actionListener<JCheckBox> { held = isSelected },
                                update = { set(held) { isSelected = it } },
                            )
                        }
                        """.trimIndent(),
                    ),
                ),
            )
    }
}
