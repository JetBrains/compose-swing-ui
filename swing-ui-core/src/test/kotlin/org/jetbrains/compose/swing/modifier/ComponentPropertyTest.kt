// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.AllComponents
import org.jetbrains.compose.swing.style.BorderDescriptor
import org.jetbrains.compose.swing.style.BorderSpec
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.enabled
import org.jetbrains.compose.swing.style.size
import org.jetbrains.compose.swing.style.stylePropertyOf
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Component
import java.awt.Dimension
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.border.EmptyBorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** How a component's property slots behave through the public descriptor, modifier and node API. */
class ComponentPropertyTest {
    @Test
    fun reorderingEqualValuesChangesWhichDeclarationWins() = runComposeSwingTest {
        var reversed by mutableStateOf(false)
        setContent {
            val name = SwingModifier.property(Name, "name")
            val both = SwingModifier.property(NameAndTip, "both")
            SwingNode(factory = { JLabel() }, modifier = if (reversed) both then name else name then both)
        }
        onNodeOfType<JLabel>().assertProperty("both") { name }

        reversed = true
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("name") { name }
    }

    @ParameterizedTest(name = "resetFirst: {0}")
    @ValueSource(booleans = [false, true])
    fun aResetPropertyIsRewrittenOnceAfterTheWriterWhicheverSideItIsDeclaredOn(resetFirst: Boolean) =
        runComposeSwingTest {
            var tip by mutableStateOf("a")
            val writes = mutableListOf<String>()
            val resetTip =
                ComponentPropertyDescriptor<JLabel, String?>(
                    name = "resetTip",
                    read = { it.toolTipText },
                    write = { label, value ->
                        writes += "tip=$value"
                        label.toolTipText = value
                    },
                )
            val clearingName =
                ComponentPropertyDescriptor<JLabel, String?>(
                    name = "clearingName",
                    read = { it.name },
                    write = { label, value ->
                        writes += "name=$value"
                        label.name = value
                        label.toolTipText = null
                    },
                    resets = listOf(resetTip),
                )
            setContent {
                val reset = SwingModifier.property(resetTip, "declared")
                val writer = SwingModifier.property(clearingName, tip)
                SwingNode(factory = { JLabel() }, modifier = if (resetFirst) reset then writer else writer then reset)
            }
            onNodeOfType<JLabel>().assertProperty("declared") { toolTipText }
            onNodeOfType<JLabel>().assertProperty("a") { name }
            assertEquals(listOf("name=a", "tip=declared"), writes.takeLast(2))
            assertEquals(if (resetFirst) 2 else 1, writes.count { it == "tip=declared" })

            writes.clear()
            tip = "b"
            awaitIdle()
            onNodeOfType<JLabel>().assertProperty("declared") { toolTipText }
            assertEquals(listOf("name=b", "tip=declared"), writes)
        }

    @ParameterizedTest(name = "writerFirst: {0}")
    @ValueSource(booleans = [false, true])
    fun aLaterOverwriterOfAResetPropertyWinsOverTheResetRewrite(writerFirst: Boolean) = runComposeSwingTest {
        var tip by mutableStateOf("v1")
        val clearingText =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "clearingText",
                read = { it.text },
                write = { label, value ->
                    label.text = value
                    label.name = null
                },
                resets = listOf(Name),
            )
        setContent {
            val writer = SwingModifier.property(clearingText, tip)
            val name = SwingModifier.property(Name, "200")
            val both = SwingModifier.property(NameAndTip, "100")
            SwingNode(
                factory = { JLabel() },
                modifier = if (writerFirst) writer then name then both else name then both then writer,
            )
        }
        onNodeOfType<JLabel>().assertProperty("100") { name }

