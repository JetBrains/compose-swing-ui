// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentProperty
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DeclaredLayoutLabel
import org.jetbrains.compose.swing.node.InsetLayout
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Color
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.milliseconds

class StyleDeclarationOrderTest {
    @Test
    fun declarationReadsReuseTheSnapshotUntilTheNextWrite() {
        val collector = StyleCollector(StyleNode(SwatchKind))
        val foreground = ComponentProperty(ComponentProperties.foreground, Color.RED)
        val background = ComponentProperty(ComponentProperties.background, Color.WHITE)
        val replacement = ComponentProperty(ComponentProperties.foreground, Color.BLUE)
        collector.declare(foreground)
        collector.declare(background)

        val before = collector.collection.declarations
        assertSame(before, collector.collection.declarations)

        collector.declare(replacement)

        val after = collector.collection.declarations
        assertEquals(listOf(foreground, background), before)
        assertEquals(listOf(background, replacement), after)
        assertSame(after, collector.collection.declarations)
    }

    @Test
    fun removingALaterOverrideReplaysTheCustomStyleNameBeforeItsChangedForeground() = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val writes = mutableListOf<String>()
        setContent {
            val color = if (changed) Color.BLUE else Color.RED
            val modifier =
                SwingModifier.styleable {
                    StyledLocalNameProperty.provide(Unit)
                    StyledForegroundWriterProperty.provide(color)
                }
            SwingNode(
                factory = { recordingLabel(writes).apply { name = "initial" } },
                modifier = if (changed) modifier else modifier then AdditiveNameWriter("override"),
            )
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("override") { name }
        label.assertProperty(Color.RED) { foreground }
        writes.clear()

        changed = true
        awaitIdle()

        assertEquals(listOf("name=style:default", "foreground=${Color.BLUE}"), writes)
        label.assertProperty("style:default") { name }
        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun removingAnEarlierWriterReplaysTheStyleNameBeforeItsChangedForeground() = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val writes = mutableListOf<String>()
        setContent {
            val earlier = if (changed) SwingModifier else SwingModifier then AdditiveNameWriter("additive")
            val color = if (changed) Color.BLUE else Color.RED
            SwingNode(
                factory = { recordingLabel(writes) },
                modifier =
                    earlier.styleable {
                        StyledNameProperty.provide("styled")
                        foreground(color)
                    },
            )
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("styled") { name }
        label.assertProperty(Color.RED) { foreground }
        writes.clear()

        changed = true
        awaitIdle()

        assertEquals(listOf("name=styled", "foreground=${Color.BLUE}"), writes.takeLast(2))
        label.assertProperty("styled") { name }
        label.assertProperty(Color.BLUE) { foreground }
    }

    @Test
    fun aChangedStaticLocalWritesTheStyleElementBeforeTheDirectAdditiveElementOnceEach() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val writes = mutableListOf<String>()
        val style = SwingStyle<ContainerStyleScope> { StyledLocalNameProperty.provide(Unit) }
        setContent {
            CompositionLocalProvider(LocalName provides value) {
                SwingNode(
                    factory = { recordingLabel(writes) },
                    modifier = SwingModifier.styleable(style) then LocalNameWriter("direct", additive = true),
                )
            }
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("direct:first") { name }
        writes.clear()

        value = "second"
        awaitIdle()

        assertEquals(listOf("name=style:second", "name=direct:second"), writes)
        label.assertProperty("direct:second") { name }
    }

    @Test
    fun aChangedStaticLocalResolvesTheStyleBeforeItsLocalConsumerAndLaterWriters() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val writes = mutableListOf<String>()
        val style =
            SwingStyle<ContainerStyleScope> {
                StyledForegroundProperty.provide(if (LocalName.currentValue == "second") Color.BLUE else Color.RED)
                ElementLocalNameProperty.provide(Unit)
            }
        setContent {
            CompositionLocalProvider(LocalName provides value) {
                SwingNode(
                    factory = { recordingLabel(writes) },
                    modifier = SwingModifier.styleable(style) then LocalNameWriter("direct", additive = true),
                )
            }
        }
        val label = onNodeOfType<RecordingLabel>()
        label.assertProperty("direct:first") { name }
        writes.clear()

        value = "second"
        awaitIdle()

        assertEquals(listOf("foreground=${Color.BLUE}", "name=element:second", "name=direct:second"), writes)
        label.assertProperty("direct:second") { name }
    }

