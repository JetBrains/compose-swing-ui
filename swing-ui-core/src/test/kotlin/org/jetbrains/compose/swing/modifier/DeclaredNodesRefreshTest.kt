// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.attachedChild
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.runSwingTest
import org.jetbrains.compose.swing.style.PlainProbe
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val LocalStatic = staticCompositionLocalOf { "default" }

private val LocalDynamic = compositionLocalOf { "default" }

class DeclaredNodesRefreshTest {
    @Test
    fun aChangedPropertyAndAnInvalidatingNodeUpdateHandTheNodesOverOnce() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        val writes = AtomicInteger()
        child.applyModifierDiff(
            SwingModifier
                .then(CountingElement("kept", writes))
                .then(Additive("a"))
                .property(ComponentProperties.opaque, false),
        )

        child.applyModifierDiff(
            SwingModifier
                .then(CountingElement("kept", writes))
                .then(Additive("b"))
                .property(ComponentProperties.opaque, true),
        )

        assertTrue(child.component.isOpaque, "the property takes its new value")
        assertEquals(
            listOf(listOf("kept", "a", "PropertyNode"), listOf("kept", "b", "PropertyNode")),
            child.component.received,
        )
        assertEquals(
            1,
            writes.get(),
            "the equal starting element updates only on attachment",
        )
        owner.dispose()
    }

    @Test
    fun aPropertyChangedAtTheSamePositionIsWrittenAndHandsTheNodesOverOnce() = runSwingTest {
        val owner = TestCompositionOwner()
        val child = attachedChild(owner, ListeningPanel())
        child.applyModifierDiff(SwingModifier.then(Additive("a")).property(ComponentProperties.opaque, false))

        child.applyModifierDiff(SwingModifier.then(Additive("a")).property(ComponentProperties.opaque, true))

        assertTrue(child.component.isOpaque, "the property takes its new value")
        assertEquals(
            listOf(listOf("a", "PropertyNode"), listOf("a", "PropertyNode")),
            child.component.received,
            "the contributing node hands the nodes over once",
        )
        owner.dispose()
    }

    @Test
    fun aRecomposedPropertyHandsTheNodesOverToALaterEqualReader() = runComposeSwingTest {
        var tip by mutableStateOf("a")
        lateinit var reader: ReadingNode
        setContent {
            Panel {
                SwingNode(
                    factory = { ListeningPanel() },
                    modifier =
                        SwingModifier
                            .property(ComponentProperties.toolTipText, tip)
                            .then(ReadingElement { reader = it }),
                )
            }
        }
        onNodeOfType<ListeningPanel>().assertProperty(1) { received.size }
        assertEquals("a", reader.seen)

        tip = "b"
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(2, "the contributing node hands over") { received.size }
        onNodeOfType<ListeningPanel>().assertProperty("b") { toolTipText }
        assertEquals("b", reader.seen, "the equal reader after the write reads the new tooltip")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun anObservedPropertyHandsTheNodesOverToALaterEqualReader(fromStyle: Boolean) = runComposeSwingTest {
        val tip = mutableStateOf("a")
        val styleTooltip = stylePropertyOf(ComponentProperties.toolTipText)
        lateinit var reader: ReadingNode
        setContent {
            Panel {
                SwingNode(
                    factory = { ListeningPanel() },
                    modifier =
                        (
                            if (fromStyle) {
                                SwingModifier.styleable(PlainProbe) { styleTooltip.provide(tip.value.trim()) }
                            } else {
                                SwingModifier then ObservedTooltip(tip)
                            }
                        ).then(ReadingElement { reader = it }),
                )
            }
        }
        onNodeOfType<ListeningPanel>().assertProperty(1) { received.size }
        assertEquals("a", reader.seen)

        tip.value = "b"
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(2, "the contributing node hands over") { received.size }
        onNodeOfType<ListeningPanel>().assertProperty("b") { toolTipText }
        assertEquals("b", reader.seen, "the equal reader after the write reads the new tooltip")

        tip.value = "b "
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(3, "an equal contribution also hands over") { received.size }
        onNodeOfType<ListeningPanel>().assertProperty("b") { toolTipText }
    }

    @Test
    fun aStaticLocalChangeHandsPaintNodesOver() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                Panel {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(LocalPaintElement("a")),
                    )
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(LocalPaintElement("a", autoInvalidates = false)),
                    )
                }
            }
        }

        value = "changed"
        awaitIdle()

        onAllNodesOfType<ListeningPanel>()[0].assertProperty(
            listOf(listOf("a"), listOf("a")),
            "a needed node hands over",
        ) { received }
        onAllNodesOfType<ListeningPanel>()[1].assertProperty(
            listOf(listOf("a")),
            "the node owns its update invalidation",
        ) { received }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("localKinds")
    fun aChangedLocalInAPropertyHandsOverTheLaterReader(local: ProvidableCompositionLocal<String>) =
        runComposeSwingTest {
            var value by mutableStateOf("first")
            lateinit var reader: ReadingNode
            setContent {
                CompositionLocalProvider(local provides value) {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(LocalTooltip(local)).then(ReadingElement { reader = it }),
                    )
                }
            }
            onNodeOfType<ListeningPanel>().assertProperty(1) { received.size }
            assertEquals("first", reader.seen)

            value = "changed"
            awaitIdle()

            onNodeOfType<ListeningPanel>().assertProperty(2) { received.size }
            onNodeOfType<ListeningPanel>().assertProperty("changed") { toolTipText }
            assertEquals("changed", reader.seen)
        }

    companion object {
        @JvmStatic
        fun localKinds(): List<Arguments> = listOf(
            Arguments.of(Named.of("dynamic local", LocalDynamic)),
            Arguments.of(Named.of("static local", LocalStatic)),
        )
    }
}

