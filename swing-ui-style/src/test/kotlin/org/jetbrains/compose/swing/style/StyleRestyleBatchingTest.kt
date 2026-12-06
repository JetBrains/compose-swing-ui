// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class StyleRestyleBatchingTest {
    @Test
    fun anIndependentStyleStateInvalidationRestylesOnlyItsConsumer() = runComposeSwingTest {
        val firstState = mutableStateOf("first 0")
        val secondState = mutableStateOf("second 0")
        PropertyWriteRecorder.reset()
        val firstWrites = PropertyWriteRecorder.firstWrites
        val secondWrites = PropertyWriteRecorder.secondWrites
        var firstRuns = 0
        var secondRuns = 0
        val firstStyle =
            SwingStyle<ComponentStyleScope> {
                firstRuns++
                FirstComponentName.provide(firstState.value)
            }
        val secondStyle =
            SwingStyle<ComponentStyleScope> {
                secondRuns++
                SecondComponentName.provide(secondState.value)
            }
        setContent {
            Panel(modifier = SwingModifier.testTag(FIRST_TAG).styleable(firstStyle)) {}
            Panel(modifier = SwingModifier.testTag(SECOND_TAG).styleable(secondStyle)) {}
        }
        awaitIdle()
        assertEquals(1, firstRuns)
        assertEquals(1, secondRuns)

        firstState.value = "first 1"
        Snapshot.sendApplyNotifications()
        awaitIdle()

        onNodeWithTag(FIRST_TAG).assertProperty("first 1") { name }
        onNodeWithTag(SECOND_TAG).assertProperty("second 0") { name }
        assertEquals(listOf("first=first 0", "first=first 1"), firstWrites)
        assertEquals(listOf("second=second 0"), secondWrites)
        assertEquals(2, firstRuns)
        assertEquals(1, secondRuns)
    }

    @Test
    fun aStyleInvalidatedDuringAnUpdateBatchIsAppliedOnceAtBatchEnd() = runComposeSwingTest {
        val state = mutableStateOf("value 0")
        var trigger by mutableStateOf("idle")
        PropertyWriteRecorder.reset()
        val writes = PropertyWriteRecorder.firstWrites
        var runs = 0
        var runsDuringBatch = -1
        var duringBatchNameCheck: Result<*>? = null
        var runsAtBatchEnd = -1
        var batchEndNameCheck: Result<*>? = null
        PropertyWriteRecorder.onTrigger = { value ->
            if (value == TRIGGER_GO) {
                state.value = "value 1"
                Snapshot.sendApplyNotifications()
                state.value = "value 2"
                Snapshot.sendApplyNotifications()
                runsDuringBatch = runs
                duringBatchNameCheck = runCatching { onNodeWithTag(FIRST_TAG).assertProperty("value 0") { name } }
            }
        }
        setContent {
            Panel(modifier = SwingModifier.property(TriggerProperty, trigger)) {}
            val style =
                remember {
                    SwingStyle<ComponentStyleScope> {
                        runs++
                        FirstComponentName.provide(state.value)
                    }
                }
            Panel(modifier = SwingModifier.testTag(FIRST_TAG).styleable(style)) {}
            SideEffect {
                if (trigger == TRIGGER_GO) {
                    runsAtBatchEnd = runs
                    batchEndNameCheck = runCatching { onNodeWithTag(FIRST_TAG).assertProperty("value 2") { name } }
                }
            }
        }
        awaitIdle()
        val initialRuns = runs
        trigger = TRIGGER_GO
        awaitIdle()

        assertNotNull(duringBatchNameCheck).getOrThrow()
        assertEquals(initialRuns, runsDuringBatch)
        assertNotNull(batchEndNameCheck).getOrThrow()
        assertEquals(initialRuns + 1, runsAtBatchEnd)
        onNodeWithTag(FIRST_TAG).assertProperty("value 2") { name }
        assertEquals(listOf("first=value 0", "first=value 2"), writes)
        assertEquals(initialRuns + 1, runs)
    }

    @Test
    fun aQueuedStyleDetachedBeforeBatchEndIsNotRestyled() = runComposeSwingTest {
        val state = mutableStateOf("value 0")
        var trigger by mutableStateOf("idle")
        var attached by mutableStateOf(true)
        PropertyWriteRecorder.reset()
        val writes = PropertyWriteRecorder.firstWrites
        var runs = 0
        var runsAfterQueue = -1
        var writesAfterDetach = emptyList<String>()
        var runsAtBatchEnd = -1
        var writesAtBatchEnd = emptyList<String>()
        PropertyWriteRecorder.onTrigger = { value ->
            if (value == TRIGGER_GO) {
                state.value = "value 1"
                Snapshot.sendApplyNotifications()
                runsAfterQueue = runs
            }
        }
        PropertyWriteRecorder.onFirstWrite = { value ->
            if (value == null) writesAfterDetach = writes.toList()
        }
        setContent {
            Panel(modifier = SwingModifier.property(TriggerProperty, trigger)) {}
            val style =
                remember {
                    SwingStyle<ComponentStyleScope> {
                        runs++
                        FirstComponentName.provide(state.value)
                    }
                }
            if (attached) Panel(modifier = SwingModifier.testTag(FIRST_TAG).styleable(style)) {}
            SideEffect {
                if (trigger == TRIGGER_GO) {
                    runsAtBatchEnd = runs
                    writesAtBatchEnd = writes.toList()
                }
            }
        }
        awaitIdle()
        val initialRuns = runs
        trigger = TRIGGER_GO
        attached = false
        awaitIdle()

        assertEquals(initialRuns, runsAfterQueue)
        assertEquals(initialRuns, runsAtBatchEnd)
        assertEquals(writesAfterDetach, writesAtBatchEnd)
        assertEquals(initialRuns, runs)
        assertEquals(writesAfterDetach, writes)
    }

    @Test
    fun nestedSnapshotDeliveryQueuesTheSecondStyleWithoutApplyingEitherTwice() = runComposeSwingTest {
        val firstState = mutableStateOf("first 0")
        val secondState = mutableStateOf("second 0")
        PropertyWriteRecorder.reset()
        val firstWrites = PropertyWriteRecorder.firstWrites
        val secondWrites = PropertyWriteRecorder.secondWrites
        var firstRuns = 0
        var secondRuns = 0
        PropertyWriteRecorder.onFirstWrite = { value ->
            if (value == "first 1") {
                secondState.value = "second 1"
                Snapshot.sendApplyNotifications()
            }
        }
        val firstStyle =
            SwingStyle<ComponentStyleScope> {
                firstRuns++
                FirstComponentName.provide(firstState.value)
            }
        val secondStyle =
            SwingStyle<ComponentStyleScope> {
                secondRuns++
                SecondComponentName.provide(secondState.value)
            }
        setContent {
            Panel(modifier = SwingModifier.testTag(FIRST_TAG).styleable(firstStyle)) {}
            Panel(modifier = SwingModifier.testTag(SECOND_TAG).styleable(secondStyle)) {}
        }
        awaitIdle()
        assertEquals(1, firstRuns)
        assertEquals(1, secondRuns)

        firstState.value = "first 1"
        Snapshot.sendApplyNotifications()
        awaitIdle()

        onNodeWithTag(FIRST_TAG).assertProperty("first 1") { name }
        onNodeWithTag(SECOND_TAG).assertProperty("second 1") { name }
        assertEquals(listOf("first=first 0", "first=first 1"), firstWrites)
        assertEquals(listOf("second=second 0", "second=second 1"), secondWrites)
        assertEquals(2, firstRuns)
        assertEquals(2, secondRuns)
    }
}

