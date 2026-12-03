// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.applyModifierDiff
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.modifier.resetModifierState
import org.jetbrains.compose.swing.node.CreatedNodeHolder
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.TestCompositionOwner
import org.jetbrains.compose.swing.node.attachedTo
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.reflect.KMutableProperty1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StyleTeardownFailureTest {
    @Test
    fun aResolveFailureEndsTheResolveBeforeALaterWriteOfIt() = runComposeSwingTest {
        val label = JLabel()
        val styleFailure = IllegalStateException("The style failed")
        var writes = 0
        val failingWrite =
            ComponentPropertyDescriptor<JLabel, String?>(
                name = "failingWrite",
                read = { it.toolTipText },
                write = { _, _ ->
                    writes++
                    error("The write failed")
                },
            )
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(label).attachedTo(owner)
        try {
            val thrown =
                failureOf {
                    holder.applyModifierDiff(
                        SwingModifier.styleable(PlainProbe) { throw styleFailure }.property(failingWrite, "x"),
                    )
                }

            assertSame(styleFailure, thrown, "the first failure reaches the caller")
            assertEquals(0, writes, "the resolve ends at the first failure")
            assertTrue(thrown.suppressed.isEmpty(), "no later failure is chained onto it")
        } finally {
            runCatching { holder.resetModifierState() }
            owner.dispose()
        }
    }

    @Test
    fun aResolveFailureEndsTheResolveBeforeALaterContributorOfIt() = runComposeSwingTest {
        val styleFailure = IllegalStateException("The style failed")
        val contributorFailure = IllegalStateException("The contributor failed")
        val contributorRuns = mutableListOf<String>()
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(JLabel()).attachedTo(owner)
        try {
            val thrown =
                failureOf {
                    holder.applyModifierDiff(
                        SwingModifier
                            .styleable(PlainProbe) { throw styleFailure }
                            .then(ThrowingContributor(contributorFailure, contributorRuns)),
                    )
                }

            assertSame(styleFailure, thrown, "the first failure reaches the caller")
            assertTrue(thrown.suppressed.isEmpty(), "no later failure is chained onto it")
            assertEquals(emptyList<String>(), contributorRuns, "the later contributor never ran")
        } finally {
            runCatching { holder.resetModifierState() }
            owner.dispose()
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = ["original"])
    fun failedContributorRemovalPreservesTheOuterDeclaration(originalToolTip: String?) = runComposeSwingTest {
        val label = JLabel().apply { toolTipText = originalToolTip }
        val failure = IllegalStateException("The detach failed")
        val events = ArrayList<String>()
        val throwing = stylePropertyOf { _: Unit -> ToolTipContribution("styled", events, detachFailure = failure) }
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(label).attachedTo(owner)
        try {
            holder.applyModifierDiff(
                SwingModifier.styleable(PlainProbe) { throwing.provide(Unit) }.property(ToolTip, "outer"),
            )
            assertEquals("outer", label.toolTipText)

            val thrown =
                failureOf {
                    holder.applyModifierDiff(SwingModifier.styleable(PlainProbe) { }.property(ToolTip, "outer"))
                }

            assertSame(failure, thrown)
            assertEquals(listOf("attach", "update styled", "detach"), events)
            assertEquals("outer", label.toolTipText)

            holder.applyModifierDiff(SwingModifier.styleable(PlainProbe) { }.property(ToolTip, "next"))

            assertEquals("next", label.toolTipText, "a valid declaration after the failure writes")
            holder.resetModifierState()
            assertEquals(originalToolTip, label.toolTipText)
        } finally {
            holder.resetModifierState()
            owner.dispose()
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun everySlotIsReleasedInCaptureOrderAndTheFirstFailureIsReported(removeNode: Boolean) = runComposeSwingTest {
        val earlier = object : IllegalStateException() {}
        val later = object : IllegalStateException() {}
        val restored = ArrayList<String>()
        val first = stylePropertyOf(restoreFailingDescriptor(StyleProbe::first, "first", earlier, restored))
        val second = stylePropertyOf(restoreFailingDescriptor(StyleProbe::second, "second", later, restored))
        var styled by mutableStateOf(true)
        setContent {
            if (styled || !removeNode) {
                SwingNode(
                    factory = { StyleProbe("probe") },
                    modifier =
                        SwingModifier.styleable(PlainProbeContainer) {
                            if (styled || removeNode) {
                                first.provide("styled")
                                second.provide("styled")
                            }
                        },
                ) {}
            }
        }
        awaitIdle()

        styled = false
        val raised = assertFailsWith<IllegalStateException> { awaitIdle() }
        // One restore per slot, in the order the slots captured their originals.
        assertSame(earlier, raised, "the slot released first reports first")
        assertEquals(emptyList(), raised.suppressed.toList(), "the later failure is not chained onto it")
        assertEquals(listOf("first", "second"), restored, "slots are released in capture order")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun teardownFailureRestoresOtherProperties(removeStyle: Boolean) = runComposeSwingTest {
        val failure = object : IllegalStateException() {}
        val events = ArrayList<String>()
        var styled by mutableStateOf(true)
        val style = declaringStyle(events, failure) { removeStyle || styled }
        setContent {
            SwingNode(
                factory = { StyleProbe("probe") },
                modifier =
                    if (styled || !removeStyle) SwingModifier.styleable(PlainProbeContainer, style) else SwingModifier,
            ) {}
        }
        val probe = onProbe("probe").fetch()

        styled = false
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitIdle() })
        assertEquals(PROBE_OWN_VALUE, probe.first, "a property taken apart after the failure is restored")
        assertEquals(PROBE_OWN_VALUE, probe.second)
        assertNull(probe.toolTipText, "the failing contributor's own property is restored")
        assertEquals(listOf("attach", "update styled", "detach"), events)
    }

    @Test
    fun componentTeardownFailureRestoresOtherProperties() = runComposeSwingTest {
        val failure = IllegalStateException("The detach failed")
        val events = ArrayList<String>()
        val probe = StyleProbe()
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(probe).attachedTo(owner)
        try {
            holder.applyModifierDiff(
                SwingModifier.styleable(PlainProbeContainer, declaringStyle(events, failure) { true }),
            )
            assertEquals("styled", probe.first)

            assertSame(failure, failureOf { holder.resetModifierState() })

            assertEquals(PROBE_OWN_VALUE, probe.first)
            assertEquals(PROBE_OWN_VALUE, probe.second)
            assertNull(probe.toolTipText)
            assertEquals(listOf("attach", "update styled", "detach"), events)
        } finally {
            owner.dispose()
        }
    }

    @Test
    fun aFailedRestoreStillRunsAfterTheDetachFailureWhichIsTheOneThrown() = runComposeSwingTest {
        val detachFailure = IllegalStateException("The detach failed")
        val restoreFailure = IllegalStateException("The restore failed")
        var restores = 0
        val unrestorable =
            ComponentPropertyDescriptor<JComponent, String?>(
                "name",
                { it.name },
                { component, value ->
                    if (value == null) {
                        restores++
                        throw restoreFailure
                    }
                    component.name = value
                },
            )
        val named = stylePropertyOf(unrestorable)
        val throwing =
            stylePropertyOf { _: Unit -> ToolTipContribution("styled", ArrayList(), detachFailure = detachFailure) }
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(JLabel()).attachedTo(owner)
        try {
            holder.applyModifierDiff(
                SwingModifier.styleable(PlainProbe) {
                    named.provide("declared")
                    throwing.provide(Unit)
                },
            )

            val thrown = failureOf { holder.applyModifierDiff(SwingModifier.styleable(PlainProbe) { }) }

            assertSame(detachFailure, thrown)
            assertEquals(1, restores, "the restore still runs after the detach failure")
            assertTrue(thrown.suppressed.isEmpty(), "the failed restore is not chained onto it")
        } finally {
            holder.resetModifierState()
            owner.dispose()
        }
    }

    @Test
    fun failedUpdateDetachesOnce() = runComposeSwingTest {
        val events = ArrayList<String>()
        val failing =
            stylePropertyOf { _: Unit ->
                ToolTipContribution("styled", events, updateFailure = IllegalStateException("The property failed"))
            }
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(StyleProbe()).attachedTo(owner)
        try {
            assertFailsWith<IllegalStateException> {
                holder.applyModifierDiff(SwingModifier.styleable(PlainProbeContainer) { failing.provide(Unit) })
            }
            assertEquals(listOf("attach", "update styled"), events)
            events.clear()

            holder.applyModifierDiff(SwingModifier.styleable(PlainProbeContainer) { })

            assertEquals(listOf("detach"), events, "the node whose update threw comes apart once the style drops it")
        } finally {
            holder.resetModifierState()
            owner.dispose()
        }
    }

    @Test
    fun unrestoredPropertyIsReported() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        val unrestored =
            stylePropertyOf(
                ComponentPropertyDescriptor<JLabel, String?>(
                    "toolTipText",
                    { it.toolTipText },
                    { label, value -> label.toolTipText = value ?: "left behind" },
                ),
            )
        setContent {
            SwingNode(
                factory = { JLabel("own text") },
                modifier = SwingModifier.styleable(PlainProbe) { if (declared) unrestored.provide("declared") },
            )
        }

        declared = false
        assertFailsWith<AssertionError> { awaitIdle() }
        onNodeOfType<JLabel>().assertProperty("left behind") { toolTipText }
    }

    @Test
    fun aResolveAfterOneThatFailedInstallsTheDeclarationsItNeverReached() = runComposeSwingTest {
        val armed = AtomicBoolean()
        val first = stylePropertyOf(failOnceFirstDescriptor(armed))
        val grown = mutableStateOf(false)
        val modifier =
            SwingModifier.styleable(PlainProbe) {
                first.provide(if (grown.value) "grown" else "plain")
                if (grown.value) ProbeSecond.provide("reached")
            }
        val owner = TestCompositionOwner()
        val probe = StyleProbe()
        val holder = CreatedNodeHolder(probe).attachedTo(owner)
        try {
            holder.applyModifierDiff(modifier)
            assertEquals("plain", probe.first)
            armed.set(true)

            grown.value = true
            assertFailsWith<IllegalStateException> { awaitIdle() }

            holder.applyModifierDiff(modifier)

            assertEquals("grown", probe.first)
            assertEquals("reached", probe.second, "the next resolve installs the property the failed one never reached")
        } finally {
            holder.resetModifierState()
            owner.dispose()
        }
    }

    @Test
    fun aLayoutNodeWhoseUpdateFailedIsUpdatedByTheNextResolve() = runComposeSwingTest {
        val armed = AtomicBoolean()
        val inset = stylePropertyOf { amount: Int -> FailOnceInset(amount, armed) }
        val modifier = SwingModifier.styleable(PlainProbe) { inset.provide(5) }
        val label = DeclaredLayoutLabel()
        val owner = TestCompositionOwner()
        val holder = CreatedNodeHolder(label).attachedTo(owner)
        try {
            armed.set(true)
            assertFailsWith<IllegalStateException> { holder.applyModifierDiff(modifier) }

            holder.applyModifierDiff(modifier)

            assertEquals(
                listOf(5),
                label.declared.map { (it as InsetNode).amount },
                "an equal declaration is not adopted over an update that failed",
            )
        } finally {
            holder.resetModifierState()
            owner.dispose()
        }
    }

    @Test
    fun aFailedStyleLeavesAnIndependentStyleCurrentAndTheCallerModifierIntact() = runComposeSwingTest {
        var phase by mutableStateOf("initial")
        var ancestor by mutableStateOf("before")
        val failure = IllegalStateException("Style block failed")
        setContent {
            ProbeContainer(null, style = { InheritedFirst.provide(ancestor) }) {
                SwingNode(
                    factory = { StyleProbe("failing") },
                    modifier =
                        SwingModifier
                            .property(SecondDescriptor, "caller")
                            .styleable(PlainProbe) {
                                if (phase == "fail") throw failure
                            },
                )
                ProbeLeaf("independent", style = { ProbeSecond.provide(phase) }, kind = PlainProbe)
            }
        }
        onProbe("failing").assertProperty("before") { first }.assertProperty("caller") { second }

        phase = "fail"
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitIdle() })
        onProbe("independent").assertProperty("fail") { second }

        phase = "valid"
        ancestor = "after"
        awaitIdle()

        onProbe("failing").assertProperty("after") { first }.assertProperty("caller") { second }
        onProbe("independent").assertProperty("valid") { second }
    }

    @Test
    fun restyleRefusedForItsTargetReleasesTheDroppedPropertyOnTheNextValidRestyle() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        setContent {
            SwingNode(
                factory = { JLabel().apply { background = Color.BLUE } },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        when (phase) {
                            0 -> background(Color.RED)
                            1 -> ButtonOnlyProperty.provide(Unit)
                            else -> Unit
                        }
                    },
            )
        }
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty(Color.RED) { background }

        phase = 1
        assertFailsWith<IllegalStateException> { awaitIdle() }
        phase = 2
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
    }

    @Test
    fun restyleWhoseLayoutDeclarationFailsReleasesItsPropertyOnTheNextValidRestyle() = runComposeSwingTest {
        var phase by mutableStateOf(0)
        val failure = IllegalArgumentException("Layout update failed")
        val failing = stylePropertyOf<Unit> { UpdateFailingLayout(failure) }
        setContent {
            SwingNode(factory = { JPanel(InsetLayout()) }) {
                SwingNode(
                    factory = { JLabel().apply { background = Color.BLUE } },
                    modifier =
                        SwingModifier.styleable(PlainProbe) {
                            if (phase == 1) {
                                background(Color.RED)
                                failing.provide(Unit)
                            }
                        },
                )
            }
        }
        awaitIdle()

        phase = 1
        assertSame(failure, assertFailsWith<IllegalArgumentException> { awaitIdle() })
        phase = 2
        awaitIdle()

        onNodeOfType<JLabel>().assertProperty(Color.BLUE) { background }
    }
}