/** Contributes the trimmed tooltip while properties resolve. */
private class ObservedTooltip(
    private val text: State<String>,
) : SwingModifier.NodeElement<Component, ObservedTooltipNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, State<String>> get() = mapOf("text" to text)

    override fun create(): ObservedTooltipNode = ObservedTooltipNode(text)

    override fun update(node: ObservedTooltipNode) = Unit

    override fun equals(other: Any?): Boolean = other is ObservedTooltip && other.text === text

    override fun hashCode(): Int = System.identityHashCode(text)
}

private class ObservedTooltipNode(
    private val text: State<String>,
) : SwingModifier.ComponentNode<Component>(),
    PropertyModifierNode {
    override fun ComponentPropertyScope.applyProperties() {
        set(ComponentProperties.toolTipText, text.value.trim())
    }
}

/** Every instance is equal, so a node it created is never updated, only resolved. */
private class ReadingElement(
    private val onCreate: (ReadingNode) -> Unit,
) : SwingModifier.NodeElement<Component, ReadingNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ReadingNode = ReadingNode().also(onCreate)

    override fun update(node: ReadingNode) = Unit

    override fun equals(other: Any?): Boolean = other is ReadingElement

    override fun hashCode(): Int = ReadingElement::class.hashCode()
}

private class ReadingNode :
    SwingModifier.ComponentNode<Component>(),
    PropertyModifierNode {
    /** The tooltip the last resolution read through this node. */
    var seen: String? = null

    override fun ComponentPropertyScope.applyProperties() {
        seen = get(ComponentProperties.toolTipText)
    }
}

/** Counts updates to a node with a stable [label]. */
private class CountingElement(
    private val label: String,
    private val writes: AtomicInteger,
) : SwingModifier.NodeElement<Component, LabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label, "writes" to writes)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): LabelNode = LabelNode()

    override fun update(node: LabelNode) {
        writes.incrementAndGet()
        node.label = label
    }

    override fun equals(other: Any?): Boolean =
        other is CountingElement && other.label == label && other.writes === writes

    override fun hashCode(): Int = 31 * label.hashCode() + System.identityHashCode(writes)
}

private data class LocalPaintElement(
    private val label: String,
    private val autoInvalidates: Boolean = true,
) : SwingModifier.NodeElement<Component, ConsumingLabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label, "autoInvalidates" to autoInvalidates)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ConsumingLabelNode = ConsumingLabelNode(autoInvalidates)

    override fun update(node: ConsumingLabelNode) {
        node.label = label
    }
}

private class ConsumingLabelNode(
    autoInvalidates: Boolean,
) : LabelNode(autoInvalidates),
    CompositionLocalConsumerModifierNode

private data class LocalTooltip(
    private val local: CompositionLocal<String>,
) : SwingModifier.NodeElement<Component, LocalTooltip.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("local" to local)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): Node = Node(local)

    override fun update(node: Node) = Unit

    class Node(
        private val local: CompositionLocal<String>,
    ) : SwingModifier.ComponentNode<Component>(),
        CompositionLocalConsumerModifierNode,
        PropertyModifierNode {
        override fun ComponentPropertyScope.applyProperties() {
            set(ComponentProperties.toolTipText, currentValueOf(local))
        }
    }
}
