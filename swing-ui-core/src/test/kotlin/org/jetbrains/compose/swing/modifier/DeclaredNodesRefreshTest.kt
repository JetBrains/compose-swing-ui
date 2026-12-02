// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.CompositionLocalProvider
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
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val LocalStatic = staticCompositionLocalOf { "default" }

private val LocalDynamic = compositionLocalOf { "default" }

class DeclaredNodesRefreshTest {
    @Test
    fun aChangedPropertyAndAnInvalidatingNodeUpdateHandTheNodesOverOnce() {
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
    fun aPropertyChangedAtTheSamePositionIsWrittenAndHandsTheNodesOverOnce() {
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

    @Test
    fun anObservedPropertyHandsTheNodesOverToALaterEqualReader() = runComposeSwingTest {
        val tip = mutableStateOf("a")
        lateinit var reader: ReadingNode
        setContent {
            Panel {
                SwingNode(
                    factory = { ListeningPanel() },
                    modifier = SwingModifier.then(ObservedTooltip(tip)).then(ReadingElement { reader = it }),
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
    fun aCompositionLocalChangeThatRewritesANodeHandsTheNodesOver() = runComposeSwingTest {
        var value by mutableStateOf("a")
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                Panel {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(ConsumingAdditive("a")),
                    )
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(ConsumingAdditive("a", autoInvalidates = false)),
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

    @Test
    fun aChangedLocalDynamicThatRewritesANodeHandsTheNodesOverOnce() = runComposeSwingTest {
        var value by mutableStateOf("hello")
        setContent {
            CompositionLocalProvider(LocalDynamic provides value) {
                Panel {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(DynamicConsumingAdditive("a")),
                    )
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(DynamicConsumingAdditive("a", autoInvalidates = false)),
                    )
                }
            }
        }

        value = "changed"
        awaitIdle()

        onAllNodesOfType<ListeningPanel>()[0].assertProperty(
            2,
            "the needed node hands over once for the local change",
        ) { received.size }
        onAllNodesOfType<ListeningPanel>()[1].assertProperty(
            1,
            "the node owns its update invalidation",
        ) { received.size }
    }

    @Test
    fun aStaticLocalRefreshOfAnAutoInvalidatingNodeHandsTheDeclaredNodesOver() = runComposeSwingTest {
        var value by mutableStateOf("first")
        lateinit var node: KeyedStaticConsumerNode
        val element = KeyedStaticConsumerElement { node = it }
        setContent {
            CompositionLocalProvider(LocalStatic provides value) {
                Panel {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier =
                            SwingModifier.then(element).then(
                                Additive("step", autoInvalidates = false),
                            ),
                    )
                }
            }
        }
        onNodeOfType<ListeningPanel>().assertProperty(listOf(listOf("first", "step"))) { received }
        assertEquals("first", node.label)

        value = "changed"
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("first", "step"), listOf("changed", "step")),
        ) { received }
        assertEquals("changed", node.label)
    }

    @Test
    fun aDynamicLocalRefreshOfAnAutoInvalidatingNodeHandsTheDeclaredNodesOver() = runComposeSwingTest {
        var value by mutableStateOf("first")
        lateinit var node: KeyedDynamicConsumerNode
        val element = KeyedDynamicConsumerElement { node = it }
        setContent {
            CompositionLocalProvider(LocalDynamic provides value) {
                Panel {
                    SwingNode(
                        factory = { ListeningPanel() },
                        modifier = SwingModifier.then(element).then(Additive("step", autoInvalidates = false)),
                    )
                }
            }
        }
        onNodeOfType<ListeningPanel>().assertProperty(listOf(listOf("first", "step"))) { received }
        assertEquals("first", node.label)

        value = "changed"
        awaitIdle()

        onNodeOfType<ListeningPanel>().assertProperty(
            listOf(listOf("first", "step"), listOf("changed", "step")),
        ) { received }
        assertEquals("changed", node.label)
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

/** Updates its node when a static composition local changes. */
private class ConsumingAdditive(
    private val label: String,
    private val autoInvalidates: Boolean = true,
) : SwingModifier.NodeElement<Component, ConsumingLabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label, "autoInvalidates" to autoInvalidates)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ConsumingLabelNode = ConsumingLabelNode(autoInvalidates)

    override fun update(node: ConsumingLabelNode) {
        node.label = label
    }

    override fun equals(other: Any?): Boolean = other is ConsumingAdditive && other.label == label

    override fun hashCode(): Int = label.hashCode()
}

private class ConsumingLabelNode(
    autoInvalidates: Boolean,
) : LabelNode(autoInvalidates),
    CompositionLocalConsumerModifierNode

/** Reads [LocalDynamic] on update. */
private class DynamicConsumingAdditive(
    private val label: String,
    private val autoInvalidates: Boolean = true,
) : SwingModifier.NodeElement<Component, DynamicConsumingLabelNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("label" to label, "autoInvalidates" to autoInvalidates)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): DynamicConsumingLabelNode = DynamicConsumingLabelNode(autoInvalidates)

    override fun update(node: DynamicConsumingLabelNode) {
        node.label = "$label:${node.currentValueOf(LocalDynamic)}"
    }

    override fun equals(other: Any?): Boolean = other is DynamicConsumingAdditive && other.label == label

    override fun hashCode(): Int = label.hashCode()
}

private class DynamicConsumingLabelNode(
    autoInvalidates: Boolean,
) : LabelNode(autoInvalidates),
    CompositionLocalConsumerModifierNode

private class KeyedStaticConsumerElement(
    private val onCreate: (KeyedStaticConsumerNode) -> Unit,
) : SwingModifier.NodeElement<Component, KeyedStaticConsumerNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): KeyedStaticConsumerNode = KeyedStaticConsumerNode().also(onCreate)

    override fun update(node: KeyedStaticConsumerNode) {
        node.label = node.currentValueOf(LocalStatic)
    }

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class KeyedStaticConsumerNode :
    LabelNode(),
    CompositionLocalConsumerModifierNode

private class KeyedDynamicConsumerElement(
    private val onCreate: (KeyedDynamicConsumerNode) -> Unit,
) : SwingModifier.NodeElement<Component, KeyedDynamicConsumerNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): KeyedDynamicConsumerNode = KeyedDynamicConsumerNode().also(onCreate)

    override fun update(node: KeyedDynamicConsumerNode) {
        node.label = node.currentValueOf(LocalDynamic)
    }

    override fun equals(other: Any?): Boolean = other === this

    override fun hashCode(): Int = System.identityHashCode(this)
}

private class KeyedDynamicConsumerNode :
    LabelNode(),
    CompositionLocalConsumerModifierNode
