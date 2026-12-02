// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.node.CreatedNodeHolder
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.attachedTo
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A caller-defined whole property and the axis its setter also writes. The whole names the axis in its
 * `alsoOverwrites`, so the later declaration stands in either order, and a contributor that leaves hands the
 * component back to the original or to the contributor still kept.
 */
class CompositePropertyCaptureTest {
    @ParameterizedTest
    @CsvSource("true, 40", "false, 50")
    fun theLaterOfAWholeAndItsAxisStandsAndTheWholeLeavingFirstKeepsTheAxis(
        wholeFirst: Boolean,
        bothX: Int,
    ) = runComposeSwingTest {
        var writeWhole by mutableStateOf(true)
        var writeAxis by mutableStateOf(true)
        setContent {
            val whole = if (writeWhole) SwingModifier.property(Offset, OtherOffset) else SwingModifier
            val axis = if (writeAxis) SwingModifier.property(OffsetX, 40) else SwingModifier
            SwingNode(factory = ::OffsetLabel, modifier = if (wholeFirst) whole then axis else axis then whole)
        }
        val label = onNodeOfType<OffsetLabel>()
        label.assertProperty(OtherOffset.copy(x = bothX)) { additionalOffset }

        writeWhole = false
        awaitIdle()
        label.assertProperty(InitialOffset.copy(x = 40)) { additionalOffset }

        writeAxis = false
        awaitIdle()
        label.assertProperty(InitialOffset) { additionalOffset }
    }

    @ParameterizedTest
    @CsvSource("true, 40", "false, 50")
    fun theAxisLeavingFirstLeavesTheWholeKeptWithoutAStaleAxisWrite(
        wholeFirst: Boolean,
        bothX: Int,
    ) = runComposeSwingTest {
        var writeWhole by mutableStateOf(true)
        var writeAxis by mutableStateOf(true)
        setContent {
            val whole = if (writeWhole) SwingModifier.property(Offset, OtherOffset) else SwingModifier
            val axis = if (writeAxis) SwingModifier.property(OffsetX, 40) else SwingModifier
            SwingNode(factory = ::OffsetLabel, modifier = if (wholeFirst) whole then axis else axis then whole)
        }
        val label = onNodeOfType<OffsetLabel>()
        label.assertProperty(OtherOffset.copy(x = bothX)) { additionalOffset }

        writeAxis = false
        awaitIdle()
        label.assertProperty(OtherOffset) { additionalOffset }

        writeWhole = false
        awaitIdle()
        label.assertProperty(InitialOffset) { additionalOffset }
    }

    @Test
    fun aSetterThatWritesTheWholeLeavesTheLaterAxisKeptWhenItsWriterLeaves() = runComposeSwingTest {
        var trigger by mutableStateOf(true)
        var writeAxis by mutableStateOf(true)
        setContent {
            val writer = if (trigger) SwingModifier.property(OffsetTrigger, true) else SwingModifier
            val modifier = if (writeAxis) writer.property(OffsetX, 40) else writer
            SwingNode(factory = ::OffsetLabel, modifier = modifier)
        }
        val label = onNodeOfType<OffsetLabel>()
        label.assertProperty(OtherOffset.copy(x = 40)) { additionalOffset }
        label.assertProperty(true) { offsetTriggered }

        trigger = false
        awaitIdle()
        label.assertProperty(InitialOffset.copy(x = 40)) { additionalOffset }
        label.assertProperty(false) { offsetTriggered }

        writeAxis = false
        awaitIdle()
        label.assertProperty(InitialOffset) { additionalOffset }
    }

    @Test
    fun aFailedCompanionCaptureWritesNothingAndTheRetryAndTeardownKeepTheEarlierOriginal() = runComposeSwingTest {
        var failRead = true
        val companionText =
            ComponentPropertyDescriptor<OffsetLabel, String?>(
                name = "additionalOffsetLabel",
                read = { label ->
                    check(!failRead) { "Cannot read label text" }
                    label.additionalOffset.label
                },
                write = { label, text -> label.additionalOffset = label.additionalOffset.copy(label = text) },
            )
        val trigger =
            ComponentPropertyDescriptor<OffsetLabel, Boolean>(
                name = "offsetTriggered",
                read = { it.offsetTriggered },
                write = { label, triggered ->
                    label.offsetTriggered = triggered
                    if (triggered) label.additionalOffset = OtherOffset
                },
                alsoOverwrites = listOf(OffsetX, OffsetY, companionText),
            )
        val earlier = SwingModifier.property(OffsetX, 40)
        val pending = earlier.property(trigger, true)
        val label = OffsetLabel()
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(label).attachedTo(owner)
        try {
            holder.applyModifierDiff(earlier)
            assertEquals(InitialOffset.copy(x = 40), label.additionalOffset)

            val failure = assertFailsWith<IllegalStateException> { holder.applyModifierDiff(pending) }
            assertEquals("Cannot read label text", failure.message)
            assertEquals(InitialOffset.copy(x = 40), label.additionalOffset, "a failed capture writes nothing")
            assertFalse(label.offsetTriggered)

            failRead = false
            holder.applyModifierDiff(pending)
            assertEquals(OtherOffset, label.additionalOffset)
            assertTrue(label.offsetTriggered)

            holder.applyModifierDiff(earlier)
            assertEquals(InitialOffset.copy(x = 40), label.additionalOffset)
            assertFalse(label.offsetTriggered)

            holder.applyModifierDiff(SwingModifier)
            assertEquals(InitialOffset, label.additionalOffset, "the original read before the failure is restored")
        } finally {
            holder.resetModifierState()
            owner.dispose()
        }
    }
}

private data class AdditionalOffset(
    val x: Int,
    val y: Int,
    val label: String?,
)

private val InitialOffset = AdditionalOffset(3, 5, null)
private val OtherOffset = AdditionalOffset(50, 60, "new")

private class OffsetLabel : JLabel() {
    var additionalOffset = InitialOffset
    var offsetTriggered = false
}

private val OffsetX =
    ComponentPropertyDescriptor<OffsetLabel, Int>(
        "additionalOffsetX",
        { it.additionalOffset.x },
        { label, x -> label.additionalOffset = label.additionalOffset.copy(x = x) },
    )

private val OffsetY =
    ComponentPropertyDescriptor<OffsetLabel, Int>(
        "additionalOffsetY",
        { it.additionalOffset.y },
        { label, y -> label.additionalOffset = label.additionalOffset.copy(y = y) },
    )

private val OffsetLabelText =
    ComponentPropertyDescriptor<OffsetLabel, String?>(
        "additionalOffsetLabel",
        { it.additionalOffset.label },
        { label, text -> label.additionalOffset = label.additionalOffset.copy(label = text) },
    )

private val Offset =
    ComponentPropertyDescriptor<OffsetLabel, AdditionalOffset>(
        "additionalOffset",
        { it.additionalOffset },
        { label, offset -> label.additionalOffset = offset },
        alsoOverwrites = listOf(OffsetX, OffsetLabelText),
    )

private val OffsetTrigger =
    ComponentPropertyDescriptor<OffsetLabel, Boolean>(
        "offsetTriggered",
        { it.offsetTriggered },
        { label, triggered ->
            label.offsetTriggered = triggered
            if (triggered) label.additionalOffset = OtherOffset
        },
        alsoOverwrites = listOf(Offset),
    )
