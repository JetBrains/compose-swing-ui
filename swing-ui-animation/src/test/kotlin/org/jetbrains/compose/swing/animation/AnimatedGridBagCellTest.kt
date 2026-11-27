// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.animation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.Stretch.atAspectWithin
import org.jetbrains.compose.swing.animation.core.MutableTransitionState
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.Constrainable
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.foundation.layout.Constraints
import org.jetbrains.compose.swing.foundation.layout.aspectRatio
import org.jetbrains.compose.swing.foundation.layout.cyclesUntilStable
import org.jetbrains.compose.swing.foundation.layout.fillMaxWidth
import org.jetbrains.compose.swing.foundation.layout.onSizeChanged
import org.jetbrains.compose.swing.foundation.layout.swingParentSlots
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.minimumSize
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.test.screenshot.captureToImage
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Dimension
import java.awt.GridBagConstraints
import javax.swing.JComponent
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val WIDTH = 320
private const val TRANSITION_MILLIS = 1000
private const val CONTAINER = "container"
private const val CONTENT = "content"

/** The size of [content] at the width of the cell. */
private val AtCellWidth = Dimension(WIDTH, (WIDTH * 9f / 16f).roundToInt())

/** The size of the container with [content] at its natural height: 16:9 at twice the width of the cell. */
private val AtNaturalWidth = Dimension(WIDTH, (2 * WIDTH * 9f / 16f).roundToInt())

/**
 * Animated containers in a `GridBagLayout` cell that fills its width, with content wider than the cell. Short of the
 * preferred width, `GridBagLayout` lays the cell out by minimum sizes. The content is a label with no minimum size at a
 * ratio, which has no height at its minimum width. The container is laid out at the cell's width and the content's
 * height there, whatever the transition it shows, or showed, the content with.
 */
class AnimatedGridBagCellTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("entryContainers")
    fun `all geometry entry points fit the cell at rest and completion`(name: String) {
        assertCellSizes(name)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("exitContainers")
    fun `size keeping exits fit the cell halfway through the transition`(name: String) {
        assertCellSizes(name, partWay = true)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("replacementContainers")
    fun `replacement and animateContentSize fit the cell at rest and after growth`(name: String) {
        assertCellSizes(name)
    }

    private fun assertCellSizes(
        name: String,
        partWay: Boolean = false,
    ) {
        val container = (entryContainerMap() + exitContainerMap() + replacementContainerMap()).getValue(name)
        val cell = swingParentSlots(emptyList()).getValue("GridBagLayout fill HORIZONTAL")
        runComposeSwingTest {
            mainClock.autoAdvance = !partWay
            setContent { cell(WIDTH) { container(SwingModifier.placed().testTag(CONTAINER)) } }
            if (partWay) mainClock.advanceTimeBy((TRANSITION_MILLIS / 2).milliseconds)
            awaitIdle()
            val holder = onNodeWithTag(CONTAINER).fetch<JComponent>()
            cyclesUntilStable(holder)
            assertEquals(WIDTH, holder.width, name)
            onNodeWithTag(CONTENT).assertProperty(AtCellWidth, name) { size }
        }
    }

    /** Every enter lays the content out within the rectangle the cell grants the container, and fits at completion. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("delayedEnters")
    fun `delayed entry lays the content out within the granted rectangle and fits at completion`(
        kind: String,
        enter: EnterTransition,
    ) {
        runComposeSwingTest {
            var visible by mutableStateOf(false)
            setContent { EnteringCell(visible, enter) }
            mainClock.autoAdvance = false
            visible = true
            mainClock.advanceTimeBy((TRANSITION_MILLIS + TRANSITION_MILLIS / 2).milliseconds)
            awaitIdle()
            val container = onNodeWithTag(CONTAINER).fetch<JComponent>()
            assertEquals(WIDTH, container.width, "$kind: precondition: the cell grants the container its width")
            if (kind != "fadeIn") {
                assertTrue(container.size != AtCellWidth, "$kind: precondition: the size change was under way")
            }
            onNodeWithTag(CONTENT).assertProperty(atAspectWithin(container.size), kind) { size }
            mainClock.autoAdvance = true
            awaitIdle()
            val settled = onNodeWithTag(CONTAINER).fetch<JComponent>()
            onNodeWithTag(CONTENT).assertProperty(AtCellWidth, kind) { size }
            assertEquals(WIDTH, settled.width, kind)
            // Content wider than the cell leaves the cell short of its preferred width, so the cell is laid out
            // by the container's minimum height, which is read at the content's natural width.
            val natural = (settled as Constrainable).maxIntrinsicWidth(Constraints.Infinity)
            assertTrue(natural > WIDTH, "$kind: precondition: the cell is short of the preferred width: $natural")
            assertEquals(AtNaturalWidth.height, settled.height, kind)
            assertEquals(settled.minimumSize.height, settled.height, kind)
        }
    }

    /**
     * The cell sets the container's width and gives it the height it requests, so on every frame with room the content
     * keeps the cell's width and its height there, from no room or from the container's minimum size, except on the
     * frame the running width equals the cell's: there the content takes its rest size.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("zeroCellEnters")
    fun `zero cell entry preserves the minimum size and keeps the content at the cell's width on every frame`(
        kind: String,
        enter: EnterTransition,
    ) {
        runComposeSwingTest {
            var visible by mutableStateOf(false)
            setContent { EnteringCell(visible, enter) }
            mainClock.autoAdvance = false
            visible = true
            val fitted = mutableListOf<Pair<Dimension, Dimension>>()
            val frames =
                List(2 * TRANSITION_MILLIS / 16 + 2) { frame ->
                    mainClock.advanceTimeByFrame()
                    val container = onNodeWithTag(CONTAINER).fetch<JComponent>()
                    if (kind == "expandIn" && frame == 2) {
                        assertEquals(AtCellWidth.height, (container as Constrainable).minIntrinsicHeight(WIDTH))
                    }
                    if (kind == "expandVertically") {
                        assertEquals(AtNaturalWidth, container.size, "$kind: frame $frame")
                    }
                    if (container.width > 0 && container.height > 0) {
                        fitted += container.size to onNodeWithTag(CONTENT).fetch().size
                    }
                    container.size
                }
            if (kind == "expandIn") {
                assertTrue(fitted.size < frames.size, "$kind: precondition: the container began without room")
            }
            for ((granted, size) in fitted) {
                val expected =
                    if (kind == "expandIn" && granted == AtCellWidth) {
                        Dimension(2 * AtCellWidth.width, 2 * AtCellWidth.height)
                    } else {
                        AtCellWidth
                    }
                assertEquals(expected, size, "$kind: the content in $granted")
            }
            val container = onNodeWithTag(CONTAINER).fetch<JComponent>()
            assertEquals(0, cyclesUntilStable(container), "a paint requests no layout")
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("narrowedContainers")
    fun `visibility and replacement content fill the space a cell narrowed during a size change grants`(
        name: String,
        held: Dimension,
        expected: Dimension,
    ) {
        val container = narrowedContainerMap().getValue(name)
        val cell = swingParentSlots(emptyList()).getValue("GridBagLayout fill HORIZONTAL")
        runComposeSwingTest {
            var width by mutableIntStateOf(WIDTH)
            mainClock.autoAdvance = false
            setContent { cell(width) { container(SwingModifier.placed().testTag(CONTAINER)) } }
            mainClock.advanceTimeBy((TRANSITION_MILLIS / 4).milliseconds)
            awaitIdle()
            width = InNarrowedCell.width
            // Applying the new width moves no time, so the animated width remains the wider one.
            mainClock.advanceTimeByFrame(Duration.ZERO)
            cyclesUntilStable(onNodeWithTag(CONTAINER).fetch<JComponent>())
            val holder = onNodeWithTag(CONTAINER).fetch<JComponent>()
            val content = onNodeWithTag(CONTENT).fetch<JComponent>()
            assertEquals(held, holder.size, "$name: precondition: the cell was narrowed")
            assertEquals(expected, content.size, name)
        }
    }

    @Test
    fun `an expand in a cell narrowed part-way is painted at the size each frame completes at and then fits it`() =
        runComposeSwingTest {
            val (trace, narrowedAt) = expandInACellNarrowedPartWay()
            assertPaintedAtCompletedSizes(trace)
            val completed = trace.sizes(Phase.COMPLETED)
            assertEquals(
                setOf(InNarrowedCell.width),
                completed.drop(narrowedAt).map { it.width }.toSet(),
                "the container is as wide as the cell on every frame after the cell narrowed",
            )
            assertEquals(
                FittingInNarrowedCell,
                completed.last(),
                "the container ends at the cell's width and the content's minimum height",
            )
        }

    @Test
    fun `an expand in a cell narrowed part-way keeps the content at the cell's width bar one frame, then fits it`() =
        runComposeSwingTest {
            val (trace) = expandInACellNarrowedPartWay()
            val reported = trace.steps.filter { it.phase == Phase.REPORTED }
            assertEquals(
                listOf(
                    Dimension(WIDTH, InNarrowedCell.height),
                    Dimension(0, 0),
                    Dimension(WIDTH, InNarrowedCell.height),
                    InNarrowedCell,
                    Dimension(2 * InNarrowedCell.width, InNarrowedCell.height),
                    FittingInNarrowedCell,
                ),
                reported.map { it.size },
                "the content keeps the cell's width and its preferred height there while the expand runs, " +
                    "bar the frame the running width equals the cell's",
            )
            assertEquals(FittingInNarrowedCell, reported.last().size, "the content ends at the size that fits the cell")
            val fitFrame =
                trace.steps.first { it.phase == Phase.COMPLETED && it.size == FittingInNarrowedCell }.frame
            assertEquals(
                fitFrame,
                reported.last().frame,
                "the content fits on the frame the container takes the cell's size",
            )
        }

    /**
     * Drives an expand in a `GridBagLayout` cell that narrows a quarter of the way through it, and returns the trace
     * of the run with the number of the frame the cell narrowed at.
     */
    private fun ComposeSwingTest.expandInACellNarrowedPartWay(): Pair<Trace, Int> {
        val trace = Trace()
        val cell = swingParentSlots(emptyList()).getValue("GridBagLayout fill HORIZONTAL")
        var width by mutableIntStateOf(WIDTH)
        var visible by mutableStateOf(false)
        setContent {
            SwingNode(factory = { TracingPanel(trace) }) {
                cell(width) {
                    AnimatedVisibility(
                        visible = visible,
                        modifier = SwingModifier.placed().testTag(CONTAINER),
                        enter = expandIn(tween(TRANSITION_MILLIS)),
                        exit = ExitTransition.None,
                    ) {
                        TallContent { trace.record(Phase.REPORTED, it) }
                    }
                }
            }
        }
        mainClock.autoAdvance = false
        visible = true
        val transition = TRANSITION_MILLIS.milliseconds
        val narrowedAt = (transition / 4 / mainClock.frameDuration).toInt()
        repeat(narrowedAt + (transition * 2 / mainClock.frameDuration).toInt()) { frame ->
            if (frame == narrowedAt) width = InNarrowedCell.width
            drivePaintedFrame(trace, frame)
        }
        return trace to narrowedAt
    }

    /**
     * Records in [trace] the size frame [frame] paints the container at, and the size the container completes it at.
     */
    private fun ComposeSwingTest.drivePaintedFrame(
        trace: Trace,
        frame: Int,
    ) {
        trace.frame = frame
        mainClock.advanceTimeByFrame()
        val container = onNodeWithTag(CONTAINER).fetch<JComponent>()
        onNodeOfType<TracingPanel>().fetch().watched = container
        captureToImage()
        trace.record(Phase.COMPLETED, container.size)
    }

    private fun assertPaintedAtCompletedSizes(trace: Trace) {
        fun framesAndSizes(phase: Phase) = trace.steps.filter { it.phase == phase }.map { it.frame to it.size }
        assertEquals(
            framesAndSizes(Phase.COMPLETED),
            framesAndSizes(Phase.PAINT),
            "each frame paints the container once, at the size the frame completed at, and the paint keeps that size",
        )
    }

    @Test
    fun `an expand in a cell narrower than the content holds the container at its natural size`() =
        runComposeSwingTest {
            val trace = Trace()
            var visible by mutableStateOf(false)
            setContent {
                SwingNode(factory = { TracingPanel(trace) }) {
                    EnteringCell(
                        visible,
                        expandVertically(tween(TRANSITION_MILLIS, TRANSITION_MILLIS)),
                        onContentSize = { trace.record(Phase.REPORTED, it) },
                    )
                }
            }
            mainClock.autoAdvance = false
            visible = true
            repeat((TRANSITION_MILLIS.milliseconds * 2 / mainClock.frameDuration).toInt() + 3) { frame ->
                drivePaintedFrame(trace, frame)
            }
            assertEquals(
                listOf(AtNaturalWidth),
                trace.sizes(Phase.COMPLETED).distinctRuns(),
                "the container's size on every frame",
            )
            assertPaintedAtCompletedSizes(trace)
            assertEquals(
                listOf(AtCellWidth),
                trace.sizes(Phase.REPORTED),
                "the content reports the size that fits the container",
            )
            val container = onNodeWithTag(CONTAINER).fetch<JComponent>()
            assertEquals(0, cyclesUntilStable(container), "a paint asks for no layout")
        }

    /** An [AnimatedVisibility] in a `GridBagLayout` cell that fills the width of a panel as wide as the cell. */
    @Composable
    private fun EnteringCell(
        visible: Boolean,
        enter: EnterTransition,
        onContentSize: (Dimension) -> Unit = {},
    ) {
        Panel(PanelLayout.Flow()) {
            Panel(PanelLayout.GridBag, style = { preferredSize(WIDTH, 2 * WIDTH) }) {
                AnimatedVisibility(
                    visible = visible,
                    modifier =
                        SwingModifier
                            .item(weightx = 1.0, weighty = 1.0, fill = GridBagConstraints.HORIZONTAL)
                            .testTag(CONTAINER),
                    enter = enter,
                    exit = ExitTransition.None,
                ) {
                    Content(onContentSize)
                }
            }
        }
    }

    companion object {
        @JvmStatic
        fun entryContainers(): List<String> = entryContainerMap().keys.toList()

        private fun entryContainerMap(): Map<String, @Composable (SwingModifier) -> Unit> {
            val enters =
                mapOf(
                    "no transition" to EnterTransition.None,
                    "fadeIn" to fadeIn(spec()),
                    "slideInHorizontally" to slideInHorizontally(spec()),
                    "slideInVertically" to slideInVertically(spec()),
                    "expandIn" to expandIn(spec()),
                    "expandHorizontally" to expandHorizontally(spec()),
                    "expandVertically" to expandVertically(spec()),
                )
            val containers =
                buildMap<String, @Composable (SwingModifier) -> Unit> {
                    for (scoped in listOf(false, true)) {
                        // Scale requires a Foundation parent.
                        for ((kind, enter) in if (scoped) enters + ("scaleIn" to scaleIn(spec())) else enters) {
                            this["Visibility scoped=$scoped, $kind"] = { modifier ->
                                VisibilityCell(modifier, entering = true, scoped = scoped, enter = enter)
                            }
                        }
                    }
                }
            return containers
        }

        @JvmStatic
        fun exitContainers(): List<String> = exitContainerMap().keys.toList()

        private fun exitContainerMap(): Map<String, @Composable (SwingModifier) -> Unit> {
            val containers =
                mapOf<String, @Composable (SwingModifier) -> Unit>(
                    "fadeOut" to { modifier -> VisibilityCell(modifier, entering = false, exit = fadeOut(spec())) },
                    "slideOutHorizontally" to { modifier ->
                        VisibilityCell(modifier, entering = false, exit = slideOutHorizontally(spec()))
                    },
                    "slideOutVertically" to { modifier ->
                        VisibilityCell(modifier, entering = false, exit = slideOutVertically(spec()))
                    },
                )
            return containers
        }

        @JvmStatic
        fun replacementContainers(): List<String> = replacementContainerMap().keys.toList()

        private fun replacementContainerMap(): Map<String, @Composable (SwingModifier) -> Unit> {
            val containers =
                buildMap<String, @Composable (SwingModifier) -> Unit> {
                    this["Content at rest"] = { modifier -> AnimatedContent(true, modifier) { if (it) Content() } }
                    for ((kind, transform) in mapOf(
                        "fade" to (fadeIn(spec()) togetherWith fadeOut(spec())),
                        "expand and shrink" to (expandIn(spec()) togetherWith shrinkOut(spec())),
                    )) {
                        this["Content after $kind"] = { modifier -> ReplacementCell(modifier, transform) }
                    }
                    for (growing in listOf(false, true)) {
                        this["animateContentSize growing=$growing"] = { modifier ->
                            Box(modifier) {
                                if (growing) {
                                    val grown = rememberGrown()
                                    Column(SwingModifier.animateContentSize(spec())) {
                                        Content()
                                        if (grown) Label("Added")
                                    }
                                } else {
                                    Box(SwingModifier.animateContentSize(spec())) { Content() }
                                }
                            }
                        }
                    }
                }
            return containers
        }

        @JvmStatic
        fun delayedEnters(): List<Arguments> {
            val enters =
                mapOf(
                    "expandIn" to expandIn(delayedSpec()),
                    "expandVertically" to expandVertically(delayedSpec()),
                    "expandHorizontally" to expandHorizontally(delayedSpec()),
                    "fadeIn" to fadeIn(delayedSpec()),
                )
            return enters.map { (kind, enter) -> Arguments.of(kind, enter) }
        }

        @JvmStatic
        fun zeroCellEnters(): List<Arguments> {
            val enters =
                mapOf(
                    "expandIn" to expandIn(delayedSpec()),
                    "expandVertically" to expandVertically(delayedSpec()),
                )
            return enters.map { (kind, enter) -> Arguments.of(kind, enter) }
        }

        @JvmStatic
        fun narrowedContainers(): List<Arguments> =
            listOf(
                Arguments.of("Visibility entering=true", Dimension(40, 38), Dimension(40, 160)),
                Arguments.of("Content entering=true", Dimension(40, 20), Dimension(40, 20)),
                Arguments.of("Visibility entering=false", Dimension(40, 20), Dimension(40, 20)),
                Arguments.of("Content entering=false", Dimension(40, 20), Dimension(40, 20)),
            )

        private fun narrowedContainerMap(): Map<String, @Composable (SwingModifier) -> Unit> {
            val transform = expandIn(spec()) togetherWith shrinkOut(spec())
            val visibility: (Boolean) -> @Composable (SwingModifier) -> Unit = { entering ->
                { modifier ->
                    VisibilityCell(
                        modifier,
                        entering = entering,
                        enter = if (entering) expandIn(spec()) else EnterTransition.None,
                        exit = if (entering) ExitTransition.None else shrinkOut(spec()),
                    ) { TallContent() }
                }
            }
            val replacement: (Boolean) -> @Composable (SwingModifier) -> Unit = { entering ->
                { modifier -> ReplacementCell(modifier, transform, entering) { TallContent() } }
            }
            return mapOf(
                "Visibility entering=true" to visibility(true),
                "Content entering=true" to replacement(true),
                "Visibility entering=false" to visibility(false),
                "Content entering=false" to replacement(false),
            )
        }
    }
}

@Composable
private fun VisibilityCell(
    modifier: SwingModifier,
    entering: Boolean,
    scoped: Boolean = false,
    enter: EnterTransition = EnterTransition.None,
    exit: ExitTransition = ExitTransition.None,
    content: @Composable ConstrainedScope.() -> Unit = { Content() },
) {
    val state = remember { MutableTransitionState(!entering).apply { targetState = entering } }
    if (scoped) {
        Box(modifier) { AnimatedVisibility(state, enter = enter, exit = exit, content = content) }
    } else {
        AnimatedVisibility(state, modifier, enter = enter, exit = exit, content = content)
    }
}

@Composable
private fun ReplacementCell(
    modifier: SwingModifier,
    transform: ContentTransform,
    entering: Boolean = true,
    content: @Composable ConstrainedScope.() -> Unit = { Content() },
) {
    AnimatedContent(rememberGrown(), modifier, transitionSpec = { transform }) {
        if (it == entering) content() else Label("Other content")
    }
}

private fun <T> spec() = tween<T>(TRANSITION_MILLIS)

private fun <T> delayedSpec() = tween<T>(TRANSITION_MILLIS, delayMillis = TRANSITION_MILLIS)

/** A label with no minimum size, wider than the cell, at a 16:9 ratio. */
@Composable
private fun ConstrainedScope.Content(onSize: (Dimension) -> Unit = {}) {
    Label(
        "",
        modifier =
            SwingModifier
                .testTag(CONTENT)
                .onSizeChanged(onSize)
                .aspectRatio(16f / 9f),
        style = { preferredSize(2 * WIDTH, WIDTH) },
    )
}

/** The size of a cell narrowed below the animated width the container returns, at [TallContent]'s preferred height. */
private val InNarrowedCell = Dimension(WIDTH / 8, WIDTH / 2)

/** The size the cell's width and [TallContent]'s minimum height give the container and the content. */
private val FittingInNarrowedCell = Dimension(InNarrowedCell.width, InNarrowedCell.height / 8)

/** A label filling the width, whose minimum height is far below its preferred height. */
@Composable
private fun ConstrainedScope.TallContent(onSize: (Dimension) -> Unit = {}) {
    Label(
        "",
        modifier =
            SwingModifier
                .testTag(CONTENT)
                .onSizeChanged(onSize)
                .fillMaxWidth(),
        style = {
            preferredSize(WIDTH / 4, InNarrowedCell.height)
            minimumSize(0, InNarrowedCell.height / 8)
        },
    )
}

/** Whether the composition has grown: false when it is composed, true once an effect has run. */
@Composable
private fun rememberGrown(): Boolean {
    var grown by remember { mutableStateOf(false) }
    SideEffect(Unit) { grown = true }
    return grown
}