    @Test
    fun anInheritedLocalReplaysWritersInDeclarationOrderAcrossANestedComposition() = runComposeSwingTest {
        var value by mutableStateOf("first")
        val inheritedName = compositionLocalOf { "default" }
        val writes = mutableListOf<String>()
        val styledName = stylePropertyOf<Unit> { LocalNameWriter("style", local = inheritedName) }
        val style = SwingStyle<ContainerStyleScope> { styledName.provide(Unit) }
        lateinit var parentContext: CompositionContext
        setContent {
            CompositionLocalProvider(inheritedName provides value) {
                parentContext = rememberCompositionContext()
            }
        }

        val handle =
            JPanel().setContent(parent = parentContext) {
                SwingNode(
                    factory = { recordingLabel(writes) },
                    modifier =
                        SwingModifier.styleable(style) then
                            LocalNameWriter("direct", additive = true, local = inheritedName),
                )
            }
        try {
            awaitIdle()
            val label = onNodeOfType<RecordingLabel>()
            label.assertProperty("direct:first") { name }
            writes.clear()

            value = "second"
            awaitIdle()

            assertEquals(listOf("name=style:second", "name=direct:second"), writes)
            label.assertProperty("direct:second") { name }
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun anElementInsertedBeforeAStandingCustomElementKeepsItsNode() = runComposeSwingTest {
        var withEarlier by mutableStateOf(false)
        val events = mutableListOf<String>()
        val earlier = stylePropertyOf<Unit> { EarlierElement }
        val standing = stylePropertyOf<Unit> { StandingElement(events) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable {
                        if (withEarlier) earlier.provide(Unit)
                        standing.provide(Unit)
                    },
            )
        }
        onNodeOfType<JLabel>()
        assertEquals(listOf("attach"), events)

        withEarlier = true
        awaitIdle()

        // The node of the unchanged element stays; it is neither detached nor created again.
        assertEquals(listOf("attach"), events)
    }

    @Test
    fun anElementInsertedBetweenTwoStandingElementsLeavesBothNodesAttached() = runComposeSwingTest {
        var withMiddle by mutableStateOf(false)
        val events = mutableListOf<String>()
        val first = stylePropertyOf<String> { TaggedElement("first", it, events) }
        val middle = stylePropertyOf<String> { TaggedElement("middle", it, events) }
        val last = stylePropertyOf<String> { TaggedElement("last", it, events) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable {
                        first.provide("first")
                        if (withMiddle) middle.provide("middle")
                        last.provide("last")
                    },
            )
        }
        val label = onNodeOfType<JLabel>()
        assertEquals(listOf("attach:first", "attach:last"), events)
        events.clear()

        withMiddle = true
        awaitIdle()

        assertEquals(listOf("attach:middle"), events)
        label.assertProperty("last") { name }
    }

    @Test
    fun removingTheMiddleElementDetachesOnlyItsNode() = runComposeSwingTest {
        var withMiddle by mutableStateOf(true)
        val events = mutableListOf<String>()
        val first = stylePropertyOf<String> { TaggedElement("first", it, events) }
        val middle = stylePropertyOf<String> { TaggedElement("middle", it, events) }
        val last = stylePropertyOf<String> { TaggedElement("last", it, events) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable {
                        first.provide("first")
                        if (withMiddle) middle.provide("middle")
                        last.provide("last")
                    },
            )
        }
        val label = onNodeOfType<JLabel>()
        assertEquals(listOf("attach:first", "attach:middle", "attach:last"), events)
        events.clear()

        withMiddle = false
        awaitIdle()

        assertEquals(listOf("detach:middle"), events)
        label.assertProperty("last") { name }
    }

    @Test
    fun removingTheFirstOfTwoElementsOfOneClassKeepsTheNodeOfTheOther() = runComposeSwingTest {
        var withFirst by mutableStateOf(true)
        val events = mutableListOf<String>()
        val first = stylePropertyOf<String> { TaggedElement("first", it, events) }
        val second = stylePropertyOf<String> { TaggedElement("second", it, events) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable {
                        if (withFirst) first.provide("first")
                        second.provide("second")
                    },
            )
        }
        val label = onNodeOfType<JLabel>()
        assertEquals(listOf("attach:first", "attach:second"), events)
        events.clear()

        withFirst = false
        awaitIdle()

        assertEquals(listOf("detach:first"), events)
        label.assertProperty("second") { name }
    }

    @Test
    fun theLaterOfTwoElementsWritingOnePropertyWinsAfterAnInsertionBeforeBoth() = runComposeSwingTest {
        var withZero by mutableStateOf(false)
        val events = mutableListOf<String>()
        val zero = stylePropertyOf<String> { TaggedElement("zero", it, events) }
        val one = stylePropertyOf<String> { TaggedElement("one", it, events) }
        val two = stylePropertyOf<String> { TaggedElement("two", it, events) }
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.styleable {
                        if (withZero) zero.provide("zero")
                        one.provide("one")
                        two.provide("two")
                    },
            )
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty("two") { name }

        withZero = true
        awaitIdle()

        label.assertProperty("two") { name }
    }

    @Test
    fun aCustomElementLeavingAfterItsExitKeepsTheLayoutDeclaration() = runComposeSwingTest {
        var withFirst by mutableStateOf(true)
        val events = mutableListOf<String>()
        val first = stylePropertyOf<String> { TaggedElement("first", it, events) }
        val second = stylePropertyOf<String> { TaggedElement("second", it, events) }
        setContent {
            SwingNode(factory = { JPanel(InsetLayout()) }) {
                SwingNode(
                    factory = { DeclaredLayoutLabel() },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                                if (withFirst) first.provide("first")
                            }
                            second.provide("second")
                            InsetProperty.provide(1)
                        },
                )
            }
        }
        val label = onNodeOfType<DeclaredLayoutLabel>().fetch()
        awaitIdle()
        val layout = label.declared.single()

        mainClock.autoAdvance = false
        withFirst = false
        awaitIdle()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)

        assertEquals(listOf(layout), label.declared)
        assertEquals(1, (layout as InsetNode).amount)
    }
}