        tip = "v2"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("100") { name }
    }

    @Test
    fun aRewrittenContenderOfAResetPropertyDoesNotOverrideALaterDeclarationItOverwrites() = runComposeSwingTest {
        val tip =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "tip",
                read = { it.toolTipText },
                write = { label, value -> label.toolTipText = value },
            )
        val nameAndTip =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "nameAndTip",
                read = { it.toolTipText },
                write = { label, value ->
                    label.name = value
                    label.toolTipText = value
                },
                alsoOverwrites = listOf(Name, tip),
            )
        val clearingName =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "clearingName",
                read = { it.text },
                write = { label, value -> label.text = value },
                resets = listOf(Name),
            )
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.property(Name, "200") then
                        SwingModifier.property(nameAndTip, "100") then
                        SwingModifier.property(tip, "t") then
                        SwingModifier.property(clearingName, "w"),
            )
        }
        onNodeOfType<JLabel>().assertProperty("100") { name }
        onNodeOfType<JLabel>().assertProperty("t") { toolTipText }
    }

    @ParameterizedTest(name = "read: {0}")
    @ValueSource(booleans = [false, true])
    fun aDescriptorOfAnotherComponentTypeIsRefusedBeforeAnyAccessorRuns(read: Boolean) = runComposeSwingTest {
        val accessed = mutableListOf<String>()
        val buttonText =
            ComponentPropertyDescriptor<JButton, String?>(
                name = "buttonText",
                read = {
                    accessed += "read"
                    it.text
                },
                write = { button, value ->
                    accessed += "write"
                    button.text = value
                },
            )
        val failure =
            assertFailsWith<IllegalStateException> {
                setContent {
                    SwingNode(
                        factory = { JLabel() },
                        modifier =
                            if (read) {
                                SwingModifier then PropertySlotReader(buttonText, mutableListOf())
                            } else {
                                SwingModifier.property(buttonText, "text")
                            },
                    )
                }
            }
        val message = failure.message.orEmpty()
        assertTrue("buttonText" in message && JButton::class.java.name in message, "said: $message")
        assertTrue(JLabel::class.java.name in message, "said: $message")
        assertEquals(emptyList(), accessed, "no accessor ran")
    }

    @Test
    fun aReadSeesTheEarlierContributionAndThenTheOriginal() = runComposeSwingTest {
        val reads = mutableListOf<String?>()
        var earlier by mutableStateOf(true)
        setContent {
            val first = if (earlier) SwingModifier.property(Name, "earlier") else SwingModifier
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier = first then PropertySlotReader(Name, reads) then SwingModifier.property(Name, "later"),
            )
        }
        awaitIdle()
        assertEquals("earlier", reads.last())
        onNodeOfType<JLabel>().assertProperty("later") { name }

        earlier = false
        awaitIdle()
        assertEquals("original", reads.last())
        onNodeOfType<JLabel>().assertProperty("later") { name }
    }

    @Test
    fun aSizeCompositeLeavesTheWidthLookupAtTheOriginal() = runComposeSwingTest {
        root.layout = null
        val originalWidth = 7
        val reads = mutableListOf<Int>()
        setContent {
            SwingNode(
                factory = { JLabel().apply { setSize(originalWidth, 9) } },
                modifier =
                    SwingModifier
                        .styleable { size(Dimension(30, 40)) }
                        .then(PropertySlotReader(ComponentProperties.width, reads))
                        .property(ComponentProperties.width, 50),
            )
        }
        awaitIdle()
        assertEquals(originalWidth, reads.last())
        onNodeOfType<JLabel>().assertProperty(50) { width }
    }

    @Test
    fun aReadReachesTheBorderDeclaredByAnEarlierStyle() = runComposeSwingTest {
        val earlierBorder = EmptyBorder(2, 2, 2, 2)
        val overridingBorder = EmptyBorder(4, 4, 4, 4)
        val reads = mutableListOf<BorderSpec>()
        setContent {
            SwingNode(
                factory = ::JLabel,
                modifier =
                    SwingModifier
                        .styleable { border(earlierBorder) }
                        .then(PropertySlotReader(BorderDescriptor, reads))
                        .property(BorderDescriptor, BorderSpec.Instance(overridingBorder)),
            )
        }
        onNodeOfType<JLabel>().assertProperty(overridingBorder) { border }
        assertSame(earlierBorder, assertIs<BorderSpec.Instance>(reads.last()).resolve())
    }

    @Test
    fun aReadDuringAStyleMoveUsesTheIncomingOrder() = runComposeSwingTest {
        var reversed by mutableStateOf(false)
        val reads = mutableListOf<String?>()
        val reader = stylePropertyOf<Unit> { PropertySlotReader(Name, reads) }
        val earlierWriter =
            stylePropertyOf { value: String ->
                val modifier = SwingModifier.property(Name, value)
                checkNotNull(modifier.foldIn(null) { _, element -> element })
            }
        setContent {
            val moved = reversed
            SwingNode(
                factory = { JLabel().apply { name = "original" } },
                modifier =
                    SwingModifier.styleable {
                        if (moved) reader.provide(Unit)
                        earlierWriter.provide("earlier")
                        if (!moved) reader.provide(Unit)
                    },
            )
        }
        awaitIdle()
        assertEquals("earlier", reads.last())

        reversed = true
        awaitIdle()
        assertEquals("original", reads.last())
    }

    @Test
    fun aReadBelowAPublishingStyleReachesTheEarlierWriter() = runComposeSwingTest {
        val reads = mutableListOf<String?>()
        setContent {
            SwingNode(
                factory = { MarkerBean() },
                modifier =
                    SwingModifier
                        .property(StyleResolved, "ready")
                        .styleable { provideNestedStyle(AllComponents) { enabled(false) } }
                        .then(PropertySlotReader(StyleResolved, reads)),
            )
        }
        awaitIdle()

        assertEquals(listOf<String?>("ready"), reads.distinct(), "the read sees the earlier writer, not null")
    }

    @Test
    fun beanAndClientPropertiesOfOneNameAreIndependentSlots() = runComposeSwingTest {
        val textReads = mutableListOf<String?>()
        val beanReads = mutableListOf<String?>()
        val bean =
            ComponentPropertyDescriptor<LabelWithClientProperty, String?>(
                name = "clientProperty",
                read = { it.clientProperty },
                write = { label, value -> label.clientProperty = value },
            )
        setContent {
            SwingNode(
                factory = {
                    LabelWithClientProperty("original").apply { putClientProperty("text", 42) }
                },
                modifier =
                    SwingModifier.clientProperty("text", 7).clientProperty("clientProperty", "client") then
                        PropertySlotReader(Text, textReads) then
                        PropertySlotReader(bean, beanReads) then
                        SwingModifier.property(Text, "declared"),
            )
        }
        awaitIdle()

        assertEquals("original", textReads.last(), "the client entry does not supply the bean original")
        assertEquals("bean", beanReads.last(), "a client entry named like a bean property does not declare it")
        onNodeOfType<JLabel>()
            .assertProperty(7) { getClientProperty("text") }
            .assertProperty("client") { getClientProperty("clientProperty") }
            .assertProperty("declared") { text }
    }

    @ParameterizedTest(name = "restores everything: {0}")
    @CsvSource("true, original, 2", "false, declared, 1")
    fun aReleasedSlotFollowsItsDescriptorsRestorePolicy(
        restoresEverything: Boolean,
        expectedText: String,
        expectedWrites: Int,
    ) = runComposeSwingTest {
        var present by mutableStateOf(true)
        val writes = mutableListOf<String?>()
        val policy = if (restoresEverything) RestorePolicy.EverythingWritten else RestorePolicy.None
        val textDescriptor =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "text",
                read = { it.text },
                write = { label, value ->
                    writes += value
                    label.text = value
                },
                restores = policy,
            )
        setContent {
            SwingNode(
                factory = { JLabel("original") },
                modifier = if (present) SwingModifier.property(textDescriptor, "declared") else SwingModifier,
            )
        }
        onNodeOfType<JLabel>().assertProperty("declared") { text }

        present = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(expectedText) { text }
        assertEquals(expectedWrites, writes.size)
    }

    @Test
    fun aFailedWriteThatChangedCompanionsKeepsTheOriginalsForTheRetryAndTheRestore() = runComposeSwingTest {
        val failure = IllegalStateException("The write failed")
        val tip =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "toolTipText",
                read = { it.toolTipText },
                write = { label, value -> label.toolTipText = value },
            )
        val nameAndTip =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "name",
                read = { it.name },
                write = { label, value ->
                    label.name = value
                    label.toolTipText = value
                    if (value == "bad") throw failure
                },
                alsoOverwrites = listOf(tip),
            )
        lateinit var contributor: SlotContributorNode
        var declared by mutableStateOf(true)
        setContent {
            SwingNode(
                factory =
                    {
                        JLabel().apply {
                            name = "own name"
                            toolTipText = "own tip"
                        }
                    },
                modifier =
                    if (declared) {
                        SwingModifier then SlotContributor(nameAndTip, "first") { contributor = it }
                    } else {
                        SwingModifier
                    },
            )
        }
        onNodeOfType<JLabel>().assertProperty("first") { toolTipText }

        contributor.value = "bad"
        contributor.invalidateProperties()
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitIdle() })

        contributor.value = "retry"
        contributor.invalidateProperties()
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("retry") { name }.assertProperty("retry") { toolTipText }

        declared = false
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("own name") { name }.assertProperty("own tip") { toolTipText }
    }
}