private val ToolTip =
    ComponentPropertyDescriptor<JComponent, String?>(
        "toolTipText",
        { it.toolTipText },
        { component, value -> component.toolTipText = value },
    )

/** Runs [block], which must fail, with uncaught-exception reports rethrown so the first failure reaches the caller. */
private fun failureOf(block: () -> Unit): Throwable {
    val thread = Thread.currentThread()
    val enclosingHandler = thread.uncaughtExceptionHandler
    thread.setUncaughtExceptionHandler { _, raised -> throw raised }
    try {
        return assertFailsWith<Throwable> { block() }
    } finally {
        thread.uncaughtExceptionHandler = enclosingHandler
    }
}

/** A descriptor over [property] whose setter throws [failure] when it restores the original value. */
private fun restoreFailingDescriptor(
    property: KMutableProperty1<StyleProbe, String?>,
    name: String,
    failure: Throwable,
    restored: MutableList<String>,
) = ComponentPropertyDescriptor<StyleProbe, String?>(
    name,
    { property.get(it) },
    { probe, value ->
        property.set(probe, value)
        if (value == PROBE_OWN_VALUE) {
            restored += name
            throw failure
        }
    },
)

/** Declares two probe properties and a [ToolTip] contribution whose detach throws [failure], while [declared]. */
private fun declaringStyle(
    events: MutableList<String>,
    failure: Throwable,
    declared: () -> Boolean,
): SwingStyle<ProbeContainerScope> {
    val throwing = stylePropertyOf { _: Unit -> ToolTipContribution("styled", events, detachFailure = failure) }
    return SwingStyle {
        if (declared()) {
            ProbeSecond.provide("styled")
            InheritedFirst.provide("styled")
            throwing.provide(Unit)
        }
    }
}