private const val TRIGGER_GO = "go"
private const val FIRST_TAG = "first"
private const val SECOND_TAG = "second"

private object PropertyWriteRecorder {
    val firstWrites = mutableListOf<String>()
    val secondWrites = mutableListOf<String>()
    var onTrigger: (String?) -> Unit = {}
    var onFirstWrite: (String?) -> Unit = {}

    fun reset() {
        firstWrites.clear()
        secondWrites.clear()
        onTrigger = {}
        onFirstWrite = {}
    }
}

private val TriggerProperty =
    ComponentPropertyDescriptor<JPanel, String?>(
        name = "trigger",
        read = { null },
        write = { _, value -> PropertyWriteRecorder.onTrigger(value) },
    )

private val FirstComponentName =
    stylePropertyOf(
        ComponentPropertyDescriptor<JPanel, String?>(
            name = "first",
            read = { it.name },
            write = { component, value ->
                component.name = value
                PropertyWriteRecorder.firstWrites += "first=$value"
                PropertyWriteRecorder.onFirstWrite(value)
            },
        ),
    )

private val SecondComponentName =
    stylePropertyOf(
        ComponentPropertyDescriptor<JPanel, String?>(
            name = "second",
            read = { it.name },
            write = { component, value ->
                component.name = value
                PropertyWriteRecorder.secondWrites += "second=$value"
            },
        ),
    )