private class MarkerBean : JLabel() {
    var styleResolved: String? = null
}

private val StyleResolved =
    ComponentPropertyDescriptor<MarkerBean, String?>(
        name = "styleResolved",
        read = { it.styleResolved },
        write = { bean, value -> bean.styleResolved = value },
    )

private class LabelWithClientProperty(
    text: String,
) : JLabel(text) {
    var clientProperty: String? = "bean"
}

private val Name =
    ComponentPropertyDescriptor<JLabel, String?>(
        "name",
        read = { it.name },
        write = { label, value -> label.name = value },
    )

private val Text =
    ComponentPropertyDescriptor<JLabel, String?>(
        "text",
        read = { it.text },
        write = { label, value -> label.text = value },
    )

/** Writes the tool tip as its own value and the name as the setter's side effect. */
private val NameAndTip =
    ComponentPropertyDescriptor<JLabel, String?>(
        name = "nameAndTip",
        read = { it.toolTipText },
        write = { label, value ->
            label.name = value
            label.toolTipText = value
        },
        alsoOverwrites = listOf(Name),
    )

private class SlotContributorNode(
    private val property: ComponentPropertyDescriptor<JLabel, String?>,
) : SwingModifier.ComponentNode<JLabel>(),
    PropertyModifierNode {
    var value: String? = null

    override fun ComponentPropertyScope.applyProperties() {
        set(property, value)
    }
}

