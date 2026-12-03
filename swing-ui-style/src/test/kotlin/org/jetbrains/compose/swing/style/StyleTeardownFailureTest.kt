// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.DeclaredLayoutLabel
import org.jetbrains.compose.swing.node.Inset
import org.jetbrains.compose.swing.node.InsetNode
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullAndEmptySource
import org.junit.jupiter.params.provider.ValueSource
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.reflect.KMutableProperty1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class StyleTeardownFailureTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = ["original"])
    fun failedCustomSlotRemovalPreservesTheOuterDeclaration(originalToolTip: String?) = runComposeSwingTest {
        val failure = IllegalStateException("The detach failed")
        val events = ArrayList<String>()
        val throwing =
            stylePropertyOf { _: Unit ->
                LifecycleElement("styled", events, detachFailure = failure, overwritesToolTip = true)
            }
        var declared by mutableStateOf(true)
        setContent {
            SwingNode(
                factory = { JLabel().apply { toolTipText = originalToolTip } },
                modifier =
                    SwingModifier
                        .styleable(PlainProbe) { if (declared) throwing.provide(Unit) }
                        .property(ComponentProperties.toolTipText, "outer"),
            )
        }
        awaitIdle()
        onNodeOfType<JLabel>().assertProperty("outer") { toolTipText }

        declared = false
        assertSame(failure, assertFailsWith<IllegalStateException> { awaitIdle() })

        assertEquals(listOf("attach", "update styled", "detach"), events)
        onNodeOfType<JLabel>().assertProperty("outer") { toolTipText }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun everyDeclarationIsReleasedInReverseOrderAndEachFailureIsReported(removeNode: Boolean) = runComposeSwingTest {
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
        assertSame(later, raised, "the declaration released first reports first")
        assertEquals(listOf(earlier), raised.suppressed.toList(), "the earlier declaration is still released")
        assertEquals(listOf("second", "first"), restored, "declarations are released in reverse order")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun teardownFailureRestoresOtherProperties(removeStyle: Boolean) = runComposeSwingTest {
        val failure = object : IllegalStateException() {}
        val events = ArrayList<String>()
        val throwing = stylePropertyOf { _: Unit -> LifecycleElement("styled", events, detachFailure = failure) }
        var styled by mutableStateOf(true)
        val style =
            SwingStyle<ProbeContainerScope> {
                if (removeStyle || styled) {
                    ProbeSecond.provide("styled")
                    InheritedFirst.provide("styled")
                    throwing.provide(Unit)
                }
            }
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
        assertEquals(listOf("attach", "update styled", "detach"), events)
    }

    @Test
    fun failedUpdateDetachesOnce() = runComposeSwingTest {
        val events = ArrayList<String>()
        val failing =
            stylePropertyOf { _: Unit ->
                LifecycleElement("styled", events, updateFailure = IllegalStateException("The property failed"))
            }
        var declared by mutableStateOf(false)
        setContent {
            SwingNode(
                factory = { StyleProbe() },
                modifier = SwingModifier.styleable(PlainProbeContainer) { if (declared) failing.provide(Unit) },
            ) {}
        }
        awaitIdle()

        declared = true
        assertFailsWith<IllegalStateException> { awaitIdle() }
        assertEquals(listOf("attach", "update styled"), events)
        events.clear()

        declared = false
        awaitIdle()

        assertEquals(listOf("detach"), events, "the node whose update threw comes apart once the style drops it")
    }

    @Test
    fun unrestoredPropertyIsReported() = runComposeSwingTest {
        var declared by mutableStateOf(true)
        val unrestored =
            stylePropertyOf { value: String ->
                NonRestoringLifecycleElement(value)
            }
        setContent {
            SwingNode(
                factory = { JLabel("own text") },
                modifier = SwingModifier.styleable(PlainProbe) { if (declared) unrestored.provide("left behind") },
            )
        }

        declared = false
        assertFailsWith<AssertionError> { awaitIdle() }
        onNodeOfType<JLabel>().assertProperty("left behind") { toolTipText }
    }

    @Test
    fun aResolveAfterOneThatFailedInstallsTheDeclarationsItNeverReached() = runComposeSwingTest {
        val armed = AtomicBoolean()
        val failOnceFirst = stylePropertyOf(failOnceFirstDescriptor(armed))
        var grown by mutableStateOf(false)
        var pass by mutableIntStateOf(0)
        setContent {
            SwingNode(
                factory = { StyleProbe("probe") },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        readPass(pass)
                        failOnceFirst.provide(if (grown) "grown" else "plain")
                        if (grown) ProbeSecond.provide("reached")
                    },
            )
        }
        awaitIdle()
        onProbe("probe").assertProperty("plain") { first }
        armed.set(true)

        grown = true
        assertFailsWith<IllegalStateException> { awaitIdle() }
        onProbe("probe").assertProperty(
            PROBE_OWN_VALUE,
            "the property the failed pass never reached is not installed",
        ) { second }

        pass++
        awaitIdle()

        onProbe("probe").assertProperty("grown") { first }
        onProbe("probe").assertProperty(
            "reached",
            "the next resolve installs the property the failed one never reached",
        ) { second }
    }

    @Test
    fun aLayoutNodeWhoseUpdateFailedIsUpdatedByTheNextResolve() = runComposeSwingTest {
        val armed = AtomicBoolean()
        val inset = stylePropertyOf { amount: Int -> FailOnceInset(amount, armed) }
        var insetDeclared by mutableStateOf(false)
        var pass by mutableIntStateOf(0)
        setContent {
            SwingNode(
                factory = { DeclaredLayoutLabel() },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        readPass(pass)
                        if (insetDeclared) inset.provide(5)
                    },
            )
        }
        awaitIdle()
        armed.set(true)

        insetDeclared = true
        assertFailsWith<IllegalStateException> { awaitIdle() }

        pass++
        awaitIdle()

        onNodeOfType<DeclaredLayoutLabel>().assertProperty(
            listOf(5),
            "an equal declaration is not adopted over an update that failed",
        ) { declared.map { (it as InsetNode).amount } }
    }

    @Test
    fun aNodeRefusedOnAttachThrowsTheRefusalWithTheRollbacksRepeatOfItSuppressed() = runComposeSwingTest {
        val refusal = IllegalStateException("attach refused")
        val repeat = IllegalStateException("detach refused again")
        val node = AttachRefusingNode(refusal, repeat)
        val failure =
            assertFailsWith<IllegalStateException> {
                setContent {
                    Panel(
                        modifier =
                            SwingModifier.styleable(
                                SwingStyle<ContainerStyleScope> {
                                    nodeElementProperty.provide(NodeOf(node, additive = false))
                                },
                            ),
                    ) {}
                }
            }
        assertSame(refusal, failure)
        assertSame(repeat, failure.suppressed.single())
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

    override fun create(): InsetNode = InsetNode(0)

    override fun update(node: InsetNode) {
        check(!armed.getAndSet(false)) { "The update failed" }
        node.amount = amount
    }

    override fun equals(other: Any?): Boolean =
        other is FailOnceInset && amount == other.amount && armed === other.armed

    override fun hashCode(): Int = 31 * amount.hashCode() + System.identityHashCode(armed)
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

private val nodeElementProperty = stylePropertyOf<SwingModifier.Element> { it }

private class AttachRefusingNode(
    private val attachFailure: Throwable,
    private val detachFailure: Throwable,
) : SwingModifier.ComponentNode<JPanel>() {
    override fun onAttach(): Unit = throw attachFailure

    override fun onDetach(): Unit = throw detachFailure
}

private class NodeOf<N : SwingModifier.ComponentNode<JPanel>>(
    private val node: N,
    override val additive: Boolean = true,
) : SwingModifier.NodeElement<JPanel, N>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("node" to node, "additive" to additive)

    override val targetType: Class<JPanel> get() = JPanel::class.java

    override fun create(): N = node

    override fun update(node: N) = Unit

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}
