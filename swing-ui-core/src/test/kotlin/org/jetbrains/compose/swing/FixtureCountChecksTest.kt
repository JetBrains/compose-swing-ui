// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import org.jetbrains.compose.swing.fixtures.ComposableFixture
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.window.Window
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.awt.GraphicsEnvironment
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.SwingUtilities
import kotlin.test.assertContains
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests that [countTests] ignores requests from components outside both hosts, and counts those of a child that
 * left a host in the change that made them.
 */
class FixtureCountChecksTest {
    @Test
    fun aComponentOutsideBothHostsIsNotCounted() {
        val fixture = OutsideRepaintFixture()
        // One repaint and one revalidation in a host and one of each outside it: exactly one of each is counted,
        // and the host's revalidation lays the host out once.
        val permissiveTests = fixture.countTests(1, 1, 1, fixture::requestInsideAndOutside)
        assertTrue(permissiveTests.isNotEmpty())
        permissiveTests.forEach { it.executable.execute() }
        val repaintTests = fixture.countTests(0, 1, 1, fixture::requestInsideAndOutside)
        assertTrue(repaintTests.isNotEmpty())
        repaintTests.forEach { test ->
            val failure = assertFailsWith<AssertionError> { test.executable.execute() }
            assertContains(checkNotNull(failure.message), "repaints; the pinned maximum is 0")
        }
        val revalidationTests = fixture.countTests(1, 0, 1, fixture::requestInsideAndOutside)
        assertTrue(revalidationTests.isNotEmpty())
        revalidationTests.forEach { test ->
            val failure = assertFailsWith<AssertionError> { test.executable.execute() }
            assertContains(checkNotNull(failure.message), "revalidations; the pinned maximum is 0")
        }
    }

    @TestFactory
    fun aComponentOutsideBothHostsIsNotCountedWhenRequestedDuringApply() = OutsideRepaintInApplyFixture().countTests()

    @Test
    fun aPinnedRepaintCeilingOverridesRawSwingDuringApply() =
        assertPinOverridesRaw("repaints", RemovedInApplyChildFixture { it.repaint() })

    @Test
    fun aPinnedRevalidationCeilingOverridesRawSwingDuringApply() =
        assertPinOverridesRaw("revalidations", RemovedInApplyChildFixture { it.revalidate() })

    @Test
    fun aPinnedLayoutCeilingOverridesRawSwingDuringApply() = assertPinOverridesRaw(
        "host layout passes",
        RemovedInApplyChildFixture { it.parent.parent.doLayout() },
    )

    @Test
    fun aRequestFromAReplacementWindowIsCounted() {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val fixture = ReplacedWindowFixture()
        assertCounted(fixture, "repaints", fixture::requestFromReplacement)
    }

    @Test
    fun aRequestFromAReplacementWindowDuringApplyIsCounted() {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        assertCounted(ReplacedInApplyWindowFixture(), "repaints")
    }

    @Test
    fun aPinnedRepaintCeilingOverridesRawSwing() =
        RemovedChildFixture { it.repaint() }.let { assertPinOverridesRaw("repaints", it, it::requestInChange) }

    @Test
    fun aPinnedRevalidationCeilingOverridesRawSwing() =
        RemovedChildFixture { it.revalidate() }.let { assertPinOverridesRaw("revalidations", it, it::requestInChange) }

    @Test
    fun aPinnedLayoutCeilingOverridesRawSwing() = RemovedChildFixture { it.parent.parent.doLayout() }
        .let { assertPinOverridesRaw("host layout passes", it, it::requestInChange) }

    /** The fixture fails on [count] unpinned, passes with its ceiling set high, and fails naming it when set to 0. */
    private fun assertPinOverridesRaw(
        count: String,
        fixture: ComposableFixture<*, *>,
        duringChange: () -> Unit = {},
    ) {
        fun tests(ceiling: Int?) = fixture.countTests(
            maxRepaints = ceiling.takeIf { count == "repaints" },
            maxRevalidations = ceiling.takeIf { count == "revalidations" },
            maxLayouts = ceiling.takeIf { count == "host layout passes" },
            duringChange = duringChange,
        )
        assertCounted(fixture, count, duringChange)
        val permissiveTests = tests(1000)
        assertTrue(permissiveTests.isNotEmpty())
        permissiveTests.forEach { test -> test.executable.execute() }
        val tests = tests(0)
        assertTrue(tests.isNotEmpty())
        tests.forEach { test ->
            val failure = assertFailsWith<AssertionError> { test.executable.execute() }
            assertContains(checkNotNull(failure.message), "$count; the pinned maximum is 0")
        }
    }

    private fun assertCounted(
        fixture: ComposableFixture<*, *>,
        request: String,
        duringChange: () -> Unit = {},
    ) {
        val tests = fixture.countTests(duringChange = duringChange)
        assertTrue(tests.isNotEmpty())
        tests.forEach { test ->
            val failure = assertFailsWith<AssertionError> { test.executable.execute() }
            assertContains(checkNotNull(failure.message), "$request; raw Swing asked for")
        }
    }
}

/**
 * Composes a panel; its raw arm adds a child to the panel and removes it. The composed arm does the same making
 * [request] of the child in between, when the test calls [requestInChange] while the change is recorded.
 */