private val LocalName = staticCompositionLocalOf { "default" }

private val StyledLocalNameProperty = stylePropertyOf<Unit> { LocalNameWriter("style") }
private val ElementLocalNameProperty = stylePropertyOf<Unit> { LocalNameWriter("element") }
private val StyledForegroundWriterProperty = stylePropertyOf(::StyledForeground)
private val StyledForegroundProperty = stylePropertyOf(ComponentProperties.foreground)

private val NameDescriptor =
    ComponentPropertyDescriptor<JLabel, String?>("name", { it.name }, { label, value -> label.name = value })

private val StyledNameProperty = stylePropertyOf(NameDescriptor)

private data class StyledForeground(
    private val color: Color,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = ComponentProperties.foreground.name

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(ComponentProperties.foreground)

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        node.component.foreground = color
    }
}

private data class AdditiveNameWriter(
    private val value: String,
) : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = "additiveName"

    override val declaredValues get() = mapOf("name" to value)

    override val additive: Boolean get() = true

    override val heldProperties: Set<String>
        get() = setOf(NameDescriptor.name, "nameA", "nameB")

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(NameDescriptor)

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        node.component.name = value
    }
}

private data class LocalNameWriter(
    private val source: String,
    override val additive: Boolean = false,
    private val local: CompositionLocal<String> = LocalName,
) : SwingModifier.NodeElement<JLabel, LocalNameWriter.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = NameDescriptor.name

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(NameDescriptor)

    override fun create(): Node = Node()

    override fun update(node: Node) {
        node.component.name = "$source:${node.currentValueOf(local)}"
    }

    class Node :
        SwingModifier.ComponentNode<JLabel>(),
        CompositionLocalConsumerModifierNode
}

private fun recordingLabel(writes: MutableList<String>) = RecordingLabel().also { it.onWrite = writes::add }

private class RecordingLabel : JLabel() {
    var onWrite: ((String) -> Unit)? = null

    override fun setName(name: String?) {
        super.setName(name)
        onWrite?.invoke("name=$name")
    }

    override fun setForeground(foreground: Color?) {
        super.setForeground(foreground)
        onWrite?.invoke("foreground=$foreground")
    }
}

private object EarlierElement : SwingModifier.NodeElement<JLabel, SwingModifier.ComponentNode<JLabel>>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = "name"

    override val restores: RestorePolicy get() = RestorePolicy.None

    override fun create(): SwingModifier.ComponentNode<JLabel> = SwingModifier.ComponentNode()

    override fun update(node: SwingModifier.ComponentNode<JLabel>) {
        node.component.name = "earlier"
    }

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private data class StandingElement(
    private val events: MutableList<String>,
) : SwingModifier.NodeElement<JLabel, StandingElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val name: String get() = "toolTipText"

    override val restores: RestorePolicy get() = RestorePolicy.None

    override fun create(): Node = Node(events)

    override fun update(node: Node) {
        node.component.toolTipText = "standing"
    }

    class Node(
        private val events: MutableList<String>,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() {
            events += "attach"
        }

        override fun onDetach() {
            events += "detach"
        }
    }
}

/** Writes [value] to the component name and records the lifecycle of its node under [tag]. */
private data class TaggedElement(
    private val tag: String,
    private val value: String,
    private val events: MutableList<String>,
) : SwingModifier.NodeElement<JLabel, TaggedElement.Node>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val key: String get() = tag

    override val name: String get() = NameDescriptor.name

    override val overwrites: List<ComponentPropertyDescriptor<JLabel, *>> get() = listOf(NameDescriptor)

    override fun create(): Node = Node(tag, events)

    override fun update(node: Node) {
        node.component.name = value
    }

    class Node(
        private val tag: String,
        private val events: MutableList<String>,
    ) : SwingModifier.ComponentNode<JLabel>() {
        override fun onAttach() {
            events += "attach:$tag"
        }

        override fun onDetach() {
            events += "detach:$tag"
        }
    }
}
