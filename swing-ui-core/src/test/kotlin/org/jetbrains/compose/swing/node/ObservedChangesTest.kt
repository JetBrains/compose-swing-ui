// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ObservedChangesTest {
    @Test
    fun aBatchReadsEachParentLinkOnce() = runComposeSwingTest {
        val composition = mockk<SwingCompositionOwner>()
        val holders =
            buildList<VirtualNodeHolder> {
                repeat(16) {
                    val holder = VirtualNodeHolder()
                    holder.moveTo(composition, forGood = false)
                    holder.parent = lastOrNull()
                    holder.attachmentWait = AttachmentWait.None
                    add(spyk(holder))
                }
            }
        val changes = ObservedChanges()
        val delivered = mutableListOf<Int>()
        for (index in holders.indices.reversed()) {
            changes.enqueue(
                object : ObservedChange {
                    override val holder: NodeHolder = holders[index]

                    override fun run() {
                        delivered += index
                    }
                },
            )
        }

        assertNull(changes.drain())

        assertEquals(holders.indices.toList(), delivered)
        holders.forEach { holder -> verify(exactly = 1) { holder.parent } }
    }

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
    fun aStandingChildDeclaresAgainstThePublishedGroupDeclaration() = runComposeSwingTest {
        var tag by mutableStateOf("old")
        val element = LocalDeclaringElement(LocalObservedName, slot = 2, observed = true)
        setContent {
            CompositionLocalProvider(LocalObservedName provides tag) {
                SwingNode(factory = { MeasuringHost() }) {
                    VirtualSwingNode(SwingModifier.mark(tag)) {
                        Label("child", modifier = SwingModifier then element)
                    }
                }
            }
        }
        val host = onNodeOfType<MeasuringHost>().fetch()
        val child = host.components.single()
        assertEquals(listOf("old", "slot 2 old"), host.recording.tagsOf(child))
        host.recording.declarations.clear()

        tag = "new"
        awaitIdle()

        assertSame(child, host.components.single())
        assertEquals(listOf("new", "slot 2 new"), host.recording.tagsOf(child))
        assertEquals(listOf(listOf("new", "slot 2 new")), host.recording.declarations.map { it.tags })
    }

    @Test
    fun aLocalInvalidationWaitsForTheGroupInputBeforeCallbackAndRefresh() = runComposeSwingTest {
        val local = compositionLocalOf { "old" }
        var tag by mutableStateOf("old")
        val modifier =
            SwingModifier then
                LocalDeclaringElement(local, slot = 2, observed = false) then
                LocalDeclaringElement(local, slot = 3, observed = true)
        setContent {
            CompositionLocalProvider(local provides tag) {
                SwingNode(factory = { MeasuringHost() }) {
                    VirtualSwingNode(SwingModifier.mark(tag)) {
                        Label("child", modifier = modifier)
                    }
                }
            }
        }
        val host = onNodeOfType<MeasuringHost>().fetch()
        assertEquals(listOf("old", "slot 2 old", "slot 3 old"), host.recording.tagsOf(host.components.single()))
        host.recording.declarations.clear()

        tag = "new"
        awaitIdle()

        assertEquals(
            listOf(listOf("new", "slot 2 new", "slot 3 new")),
            host.recording.declarations.map { it.tags },
        )
    }

    @Test
    fun aWaitingChildObservesContentSideEffectsBeforeItsFirstHostHandoff() = runComposeSwingTest {
        var insert by mutableStateOf(false)
        val own = mutableStateOf("old child")
        val modifier = SwingModifier then ObservedLayoutElement(own)
        setContent {
            SwingNode(factory = { MeasuringHost() }) {
                VirtualSwingNode(SwingModifier.mark(if (insert) "new group" else "old group")) {
                    if (insert) {
                        Label("child", modifier = modifier)
                        SideEffect { own.value = "new child" }
                    }
                }
            }
        }
        val host = onNodeOfType<MeasuringHost>().fetch()

        insert = true
        awaitIdle()

        val declared = host.recording.declarations.single()
        assertEquals(listOf("new group", "new child"), declared.tags)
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

/** Declares `slot N <value of local>` to the parent, from `update` unless [observed], else from its observed reads. */
private data class LocalDeclaringElement(
    val local: ProvidableCompositionLocal<String>,
    val slot: Int,
    val observed: Boolean,
) : SwingModifier.NodeElement<Component, LocalDeclaringNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("slot" to slot, "observed" to observed)

    override val targetType: Class<Component> get() = Component::class.java

    override val repeats: Boolean get() = true

    override fun create(): LocalDeclaringNode = LocalDeclaringNode(local, slot, observed)

    override fun update(node: LocalDeclaringNode) {
        if (!observed) node.declareFromRead()
    }
}

private class LocalDeclaringNode(
    private val local: ProvidableCompositionLocal<String>,
    private val slot: Int,
    private val observed: Boolean,
) : DelegatingNode<Component>(),
    ObserverModifierNode,
    CompositionLocalConsumerModifierNode {
    override fun onAttach() {
        if (observed) onObservedReadsChanged() else declareFromRead()
    }

    override fun onObservedReadsChanged() {
        var value = ""
        observeReads { value = currentValueOf(local) }
        declare(value)
    }

    fun declareFromRead() = declare(currentValueOf(local))

    private fun declare(value: String) {
        val mark = Mark("slot $slot $value", slot = slot, inheritable = false, protocol = MeasuringProtocol)
        declareLayoutElements(listOf(mark))
    }
}

private data class ObservedLayoutElement(
    val tag: State<String>,
) : SwingModifier.NodeElement<Component, ObservedLayoutNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("tag" to tag)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ObservedLayoutNode = ObservedLayoutNode(tag)

    override fun update(node: ObservedLayoutNode) = Unit
}

private class ObservedLayoutNode(
    private val tag: State<String>,
) : DelegatingNode<Component>(),
    ObserverModifierNode {
    override fun onAttach() = onObservedReadsChanged()

    override fun onObservedReadsChanged() {
        var current = ""
        observeReads { current = tag.value }
        declareLayoutElements(listOf(Mark(current, slot = 2, inheritable = false, protocol = MeasuringProtocol)))
    }
}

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