@Suppress(
    // Each count run composes the fixture once and disposes it before the next, so panel is the one live component.
    "SwingNodeFactoryReusesComponent",
)
private open class RemovedChildFixture(
    protected val request: (JLabel) -> Unit,
) : ComposableFixture<StepParameters, JPanel>(StepParameters(0)) {
    protected var panel: JPanel? = null

    override val alternatives: List<StepParameters> = listOf(initial.copy(step = 1))

    @Composable
    override fun Content(parameters: StepParameters) {
        SwingNode(factory = { JPanel().also { panel = it } })
    }

    fun requestInChange() {
        val child = JLabel()
        checkNotNull(panel).add(child)
        request(child)
        checkNotNull(panel).remove(child)
        assertNull(child.parent)
    }

    override fun createRawSwing(): JPanel = JPanel()

    override fun updateRawSwing(
        component: JPanel,
        parameters: StepParameters,
    ) {
        if (parameters.step > 0) {
            val child = JLabel()
            component.add(child)
            component.remove(child)
        }
    }
}

/** A [RemovedChildFixture] whose composed arm makes its request in a [SideEffect] during the apply. */
private class RemovedInApplyChildFixture(
    request: (JLabel) -> Unit,
) : RemovedChildFixture(request) {
    @Composable
    override fun Content(parameters: StepParameters) {
        super.Content(parameters)
        SideEffect {
            if (parameters.step > 0) requestInChange()
        }
    }
}

/** Composes a window that a change replaces, and keeps each window's root pane by the step that composed it. */
private class ReplacedWindowFixture : ComposableFixture<StepParameters, JFrame>(StepParameters(0)) {
    private val rootPanes = mutableMapOf<Int, JRootPane>()

    override val alternatives: List<StepParameters> = listOf(initial.copy(step = 1))

    @Composable
    override fun Content(parameters: StepParameters) {
        Window(onCloseRequest = {}, undecorated = parameters.step > 0) {
            SideEffect { rootPanes[parameters.step] = rootPane }
        }
    }

    /** Asks the replacement window's root pane for a repaint, once it is a window other than the original. */
    fun requestFromReplacement() {
        val original = checkNotNull(rootPanes[0])
        val replacement = checkNotNull(rootPanes[1])
        assertNotSame(SwingUtilities.getWindowAncestor(original), SwingUtilities.getWindowAncestor(replacement))
        replacement.repaint()
    }

    override fun createRawSwing(): JFrame = JFrame()

    override fun updateRawSwing(
        component: JFrame,
        parameters: StepParameters,
    ): Unit = Unit
}

/** Composes a window that a change replaces and whose root pane asks for a repaint when it is composed. */
private class ReplacedInApplyWindowFixture : ComposableFixture<StepParameters, JFrame>(StepParameters(0)) {
    override val alternatives: List<StepParameters> = listOf(initial.copy(step = 1))

    @Composable
    override fun Content(parameters: StepParameters) {
        Window(onCloseRequest = {}, undecorated = parameters.step > 0) {
            SideEffect {
                if (parameters.step > 0) rootPane.repaint()
            }
        }
    }

    override fun createRawSwing(): JFrame = JFrame()

    override fun updateRawSwing(
        component: JFrame,
        parameters: StepParameters,
    ): Unit = Unit
}

/** The parameters of the fixtures in this file, which differ by a step number. */
private data class StepParameters(
    val step: Int,
)

/** Composes a panel, and has a component outside both hosts that [requestInsideAndOutside] makes requests of. */
@Suppress(
    // Each count run composes the fixture once and disposes it before the next, so panel is the one live component.
    "SwingNodeFactoryReusesComponent",
)
private class OutsideRepaintFixture : ComposableFixture<StepParameters, JPanel>(StepParameters(0)) {
    private val outside = JLabel().also { JPanel().add(it) }
    private var panel: JPanel? = null

    override val alternatives: List<StepParameters> = listOf(initial.copy(step = 1))

    @Composable
    override fun Content(parameters: StepParameters) {
        SwingNode(factory = { JPanel().also { panel = it } })
    }

    fun requestInsideAndOutside() {
        checkNotNull(panel).repaint()
        checkNotNull(panel).revalidate()
        outside.repaint()
        outside.revalidate()
    }

    override fun createRawSwing(): JPanel = JPanel()

    override fun updateRawSwing(
        component: JPanel,
        parameters: StepParameters,
    ): Unit = Unit
}

/** Composes nothing, and asks for a repaint and a revalidation of a component outside both hosts on every change. */
private class OutsideRepaintInApplyFixture : ComposableFixture<StepParameters, JPanel>(StepParameters(0)) {
    private val outside = JLabel().also { JPanel().add(it) }

    override val alternatives: List<StepParameters> = listOf(initial.copy(step = 1))

    @Composable
    override fun Content(parameters: StepParameters) {
        val step = parameters.step
        @Suppress(
            // The fixture's subject is a request made during the apply, as a caller's effect might.
            "SwingInvalidationInComposition",
        )
        SideEffect {
            outside.putClientProperty("step", step)
            outside.repaint()
            outside.revalidate()
        }
    }

    override fun createRawSwing(): JPanel = JPanel()

    override fun updateRawSwing(
        component: JPanel,
        parameters: StepParameters,
    ): Unit = Unit
}
