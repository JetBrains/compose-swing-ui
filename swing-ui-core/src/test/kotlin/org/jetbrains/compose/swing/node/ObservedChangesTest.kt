// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ObservedChangesTest {
    @Test
    fun aThrowingAncestorCallbackLeavesTheDescendantInTheDrain() = runComposeSwingTest {
        val fire = mutableStateOf(false)
        val failure = IllegalStateException("Ancestor callback failed")
        val calls = mutableListOf<String>()
        val outer = ObservedCallbackElement { if (fire.value) throw failure }
        val inner =
            ObservedCallbackElement {
                if (fire.value) {
                    component.name = "updated"
                    calls += "updated"
                }
            }
        setContent {
            Panel(modifier = SwingModifier then outer) {
                Label("child", modifier = SwingModifier then inner)
            }
        }

        val thread = Thread.currentThread()
        val previousHandler = thread.uncaughtExceptionHandler
        var reported: Throwable? = null
        thread.setUncaughtExceptionHandler { source, raised ->
            if (raised === failure) {
                reported = raised
                calls += "reported"
            } else {
                previousHandler.uncaughtException(source, raised)
            }
        }
        try {
            Snapshot.withMutableSnapshot { fire.value = true }
        } finally {
            thread.uncaughtExceptionHandler = previousHandler
        }

        assertSame(failure, reported)
        assertEquals(listOf("updated", "reported"), calls)
        onNodeWithText("child").assertProperty("updated") { name }
    }

    @Test
    fun anAncestorRunsBeforeADescendantAndCanBeQueuedAgain() = runComposeSwingTest {
        val ancestor = mutableIntStateOf(0)
        val descendant = mutableIntStateOf(0)
        val calls = mutableListOf<String>()
        val inner =
            ObservedCallbackElement {
                val value = descendant.intValue
                if (value != 0) calls += "child $value"
            }
        val outer =
            ObservedCallbackElement {
                val value = ancestor.intValue
                if (value != 0) {
                    calls += "parent $value"
                    if (value == 1) Snapshot.withMutableSnapshot { ancestor.intValue = 2 }
                }
            }
        setContent {
            Panel(modifier = SwingModifier then outer) {
                Label("child", modifier = SwingModifier then inner)
            }
        }

        Snapshot.withMutableSnapshot {
            descendant.intValue = 1
            ancestor.intValue = 1
        }
        awaitIdle()

        assertEquals(listOf("parent 1", "parent 2", "child 1"), calls)
    }

    @Test
    fun aCallbackWriteIsPublishedAfterTheOtherPendingCallbacks() = runComposeSwingTest {
        val fire = mutableStateOf(false)
        val written = mutableIntStateOf(0)
        val calls = mutableListOf<String>()
        val outer =
            ObservedCallbackElement {
                if (fire.value) {
                    calls += "parent"
                    written.intValue = 1
                }
            }
        val inner = ObservedCallbackElement { if (fire.value) calls += "child" }
        setContent {
            Panel(modifier = SwingModifier then outer) {
                Label("child", modifier = SwingModifier then inner)
            }
        }

        val observer =
            Snapshot.registerApplyObserver { changes, _ ->
                if (written in changes) calls += "published"
            }
        try {
            Snapshot.withMutableSnapshot { fire.value = true }
            awaitIdle()

            assertEquals(listOf("parent", "child", "published"), calls)
        } finally {
            observer.dispose()
        }
    }

    @Test
    fun observingAStaticCompositionLocalUpdatesTheWidget() = runComposeSwingTest {
        var value by mutableStateOf("initial")
        var unrelated by mutableIntStateOf(0)
        val reads = mutableListOf<String>()
        val element =
            ObservedCallbackElement {
                val name = currentValueOf(LocalObservedName)
                reads += name
                component.name = name
            }
        setContent {
            CompositionLocalProvider(LocalObservedName provides value, LocalUnrelated provides unrelated) {
                Label("child", modifier = SwingModifier then element)
            }
        }
        val child = onNodeWithText("child")
        child.assertProperty("initial") { name }

        unrelated = 1
        awaitIdle()
        assertEquals(listOf("initial"), reads)

        value = "updated"
        awaitIdle()

        child.assertProperty("updated") { name }
        assertEquals(listOf("initial", "updated"), reads)
    }

    @Test
    fun observingADynamicLocalReportsAnEqualReplacementInstance() = runComposeSwingTest {
        val initial = listOf("value")
        val replacement = listOf("value")
        val local = compositionLocalOf(referentialEqualityPolicy()) { initial }
        var provided by mutableStateOf(initial, referentialEqualityPolicy())
        val reads = mutableListOf<List<String>>()
        val element = ObservedCallbackElement { reads += currentValueOf(local) }
        setContent {
            CompositionLocalProvider(local provides provided) {
                Label("child", modifier = SwingModifier then element)
            }
        }
        assertSame(initial, reads.single())

        provided = replacement
        awaitIdle()

        assertEquals(2, reads.size)
        assertSame(replacement, reads.last())
    }

    @Test
    fun replacingALocalMapReportsAnEqualReplacementInstance() = runComposeSwingTest {
        val initial = listOf("value")
        val replacement = listOf("value")
        val local = staticCompositionLocalOf { initial }
        val first = local providesComputed { initial }
        val second = local providesComputed { replacement }
        var replace by mutableStateOf(false)
        val reads = mutableListOf<List<String>>()
        val element = ObservedCallbackElement { reads += currentValueOf(local) }
        setContent {
            CompositionLocalProvider(if (replace) second else first) {
                Label("child", modifier = SwingModifier then element)
            }
        }
        assertSame(initial, reads.single())

        replace = true
        awaitIdle()

        assertEquals(2, reads.size)
        assertSame(replacement, reads.last())
    }

    @Test
    fun aFailureHandlerInvalidationRunsAfterGroupPublication() = runComposeSwingTest {
        var tag by mutableStateOf("old")
        val written = mutableStateOf(false)
        lateinit var host: MeasuringHost
        val calls = mutableListOf<String>()
        val failure = IllegalStateException("Observed callback failed")
        val throwing =
            ObservedCallbackElement {
                if (currentValueOf(LocalObservedName) == "new") {
                    calls += "throwing"
                    throw failure
                }
            }
        val following =
            ObservedCallbackElement {
                if (written.value) calls += "following ${host.recording.tagsOf(component).single()}"
            }
        setContent {
            CompositionLocalProvider(LocalObservedName provides tag) {
                SwingNode(factory = { MeasuringHost() }) {
                    VirtualSwingNode(SwingModifier.mark(tag)) {
                        Label("throwing", modifier = SwingModifier then throwing)
                        Label("following", modifier = SwingModifier then following)
                    }
                }
            }
        }

        host = onNodeOfType<MeasuringHost>().fetch()
        val thread = Thread.currentThread()
        val previousHandler = thread.uncaughtExceptionHandler
        thread.setUncaughtExceptionHandler { source, raised ->
            if (raised === failure) {
                calls += "reported"
                Snapshot.withMutableSnapshot { written.value = true }
                calls += "handler finished"
            } else {
                previousHandler.uncaughtException(source, raised)
            }
        }
        try {
            tag = "new"
            awaitIdle()
        } finally {
            thread.uncaughtExceptionHandler = previousHandler
        }

        assertEquals(listOf("throwing", "reported", "handler finished", "following new"), calls)
    }
}

private val LocalObservedName = staticCompositionLocalOf { "default" }
private val LocalUnrelated = staticCompositionLocalOf { 0 }

internal class ObservedCallbackElement(
    private val read: ObservedCallbackNode.() -> Unit,
) : SwingModifier.NodeElement<Component, ObservedCallbackNode>() {
    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ObservedCallbackNode = ObservedCallbackNode(read)

    override fun update(node: ObservedCallbackNode) = Unit

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

internal class ObservedCallbackNode(
    private val read: ObservedCallbackNode.() -> Unit,
) : SwingModifier.ComponentNode<Component>(),
    CompositionLocalConsumerModifierNode,
    ObserverModifierNode {
    override fun onAttach() = refresh()

    override fun onObservedReadsChanged() = refresh()

    override fun onDetach() {
        component.name = null
    }

    fun refresh() = observeReads { read() }
}