/** Contributes [value] to [ToolTip], logs its lifecycle in [events] and fails where told. */
private class ToolTipContribution(
    private val value: String,
    private val events: MutableList<String>,
    private val updateFailure: Throwable? = null,
    private val detachFailure: Throwable? = null,
) : SwingModifier.NodeElement<JComponent, ToolTipContribution.Node>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java

    override val name: String get() = "toolTipText"

    override fun create(): Node = Node(events, detachFailure)

    override fun update(node: Node) {
        events += "update $value"
        updateFailure?.let { throw it }
        node.value = value
    }

    override fun equals(other: Any?): Boolean =
        other is ToolTipContribution && value == other.value && events === other.events

    override fun hashCode(): Int = 31 * value.hashCode() + System.identityHashCode(events)

    class Node(
        private val events: MutableList<String>,
        private val detachFailure: Throwable?,
    ) : SwingModifier.ComponentNode<JComponent>(),
        PropertyModifierNode {
        var value: String? = null

        override fun ComponentPropertyScope.applyProperties() {
            value?.let { set(ToolTip, it) }
        }

        override fun onAttach() {
            events += "attach"
        }

        override fun onDetach() {
            events += "detach"
            detachFailure?.let { throw it }
        }
    }
}

private fun failOnceFirstDescriptor(armed: AtomicBoolean) = ComponentPropertyDescriptor<StyleProbe, String?>(
    "first",
    { it.first },
    { probe, value ->
        check(!armed.getAndSet(false)) { "The write failed" }
        probe.first = value
    },
)