private class SlotContributor(
    private val property: ComponentPropertyDescriptor<JLabel, String?>,
    private val value: String?,
    private val onCreate: (SlotContributorNode) -> Unit,
) : SwingModifier.NodeElement<JLabel, SlotContributorNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val declaredValues: Map<String, String?> get() = mapOf("property" to property.name, "value" to value)

    override fun create(): SlotContributorNode = SlotContributorNode(property).also(onCreate)

    override fun update(node: SlotContributorNode) {
        node.value = value
    }

    override fun equals(other: Any?): Boolean =
        other is SlotContributor && property === other.property && value == other.value

    override fun hashCode(): Int = 31 * System.identityHashCode(property) + value.hashCode()
}

private class ReaderNode<V>(
    private val property: ComponentPropertyDescriptor<*, V>,
    private val reads: MutableList<V>,
) : SwingModifier.ComponentNode<Component>(),
    PropertyModifierNode {
    override fun ComponentPropertyScope.applyProperties() {
        reads += get(property)
    }
}

/** Records what [ComponentPropertyScope.get] answers for [property] at its position in the modifier. */
private class PropertySlotReader<V>(
    private val property: ComponentPropertyDescriptor<*, V>,
    private val reads: MutableList<V>,
) : SwingModifier.NodeElement<Component, ReaderNode<V>>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, String> get() = mapOf("property" to property.name)

    override fun create(): ReaderNode<V> = ReaderNode(property, reads)

    override fun update(node: ReaderNode<V>) = Unit

    override fun equals(other: Any?): Boolean =
        other is PropertySlotReader<*> && property === other.property && reads === other.reads

    override fun hashCode(): Int = 31 * System.identityHashCode(property) + System.identityHashCode(reads)
}
