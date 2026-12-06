// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.core

import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.rememberCompositionContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Component
import javax.swing.JPanel
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.fail

/**
 * The `effectContext` of [OnDemandComposition] adds elements to the context of its nodes' `coroutineScope`,
 * and refuses elements that would replace the composition's job or dispatcher.
 */
class OnDemandEffectContextTest {
    @Test
    fun anUnplacedCompositionGivesItsNodesTheScaleItWasGiven() = runComposeSwingTest {
        val parent = parentContext()
        val scale = FixedScale(0f)
        val element = TestContextElement()
        val probe = ContextProbe()
        val composition =
            OnDemandComposition(parent, scale + element) {
                Panel(modifier = SwingModifier.probing(probe)) {}
            }
        try {
            assertSame(scale, probe.context[MotionDurationScale], "the node scope carries the given scale")
            assertSame(element, probe.context[TestContextElement], "the node scope carries the given context element")
        } finally {
            composition.dispose()
        }
    }

    @Test
    fun aPlacedCompositionGivesItsNodesTheScaleItWasGiven() = runComposeSwingTest {
        val parent = parentContext()
        val scale = FixedScale(0f)
        val element = TestContextElement()
        val probe = ContextProbe()
        val host = JPanel()
        val composition =
            OnDemandComposition(parent, host, addingTo(host), scale + element) {
                Panel(modifier = SwingModifier.probing(probe)) {}
            }
        try {
            assertSame(scale, probe.context[MotionDurationScale], "the node scope carries the given scale")
            assertSame(element, probe.context[TestContextElement], "the node scope carries the given context element")
        } finally {
            composition.dispose()
        }
    }

    @Test
    fun aCompositionGivenNoEffectContextKeepsTheParentScale() {
        val scale = FixedScale(0.25f)
        runComposeSwingTest(effectContext = scale) {
            val inParent = ContextProbe()
            lateinit var parent: CompositionContext
            setContent {
                parent = rememberCompositionContext()
                Panel(modifier = SwingModifier.probing(inParent)) {}
            }
            assertSame(scale, inParent.context[MotionDurationScale], "the parent node scope carries the override")
            val probe = ContextProbe()
            val composition = OnDemandComposition(parent) { Panel(modifier = SwingModifier.probing(probe)) {} }
            try {
                assertSame(
                    inParent.context[MotionDurationScale],
                    probe.context[MotionDurationScale],
                    "without an effect context the node scope keeps the scale of the parent",
                )
            } finally {
                composition.dispose()
            }
        }
    }

    @Test
    fun aJobInTheEffectContextIsRefused() = runComposeSwingTest {
        val parent = parentContext()
        val foreignJob = Job()
        try {
            val failure =
                assertFailsWith<IllegalArgumentException> {
                    OnDemandComposition(parent, foreignJob) { fail("Content ran with a Job in effectContext") }
                }
            assertContains(failure.message.orEmpty(), "effectContext cannot contain a Job")
        } finally {
            foreignJob.cancel()
        }
    }

    @Test
    fun aDispatcherInTheEffectContextIsRefused() = runComposeSwingTest {
        val parent = parentContext()
        val host = JPanel()
        val failure =
            assertFailsWith<IllegalArgumentException> {
                OnDemandComposition(parent, host, addingTo(host), StandardTestDispatcher()) {
                    fail("Content ran with a dispatcher in effectContext")
                }
            }
        assertContains(failure.message.orEmpty(), "effectContext cannot contain a CoroutineDispatcher")
    }

    private fun ComposeSwingTest.parentContext(): CompositionContext {
        lateinit var parent: CompositionContext
        setContent { parent = rememberCompositionContext() }
        return parent
    }
}

private class FixedScale(
    override val scaleFactor: Float,
) : MotionDurationScale

private class TestContextElement : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TestContextElement>
}

/** Records the scope a node it creates sees. */
private class ContextProbe {
    lateinit var scope: CoroutineScope
    val context: CoroutineContext get() = scope.coroutineContext
}

private fun SwingModifier.probing(probe: ContextProbe): SwingModifier = this then ProbeElement(probe)

private class ProbeElement(
    private val probe: ContextProbe,
) : SwingModifier.NodeElement<Component, ProbeNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("probe" to probe)

    override val targetType: Class<Component> get() = Component::class.java

    override fun create(): ProbeNode = ProbeNode(probe)

    override fun update(node: ProbeNode) = Unit

    override fun equals(other: Any?): Boolean = other is ProbeElement && other.probe === probe

    override fun hashCode(): Int = System.identityHashCode(probe)
}

private class ProbeNode(
    private val probe: ContextProbe,
) : SwingModifier.ComponentNode<Component>() {
    override fun onAttach() {
        probe.scope = coroutineScope
    }
}
