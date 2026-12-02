// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.listener.containerListener
import org.jetbrains.compose.swing.modifier.listener.propertyChangeListener
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Component
import javax.swing.JButton
import javax.swing.JInternalFrame
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MultipleDeclarationCompletionsTest {
    @Test
    fun completionsRegisteredDuringAttachAndUpdateBothRunOnce() = runComposeSwingTest {
        val log = mutableListOf<String>()
        val modifier = LoggingElement { log += it }
        setContent { Label("label", modifier = modifier) }
        awaitIdle()

        assertEquals(listOf("attach", "update"), log)
    }

    @Test
    fun aPropertyOnlyDelegateSettlesAtItsPositionBeforeALaterWriterOfTheSameProperty() = runComposeSwingTest {
        val heard = mutableListOf<Color?>()
        val completions = mutableListOf<Color?>()
        var color by mutableStateOf(Color.RED)
        val listener = SwingModifier.propertyChangeListener("foreground") { heard += it.newValue as Color? }
        val later = SwingModifier.property(ComponentProperties.foreground, Color.BLUE)
        val complete: (Component) -> Unit = { completions += it.foreground }
        setContent {
            SwingNode(
                factory = { JLabel().apply { foreground = Color.GREEN } },
                modifier = listener then PropertyOnlyDelegator(color, complete) then later,
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(Color.BLUE) { foreground }
        assertEquals(listOf(Color.RED, Color.BLUE), heard)
        assertEquals(listOf(Color.RED), completions)

        heard.clear()
        color = Color.ORANGE
        awaitIdle()

        label.assertProperty(Color.BLUE) { foreground }
        assertEquals(listOf(Color.ORANGE, Color.BLUE), heard)
        assertEquals(listOf(Color.RED, Color.ORANGE), completions)
    }

    @Test
    fun aCompletionRegisteredForADeclarationThatFailsDoesNotRun() {
        val completions = mutableListOf<String>()
        val failure =
            assertFailsWith<IllegalStateException> {
                runComposeSwingTest {
                    setContent {
                        SwingNode(factory = ::JLabel, modifier = RefusingDeclarer { completions += "declaration" })
                    }
                    awaitIdle()
                }
            }

        assertEquals(emptyList(), completions, "a refused declaration must not complete: ${failure.message}")
    }

    @Test
    fun aCompletionDoesNotRunWhenTheParentRefusesTheDelegatedLayout() {
        val completions = mutableListOf<String>()
        val failure =
            assertFailsWith<IllegalStateException> {
                runComposeSwingTest {
                    setContent {
                        SwingNode(factory = ::JPanel) {
                            SwingNode(factory = ::JLabel, modifier = LayoutDeclarer { completions += "layout" })
                        }
                    }
                    awaitIdle()
                }
            }

        assertContains(failure.message.orEmpty(), "compatible parent")
        assertEquals(emptyList(), completions)
    }

    @Test
    fun aCompletionDoesNotRunWhenAChangedGroupRefusesTheDelegatedLayout() {
        val completions = mutableListOf<String>()
        assertFailsWith<IllegalStateException> {
            runComposeSwingTest {
                var inserted by mutableStateOf(false)
                setContent {
                    SwingNode(factory = ::JPanel) {
                        val tag = if (inserted) "changed" else "initial"
                        VirtualSwingNode(Mark(tag, slot = 2, inheritable = true, protocol = MeasuringProtocol)) {
                            if (inserted) {
                                val properties = PropertyOnlyDelegator(Color.RED) { completions += "properties" }
                                val layout = LayoutDeclarer { completions += "layout" }
                                SwingNode(factory = ::JLabel, modifier = properties then layout)
                            }
                        }
                    }
                }

                inserted = true
                awaitIdle()
            }
        }

        assertEquals(listOf("properties"), completions)
    }

    @Test
    fun anAcceptedChildCompletesWhenTheChangedGroupRefusesALaterChild() {
        val completed = mutableListOf<String>()
        assertFailsWith<IllegalStateException> {
            runComposeSwingTest {
                var inserted by mutableStateOf(false)
                setContent {
                    SwingNode(factory = { MeasuringHost() }) {
                        val group = Mark(if (inserted) "changed" else "initial", 2, true, MeasuringProtocol)
                        VirtualSwingNode(group) {
                            if (inserted) {
                                SwingNode(factory = ::JLabel, modifier = LayoutDeclarer { completed += "accepted" })
                                val invalidMark = Mark("refused", 1, false, protocolOf("other"))
                                SwingNode(
                                    factory = ::JLabel,
                                    modifier = LayoutDeclarer(mark = invalidMark) { completed += "refused" },
                                )
                            }
                        }
                    }
                }

                inserted = true
                awaitIdle()
            }
        }

        assertEquals(listOf("accepted"), completed)
    }

    @Test
    fun aLaterChildLayoutCanReplaceAChangedGroupDeclaration() = runComposeSwingTest {
        var inserted by mutableStateOf(false)
        val completions = mutableListOf<String>()
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                val group =
                    if (inserted) {
                        Mark("group", slot = 2, inheritable = false, protocol = protocolOf("other"))
                    } else {
                        Mark("initial", slot = 2, inheritable = true, protocol = MeasuringProtocol)
                    }
                VirtualSwingNode(group) {
                    if (inserted) {
                        val layout = LayoutDeclarer { completions += "layout" }
                        val replacement =
                            Mark("replacement", slot = 2, inheritable = false, protocol = MeasuringProtocol)
                        SwingNode(factory = ::JLabel, modifier = layout then replacement)
                    }
                }
            }
        }

        inserted = true
        awaitIdle()

        onNodeOfType<MeasuringHost>().assertProperty(listOf("layout", "replacement")) {
            recording.tagsOf(components.single())
        }
        assertEquals(listOf("layout"), completions)
    }

    @Test
    fun aCompletionWaitsForTheReplacementDeclaredByALaterAttachment() = runComposeSwingTest {
        var inserted by mutableStateOf(false)
        val events = mutableListOf<String>()
        val first =
            LayoutDeclarer { component ->
                val host = component.parent as MeasuringHost
                assertEquals(listOf("layout", "replacement"), host.recording.tagsOf(component))
                events += "first completion"
            }
        val replacement =
            LayoutDeclarer(
                mark = Mark("replacement", slot = 2, inheritable = false, protocol = MeasuringProtocol),
                onDeclare = { events += "replacement declared" },
            ) {
                events += "replacement completion"
            }
        setContent {
            SwingNode(factory = { JInternalFrame().apply { contentPane = MeasuringHost() } }) {
                val group =
                    if (inserted) {
                        Mark("group", slot = 2, inheritable = false, protocol = protocolOf("other"))
                    } else {
                        Mark("initial", slot = 2, inheritable = true, protocol = MeasuringProtocol)
                    }
                VirtualSwingNode(group) {
                    if (inserted) {
                        VirtualSwingNode {
                            SwingNode(factory = ::JLabel, modifier = first then replacement)
                        }
                    }
                }
            }
        }

        inserted = true
        awaitIdle()

        assertEquals(listOf("replacement declared", "first completion", "replacement completion"), events)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun aStandingChildCompletesAfterTheChangedGroupPublishes(withdrawLayout: Boolean) = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val seen = mutableListOf<List<String>>()
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                val group = Mark(if (changed) "group changed" else "group initial", 2, true, MeasuringProtocol)
                VirtualSwingNode(group) {
                    val own =
                        if (changed && withdrawLayout) {
                            null
                        } else {
                            Mark(if (changed) "own changed" else "own initial", 1, false, MeasuringProtocol)
                        }
                    val modifier =
                        LayoutDeclarer(mark = own) { child ->
                            val host = child.parent as? MeasuringHost
                            if (host != null) seen += host.recording.tagsOf(child)
                        }
                    SwingNode(factory = ::JLabel, modifier = modifier)
                }
            }
        }
        awaitIdle()
        seen.clear()

        changed = true
        awaitIdle()

        val expected = if (withdrawLayout) listOf("group changed") else listOf("group changed", "own changed")
        assertEquals(listOf(expected), seen)
    }

    @Test
    fun layoutDeclaredByAnInstallationListenerCompletesAfterPublication() = runComposeSwingTest {
        var inserted by mutableStateOf(false)
        var onAdded: (() -> Unit)? = null
        val seen = mutableListOf<List<String>>()
        val modifier =
            LayoutOnInstallation(register = { onAdded = it }) { component ->
                val host = component.parent as MeasuringHost
                seen += host.recording.tagsOf(component)
            }
        setContent {
            SwingNode(
                factory = { MeasuringHost() },
                modifier = SwingModifier.containerListener(onComponentAdded = { onAdded?.invoke() }),
            ) {
                val group = Mark(if (inserted) "changed" else "initial", 2, true, MeasuringProtocol)
                VirtualSwingNode(group) {
                    if (inserted) SwingNode(factory = ::JLabel, modifier = modifier)
                }
            }
        }

        inserted = true
        awaitIdle()

        assertEquals(listOf(listOf("changed", "layout")), seen)
    }

    @Test
    fun aCompletionRunsOnceWhenTheParentAcceptsTheDelegatedLayout() = runComposeSwingTest {
        val completions = mutableListOf<String>()
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                SwingNode(factory = ::JLabel, modifier = LayoutDeclarer { completions += "layout" })
            }
        }

        onNodeOfType<MeasuringHost>().assertProperty(listOf("layout")) { recording.tagsOf(components.single()) }
        assertEquals(listOf("layout"), completions)
    }

    private data class LayoutOnInstallation(
        val register: (() -> Unit) -> Unit,
        val complete: (JLabel) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, LayoutOnInstallation.Node>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("complete" to complete)
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node(register, complete)

        override fun update(node: Node) = Unit

        class Node(
            private val register: (() -> Unit) -> Unit,
            private val complete: (JLabel) -> Unit,
        ) : DelegatingNode<JLabel>() {
            override fun onAttach() {
                register { declareElements(listOf(LayoutDeclarer(complete = complete))) }
            }
        }
    }

    private data class LayoutDeclarer(
        val mark: Mark? = Mark("layout", slot = 1, inheritable = false, protocol = MeasuringProtocol),
        val onDeclare: () -> Unit = {},
        val complete: (JLabel) -> Unit,
    ) : SwingModifier.NodeElement<JLabel, LayoutDeclarer.Node>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("complete" to complete)
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override val key: Any get() = mark?.key ?: 1

        override fun create(): Node = Node(mark, onDeclare, complete)

        override fun update(node: Node) = node.redeclare(mark)

        class Node(
            private var mark: Mark?,
            private val onDeclare: () -> Unit,
            private val complete: (JLabel) -> Unit,
        ) : DelegatingNode<JLabel>() {
            override fun onAttach() = declareLayout()

            fun redeclare(next: Mark?) {
                if (mark == next) return
                mark = next
                declareLayout()
            }

            private fun declareLayout() {
                onDeclare()
                declareLayoutElements(mark?.let(::listOf))
                afterDeclarationsApply { complete(component) }
            }
        }
    }

    private data class PropertyOnlyDelegator(
        val color: Color,
        val complete: (Component) -> Unit,
    ) : SwingModifier.NodeElement<Component, PropertyOnlyDelegator.Node>() {
        override val declaredValues: Map<String, Any?> get() = mapOf("color" to color, "complete" to complete)
        override val targetType: Class<Component> get() = Component::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node()

        override fun update(node: Node) = node.declare(color, complete)

        class Node : DelegatingNode<Component>() {
            fun declare(
                color: Color,
                complete: (Component) -> Unit,
            ) {
                declareProperties(listOf(ComponentProperty(ComponentProperties.foreground, color)))
                declareLayoutElements(emptyList())
                afterDeclarationsApply { complete(component) }
            }
        }
    }

    private data class RefusingDeclarer(
        val complete: () -> Unit,
    ) : SwingModifier.NodeElement<JLabel, RefusingDeclarer.Node>() {
        override val targetType: Class<JLabel> get() = JLabel::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node(complete)

        override fun update(node: Node) = Unit

        class Node(
            private val complete: () -> Unit,
        ) : DelegatingNode<JLabel>() {
            override fun onAttach() {
                afterDeclarationsApply(complete)
                declareElements(listOf(ButtonOnly))
            }
        }
    }

    private data object ButtonOnly : SwingModifier.NodeElement<JButton, SwingModifier.ComponentNode<JButton>>() {
        override val targetType: Class<JButton> get() = JButton::class.java
        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): SwingModifier.ComponentNode<JButton> = SwingModifier.ComponentNode()

        override fun update(node: SwingModifier.ComponentNode<JButton>) = Unit
    }

    private data class LoggingElement(
        val record: (String) -> Unit,
    ) : SwingModifier.NodeElement<Component, LoggingElement.Node>() {
        override val targetType: Class<Component> get() = Component::class.java

        override val heldProperties: Set<String> get() = emptySet()

        override fun create(): Node = Node(record)

        override fun update(node: Node) = node.registerFirstUpdate()

        class Node(
            private val record: (String) -> Unit,
        ) : DelegatingNode<Component>() {
            private var registeredUpdate = false

            override fun onAttach() {
                afterDeclarationsApply { record("attach") }
            }

            fun registerFirstUpdate() {
                if (registeredUpdate) return
                registeredUpdate = true
                afterDeclarationsApply { record("update") }
            }
        }
    }
}
