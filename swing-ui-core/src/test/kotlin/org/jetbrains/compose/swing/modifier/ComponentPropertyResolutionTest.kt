// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.concurrent.TimeUnit
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** How a component's property slots resolve resets, overwrites and their write order. */
class ComponentPropertyResolutionTest {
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
            assertEquals(1, writes.count { it == "tip=declared" })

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
    fun aResetPropertyRewrittenAfterAWriteRunsItsOwnResetsToo() = runComposeSwingTest {
        var tip by mutableStateOf("a1")
        val writes = mutableListOf<String>()
        val c =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "c",
                read = { it.name },
                write = { label, v ->
                    writes += "c=$v"
                    label.name = v
                },
            )
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.accessibleContext.accessibleName },
                write = { label, v ->
                    writes += "b=$v"
                    label.accessibleContext.accessibleName = v
                },
                resets = listOf(c),
            )
        val a =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "a",
                read = { it.toolTipText },
                write = { label, v ->
                    writes += "a=$v"
                    label.toolTipText = v
                },
                resets = listOf(b),
            )
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.property(c, "c") then SwingModifier.property(b, "b") then
                        SwingModifier.property(a, tip),
            )
        }
        writes.clear()

        tip = "a2"
        awaitIdle()
        assertEquals(listOf("a=a2", "b=b", "c=c"), writes)
    }

    @Test
    fun aCandidateRewrittenByAnOverwriteRunsItsOwnResets() = runComposeSwingTest {
        var tip by mutableStateOf("a1")
        val writes = mutableListOf<String>()
        val d =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "d",
                read = { it.name },
                write = { label, v ->
                    writes += "d=$v"
                    label.name = v
                },
            )
        val c =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "c",
                read = { it.accessibleContext.accessibleDescription },
                write = { label, v ->
                    writes += "c=$v"
                    label.accessibleContext.accessibleDescription = v
                    label.name = null
                },
                resets = listOf(d),
            )
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.accessibleContext.accessibleName },
                write = { label, v ->
                    writes += "b=$v"
                    label.accessibleContext.accessibleName = v
                },
                alsoOverwrites = listOf(c),
            )
        val a =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "a",
                read = { it.toolTipText },
                write = { label, v ->
                    writes += "a=$v"
                    label.toolTipText = v
                },
                resets = listOf(b),
            )
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.property(b, "b") then SwingModifier.property(c, "c") then
                        SwingModifier.property(a, tip) then SwingModifier.property(d, "d"),
            )
        }
        onNodeOfType<JLabel>().assertProperty("d") { name }
        writes.clear()

        tip = "a2"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("d") { name }
        assertEquals(listOf("a=a2", "b=b", "c=c", "d=d"), writes)
    }

    @Test
    fun aResetPropertyClobberedByTwoOtherResetsHoldsItsDeclaredValue() = runComposeSwingTest {
        var tip by mutableStateOf("a1")
        val d =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "d",
                read = { it.name },
                write = { label, v -> label.name = v },
            )
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.accessibleContext.accessibleName },
                write = { label, v ->
                    label.accessibleContext.accessibleName = v
                    label.name = null
                },
                resets = listOf(d),
            )
        val c =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "c",
                read = { it.accessibleContext.accessibleDescription },
                write = { label, v ->
                    label.accessibleContext.accessibleDescription = v
                    label.name = null
                },
                resets = listOf(d),
            )
        val a =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "a",
                read = { it.toolTipText },
                write = { label, v -> label.toolTipText = v },
                resets = listOf(b, c),
            )
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.property(d, "d") then SwingModifier.property(b, "b") then
                        SwingModifier.property(c, "c") then SwingModifier.property(a, tip),
            )
        }
        onNodeOfType<JLabel>().assertProperty("d") { name }

        tip = "a2"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("d") { name }
    }

    @Test
    fun theLastWriteThatResetsAPropertyDecidesWhichDeclarationWins() = runComposeSwingTest {
        var tip by mutableStateOf("a1")
        val c =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "c",
                read = { it.name },
                write = { label, v -> label.name = v },
            )
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.name },
                write = { label, _ -> label.name = "b" },
                alsoOverwrites = listOf(c),
            )
        val a =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "a",
                read = { it.toolTipText },
                write = { label, v -> label.toolTipText = v },
                resets = listOf(c, b),
            )
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.property(b, "b") then SwingModifier.property(c, "c") then
                        SwingModifier.property(a, tip),
            )
        }

        tip = "a2"
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("c") { name }
    }

    @Test
    fun aCandidateBothOverwrittenAndResetByTheWriteIsRewrittenOnce() = runComposeSwingTest {
        var tip by mutableStateOf("a1")
        val writes = mutableListOf<String>()
        val c =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "c",
                read = { it.name },
                write = { label, v ->
                    writes += "c=$v"
                    label.name = v
                },
            )
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.accessibleContext.accessibleName },
                write = { label, v -> label.accessibleContext.accessibleName = v },
                resets = listOf(c),
            )
        val a =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "a",
                read = { it.toolTipText },
                write = { label, v -> label.toolTipText = v },
                alsoOverwrites = listOf(c),
                resets = listOf(b),
            )
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.property(b, "b") then SwingModifier.property(a, tip) then
                        SwingModifier.property(c, "c"),
            )
        }
        writes.clear()

        tip = "a2"
        awaitIdle()
        assertEquals(listOf("c=c"), writes)
    }

    @Test
    fun aCandidateBothResetAndOverwrittenIsRewrittenOnceAfterAWrite() = runComposeSwingTest {
        var tip by mutableStateOf("a1")
        val writes = mutableListOf<String>()
        val c =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "c",
                read = { it.name },
                write = { label, v ->
                    writes += "c=$v"
                    label.name = v
                },
            )
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.accessibleContext.accessibleName },
                write = { label, v ->
                    writes += "b=$v"
                    label.accessibleContext.accessibleName = v
                },
                alsoOverwrites = listOf(c),
            )
        val a =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "a",
                read = { it.toolTipText },
                write = { label, v ->
                    writes += "a=$v"
                    label.toolTipText = v
                },
                resets = listOf(b, c),
            )
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier.property(b, "b") then SwingModifier.property(c, "c") then
                        SwingModifier.property(a, tip),
            )
        }
        writes.clear()

        tip = "a2"
        awaitIdle()
        assertEquals(listOf("a=a2", "b=b", "c=c"), writes)
    }

    @Test
    fun propertiesResettingEachOtherFailWithTheCycleNamed() = runComposeSwingTest {
        val aResets = mutableListOf<ComponentPropertyDescriptor<*, *>>()
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.name },
                write = { label, v -> label.name = v },
                resets = aResets,
            )
        val a =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "a",
                read = { it.toolTipText },
                write = { label, v -> label.toolTipText = v },
                resets = listOf(b),
            )
        aResets += a
        val failure =
            assertFailsWith<IllegalStateException> {
                setContent {
                    SwingNode(
                        factory = { JLabel() },
                        modifier = SwingModifier.property(b, "b") then SwingModifier.property(a, "a"),
                    )
                }
            }
        assertEquals(
            "Property b resets a, which resets b back, so each rewrite would trigger the other. " +
                "Remove one of the two resets.",
            failure.message,
        )
    }

    @Test
    fun aPropertyResettingAnotherDescriptorOfItsOwnSlotFailsWithTheCycleNamed() = runComposeSwingTest {
        val firstName =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "name",
                read = { it.name },
                write = { label, v -> label.name = v },
            )
        val secondName =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "name",
                read = { it.name },
                write = { label, v -> label.name = v },
                resets = listOf(firstName),
            )
        val failure =
            assertFailsWith<IllegalStateException> {
                setContent {
                    SwingNode(factory = { JLabel() }, modifier = SwingModifier.property(secondName, "b"))
                }
            }
        assertEquals(
            "Property name resets name, which resets name back, so each rewrite would trigger the other. " +
                "Remove one of the two resets.",
            failure.message,
        )
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun anEarlierOverwriterOfAPropertyThatResetsItFailsWithTheCycleNamed() = runComposeSwingTest {
        val aResets = mutableListOf<ComponentPropertyDescriptor<*, *>>()
        val a =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "a",
                read = { it.toolTipText },
                write = { label, v -> label.toolTipText = v },
                resets = aResets,
            )
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.name },
                write = { label, v -> label.name = v },
                alsoOverwrites = listOf(a),
            )
        aResets += b
        val failure =
            assertFailsWith<IllegalStateException> {
                setContent {
                    SwingNode(
                        factory = { JLabel() },
                        modifier = SwingModifier.property(b, "b") then SwingModifier.property(a, "a"),
                    )
                }
            }
        assertEquals(
            "Property b overwrites a, which resets b back, so each rewrite would trigger the other. " +
                "Remove the reset or the overwrite.",
            failure.message,
        )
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

    @Test
    fun aResetPropertyWhoseSiblingWriteFailedHoldsItsDeclaredValueAfterTheNextResolve() = runComposeSwingTest {
        val failure = IllegalStateException("The write failed")
        var failing = false
        val c =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "c",
                read = { it.name },
                write = { label, v -> label.name = v },
            )
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.accessibleContext.accessibleName },
                write = { label, v ->
                    if (failing) throw failure
                    label.accessibleContext.accessibleName = v
                },
            )
        val a =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "a",
                read = { it.toolTipText },
                write = { label, v ->
                    label.toolTipText = v
                    label.name = null
                },
                resets = listOf(b, c),
            )
        lateinit var writer: ResolutionContributorNode
        lateinit var bystander: ResolutionContributorNode
        setContent {
            SwingNode(
                factory = { JLabel() },
                modifier =
                    SwingModifier then ResolutionContributor(a, "a1") { writer = it } then
                        ResolutionContributor(b, "b") { bystander = it } then
                        ResolutionContributor(c, "c") {},
            )
        }
        onNodeOfType<JLabel>().assertProperty("c") { name }

        failing = true
        writer.value = "a2"
        writer.invalidateProperties()
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitIdle() })

        failing = false
        bystander.invalidateProperties()
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("c") { name }
        onNodeOfType<JLabel>().assertProperty("a2") { toolTipText }
    }

    @Test
    fun removingAChainOfOverwritingDeclarationsRestoresEachPropertyToWhatTheComponentHeld() = runComposeSwingTest {
        var step by mutableStateOf(0)
        val c =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "c",
                read = { it.name },
                write = { label, v -> label.name = v },
            )
        val b =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "b",
                read = { it.accessibleContext.accessibleDescription },
                write = { label, v ->
                    label.accessibleContext.accessibleDescription = v
                    label.name = v
                },
                alsoOverwrites = listOf(c),
            )
        val a =
            ComponentPropertyDescriptor<JLabel, Pair<String?, String?>>(
                name = "a",
                read = { it.toolTipText to it.accessibleContext.accessibleDescription },
                write = { label, v ->
                    label.toolTipText = v.first
                    label.accessibleContext.accessibleDescription = v.second
                },
                alsoOverwrites = listOf(b),
            )
        setContent {
            SwingNode(
                factory = {
                    JLabel().apply {
                        name = "0"
                        toolTipText = "0"
                        accessibleContext.accessibleDescription = "0"
                    }
                },
                modifier =
                    when (step) {
                        0 -> SwingModifier.property(b, "2")
                        1 -> SwingModifier.property(b, "2") then SwingModifier.property(a, "1" to "1")
                        else -> SwingModifier
                    },
            )
        }
        onNodeOfType<JLabel>().assertProperty("2") { name }

        step = 1
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("1") { accessibleContext.accessibleDescription }

        step = 2
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("0") { accessibleContext.accessibleDescription }
        onNodeOfType<JLabel>().assertProperty("0") { name }
        onNodeOfType<JLabel>().assertProperty("0") { toolTipText }
    }
}

private class ResolutionContributorNode(
    private val property: ComponentPropertyDescriptor<JLabel, String?>,
) : SwingModifier.ComponentNode<JLabel>(),
    PropertyModifierNode {
    var value: String? = null

    override fun ComponentPropertyScope.applyProperties() {
        set(property, value)
    }
}

private class ResolutionContributor(
    private val property: ComponentPropertyDescriptor<JLabel, String?>,
    private val value: String?,
    private val onCreate: (ResolutionContributorNode) -> Unit,
) : SwingModifier.NodeElement<JLabel, ResolutionContributorNode>() {
    override val targetType: Class<JLabel> get() = JLabel::class.java

    override val declaredValues: Map<String, String?> get() = mapOf("property" to property.name, "value" to value)

    override fun create(): ResolutionContributorNode = ResolutionContributorNode(property).also(onCreate)

    override fun update(node: ResolutionContributorNode) {
        node.value = value
    }

    override fun equals(other: Any?): Boolean =
        other is ResolutionContributor && property === other.property && value == other.value

    override fun hashCode(): Int = 31 * System.identityHashCode(property) + value.hashCode()
}