/** A layout node declaration whose update fails once while [armed], before writing. */
private class FailOnceInset(
    private val amount: Int,
    private val armed: AtomicBoolean,
) : ParentLayoutNodeElement<InsetNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("amount" to amount, "armed" to armed)

    override val parentProtocol: ParentProtocol<*> get() = Inset(amount).parentProtocol

    override val inheritable: Boolean get() = true

    override fun create(): InsetNode = InsetNode(0, FailOnceInset::class.java)

    override fun update(node: InsetNode) {
        check(!armed.getAndSet(false)) { "The update failed" }
        node.amount = amount
    }

    override fun equals(other: Any?): Boolean =
        other is FailOnceInset && amount == other.amount && armed === other.armed

    override fun hashCode(): Int = 31 * amount.hashCode() + System.identityHashCode(armed)
}

private val ButtonOnlyProperty =
    stylePropertyOf(ComponentPropertyDescriptor<JButton, Unit>("buttonOnly", { }, { _, _ -> }))

/** A layout declaration whose update always throws [failure]. */
private class UpdateFailingLayout(
    private val failure: IllegalArgumentException,
) : ParentLayoutNodeElement<UpdateFailingLayout.Node>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("failure" to failure)

    override val parentProtocol: ParentProtocol<*> get() = MeasuringParent

    override fun create(): Node = Node()

    override fun update(node: Node): Unit = throw failure

    override fun equals(other: Any?): Boolean = other is UpdateFailingLayout && failure === other.failure

    override fun hashCode(): Int = System.identityHashCode(failure)

    class Node : ParentLayoutNode() {
        override val key: Any get() = UpdateFailingLayout::class.java
        override val parentProtocol: ParentProtocol<*> get() = MeasuringParent
    }
}

/** Throws [failure] from the contribution of its node. */
private class ThrowingContributor(
    private val failure: Throwable,
    private val runs: MutableList<String>,
) : SwingModifier.NodeElement<JComponent, ThrowingContributor.Node>() {
    override val targetType: Class<JComponent> get() = JComponent::class.java

    override val name: String get() = "throwingContributor"

    override fun create(): Node = Node(failure, runs)

    override fun update(node: Node) = Unit

    override fun equals(other: Any?): Boolean = other is ThrowingContributor && failure === other.failure

    override fun hashCode(): Int = System.identityHashCode(failure)

    class Node(
        private val failure: Throwable,
        private val runs: MutableList<String>,
    ) : SwingModifier.ComponentNode<JComponent>(),
        PropertyModifierNode {
        override fun ComponentPropertyScope.applyProperties() {
            runs += "applyProperties"
            throw failure
        }
    }
}
