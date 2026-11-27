// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.animation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import org.jetbrains.compose.swing.animation.core.MutableTransitionState
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.BorderPanelScope
import org.jetbrains.compose.swing.components.layout.GridBagPanelScope
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.foundation.layout.aspectRatio
import org.jetbrains.compose.swing.foundation.layout.cyclesUntilStable
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.onAllNodesOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import java.awt.Dimension
import java.awt.GridBagConstraints
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JViewport
import kotlin.math.roundToInt
import kotlin.test.assertEquals

/**
 * The sizes at the end of a frame: of the content, and of the container it stood in.
 *
 * @property content the size of the content.
 * @property container the size of the container.
 * @property corrections the layouts the frame's paint requested before the layout was stable.
 * @property resized whether the frame gave the container a size other than the one painted before it.
 */
internal class FrameSizes(
    val content: Dimension,
    val container: Dimension,
    val corrections: Int,
    val resized: Boolean,
)

/**
 * Asserts that no frame of [frames] had more layouts requested by its paint than its allocation allows: one where it
 * gave the container a size other than the one painted before it, none where it repeated that size.
 */
internal fun assertLayoutsSettle(frames: List<FrameSizes>) {
    assertEquals(
        emptyList(),
        frames.withIndex().filter { (_, frame) -> frame.corrections > (if (frame.resized) 1 else 0) }.map { it.index },
        "the frames whose paint requested more layouts than their allocation allows",
    )
}

/** Asserts that on each of [frames] the content held the aspect ratio within the room its container had. */
internal fun assertContentFitsContainer(frames: List<FrameSizes>) {
    assertEquals(
        frames.map { Stretch.atAspectWithin(it.container) },
        frames.map { it.content },
        "the content on each frame, for the size of its container on that frame",
    )
}

/**
 * An enter observed frame by frame until the transition ended.
 *
 * @property frames the sizes at the end of each frame from the enter.
 * @property viewportExtent the extent of the viewport the container is in on the third frame, or `null` where it is
 * in none.
 */
internal class Entering(
    val frames: List<FrameSizes>,
    val viewportExtent: Dimension?,
) {
    /** The content's size on the third frame, before an enter delayed by a transition's length has begun. */
    val whileEntering: Dimension get() = frames[2].content

    /** The content's size once the transition ended. */
    val settled: Dimension get() = frames.last().content

    /** The content's size on each frame it differed from the frame before, in order. */
    val taken: List<Dimension> =
        buildList {
            for (frame in frames) {
                if (lastOrNull() != frame.content) add(frame.content)
            }
        }
}

/** Each pair of consecutive sizes of which the second is smaller than the first on some axis. */
internal fun List<Dimension>.shrinkages(): List<Pair<Dimension, Dimension>> =
    zipWithNext().filter { (before, after) -> after.width < before.width || after.height < before.height }

internal typealias StockParent = @Composable (visibility: State<Boolean>, child: EnteringContainer) -> Unit

/** The stock parent's placement and the visibility of the container it hosts. */
internal open class EnteringScope(
    private val visibility: State<Boolean>,
) {
    val shown: Boolean get() = visibility.value

    /** Places and tags the container so the test can read its size on each frame. */
    open fun SwingModifier.placed(): SwingModifier = testTag(Stretch.CONTAINER)

    class StretchBorderPlacement(
        visibility: State<Boolean>,
        private val parent: BorderPanelScope,
        private val region: BorderRegion,
    ) : EnteringScope(visibility) {
        enum class BorderRegion { North, West }

        override fun SwingModifier.placed(): SwingModifier =
            with(parent) {
                when (region) {
                    BorderRegion.North -> north()
                    BorderRegion.West -> west()
                }
            }.testTag(Stretch.CONTAINER)
    }

    class GridBag(
        visibility: State<Boolean>,
        private val parent: GridBagPanelScope,
        private val fill: Int,
        private val weight: Double = 0.0,
    ) : EnteringScope(visibility) {
        override fun SwingModifier.placed(): SwingModifier =
            with(parent) { item(weightx = weight, weighty = weight, fill = fill) }.testTag(Stretch.CONTAINER)
    }
}

/** An animated container that enters its content once its [EnteringScope] is `shown`. */
internal typealias EnteringContainer = @Composable EnteringScope.() -> Unit

internal typealias TaggedContent = @Composable ConstrainedScope.() -> Unit

/** What the tests of an animated container directly under a stock parent share. */
internal object Stretch {
    const val RATIO = 16f / 9f
    const val NARROW = 160
    const val WIDE = 320
    const val TRANSITION_MILLIS = 320
    const val FRAME_MILLIS = 16
    const val CONTAINER = "animation"
    const val CONTENT = "content"

    /** Enough frames for an enter delayed by one transition's length to run to its end. */
    const val FRAMES_TO_SETTLE = 2 * TRANSITION_MILLIS / FRAME_MILLIS + 3

    /**
     * A stock parent, and the size content that prefers [WIDE] and holds the aspect ratio settles at in it.
     *
     * @property name what the parent is called in a test report.
     * @property parent the parent.
     * @property settled the size the content settles at in the parent.
     * @property assignsRoomFromFirstFrame whether the parent assigns its container the same room on every frame,
     * whatever the container requests.
     * @property settledContainer the size the container settles at in the parent: the content's, unless the parent
     * assigns the container an extent of its own on an axis.
     */
    class ParentCase(
        val name: String,
        val parent: StockParent,
        val settled: Dimension,
        val assignsRoomFromFirstFrame: Boolean = false,
        val settledContainer: Dimension = settled,
    ) {
        override fun toString(): String = name
    }

    /** A stock parent whose content has its width changed from [from] to [to] part-way through an enter. */
    class ResizeCase(
        val name: String,
        val parent: ParentCase,
        val from: Int,
        val to: Int,
        val settled: Dimension,
    ) {
        override fun toString(): String = name
    }

    /**
     * The frames of an enter whose content is resized part-way through.
     *
     * @property all every frame from the enter.
     * @property afterResize the frames from the resize on.
     */
    class ResizedFrames(
        val all: List<FrameSizes>,
        val afterResize: List<FrameSizes>,
    )

    /** Each grants its one child the whole of a fixed panel, whatever the child prefers. */
    val StretchingParents: List<ParentCase> =
        listOf(
            ParentCase(
                "BoxLayout Y_AXIS",
                boxParent(BoxLayout.Y_AXIS),
                Dimension(160, 90),
                assignsRoomFromFirstFrame = true,
            ),
            ParentCase("BoxLayout X_AXIS", boxParent(BoxLayout.X_AXIS), Dimension(160, 90)),
            ParentCase(
                "GridBagLayout fill BOTH",
                { visibility, child ->
                    Panel(PanelLayout.Flow()) {
                        Panel(PanelLayout.GridBag, style = { preferredSize(NARROW, WIDE) }) {
                            EnteringScope.GridBag(visibility, this, GridBagConstraints.BOTH, weight = 1.0).child()
                        }
                    }
                },
                Dimension(160, 90),
                assignsRoomFromFirstFrame = true,
            ),
        )

    private fun boxParent(axis: Int): StockParent =
        { visibility, child ->
            Panel(PanelLayout.Flow()) {
                Panel(PanelLayout.Box(axis), style = { preferredSize(NARROW, WIDE) }) {
                    EnteringScope(visibility).child()
                }
            }
        }

    val FlowLayoutParent =
        ParentCase(
            "FlowLayout",
            { visibility, child -> Panel(PanelLayout.Flow()) { EnteringScope(visibility).child() } },
            Dimension(320, 180),
        )

    private val BoxYAtPreferredSize =
        ParentCase(
            "BoxLayout Y_AXIS at its preferred size",
            { visibility, child ->
                Panel(PanelLayout.Flow()) {
                    Panel(PanelLayout.Box(BoxLayout.Y_AXIS)) { EnteringScope(visibility).child() }
                }
            },
            Dimension(320, 180),
        )

    /** Each grants its one child the preferred size of the child, with no space of its own. */
    val FollowingParents: List<ParentCase> = listOf(FlowLayoutParent, BoxYAtPreferredSize)

    /** Grants its north child the width of a fixed panel and the preferred height of the child. */
    val NorthSlot =
        ParentCase(
            "BorderLayout NORTH",
            { visibility, child ->
                Panel(PanelLayout.Flow()) {
                    Panel(PanelLayout.Border(), style = { preferredSize(NARROW, WIDE) }) {
                        EnteringScope
                            .StretchBorderPlacement(
                                visibility,
                                this,
                                EnteringScope.StretchBorderPlacement.BorderRegion.North,
                            ).child()
                    }
                }
            },
            Dimension(160, 90),
        )

    /** Grants its west child the height of a fixed panel and the preferred width of the child. */
    val WestSlot =
        ParentCase(
            "BorderLayout WEST",
            { visibility, child ->
                Panel(PanelLayout.Flow()) {
                    Panel(PanelLayout.Border(), style = { preferredSize(WIDE + NARROW, WIDE) }) {
                        EnteringScope
                            .StretchBorderPlacement(
                                visibility,
                                this,
                                EnteringScope.StretchBorderPlacement.BorderRegion.West,
                            ).child()
                    }
                }
            },
            Dimension(320, 180),
            settledContainer = Dimension(320, 320),
        )

    /** The parents of every kind, for content that settles at the size they grant it. */
    val StockParents: List<ParentCase> = StretchingParents + FollowingParents + NorthSlot

    /** Content that is resized while its enter runs, under a parent that grants the preferred size. */
    val ResizeCases: List<ResizeCase> =
        listOf(
            ResizeCase("growing under FlowLayout", FlowLayoutParent, NARROW, WIDE, Dimension(320, 180)),
            ResizeCase("shrinking under BoxLayout Y_AXIS", BoxYAtPreferredSize, WIDE, NARROW, Dimension(160, 90)),
        )

    /** Prefers [WIDE] by 20, and keeps a 16:9 aspect ratio at the width it is offered. */
    val WideContent: TaggedContent = {
        Label("", modifier = SwingModifier.testTag(CONTENT).aspectRatio(RATIO), style = { preferredSize(WIDE, 20) })
    }

    fun atAspect(width: Int): Dimension = Dimension(width, (width / RATIO).roundToInt())

    /** The size content that holds [RATIO] takes in [box]: the full width, or the full height where that is short. */
    fun atAspectWithin(box: Dimension): Dimension {
        val byWidth = atAspect(box.width)
        return if (byWidth.height <= box.height) byWidth else Dimension((box.height * RATIO).roundToInt(), box.height)
    }

    /** [observeFrameSizes] for an enter, which also records the extent of the viewport the container is in. */
    fun recordEntering(
        parent: StockParent,
        container: EnteringContainer,
    ): Entering {
        var viewportExtent: Dimension? = null
        val frames =
            observeFrameSizes(parent, container) { frame ->
                if (frame == 2) {
                    viewportExtent = onAllNodesOfType<JViewport>().fetchAll().firstOrNull()?.extentSize
                }
            }
        return Entering(frames, viewportExtent)
    }

    /**
     * The sizes of the content and its container on each frame of an enter, and on each of [frames] frames from the
     * resize, where the content is resized to [ResizeCase.to] once the enter is under way.
     */
    fun resizedFrames(
        resize: ResizeCase,
        container: (TaggedContent) -> EnteringContainer,
        frames: Int = FRAMES_TO_SETTLE,
    ): ResizedFrames {
        val width = mutableIntStateOf(resize.from)
        val entering =
            container {
                Label(
                    "",
                    modifier = SwingModifier.testTag(CONTENT).aspectRatio(RATIO),
                    style = { preferredSize(width.intValue, 20) },
                )
            }
        val framesBeforeResize = TRANSITION_MILLIS / FRAME_MILLIS / 4
        val all =
            observeFrameSizes(resize.parent.parent, entering, framesBeforeResize + frames) { frame ->
                if (frame == framesBeforeResize - 1) width.intValue = resize.to
            }
        return ResizedFrames(all, all.drop(framesBeforeResize))
    }

    /**
     * The sizes at the end of each of [frames] frames from the enter. With [settle], one more entry follows: the sizes
     * once the transition has run to its end.
     */
    internal fun observeFrameSizes(
        parent: StockParent,
        container: EnteringContainer,
        frames: Int = FRAMES_TO_SETTLE,
        settle: Boolean = false,
        afterFrame: ComposeSwingTest.(Int) -> Unit = {},
    ): List<FrameSizes> {
        val sizes = mutableListOf<FrameSizes>()
        runComposeSwingTest {
            val visibility = mutableStateOf(false)
            setContent {
                parent(visibility, container)
            }
            mainClock.autoAdvance = false
            visibility.value = true
            var paintedSize: Dimension? = null
            repeat(frames) { frame ->
                mainClock.advanceTimeByFrame()
                val animation = onNodeWithTag(CONTAINER).fetch<JComponent>()
                val allocatedSize = Dimension(animation.size)
                val corrections = cyclesUntilStable(animation)
                val resized = allocatedSize != paintedSize
                paintedSize = Dimension(animation.size)
                sizes +=
                    FrameSizes(
                        content = onNodeWithTag(CONTENT).fetch().size,
                        container = Dimension(animation.size),
                        corrections = corrections,
                        resized = resized,
                    )
                afterFrame(frame)
            }
            if (settle) {
                mainClock.autoAdvance = true
                awaitIdle()
                val animation = onNodeWithTag(CONTAINER).fetch<JComponent>()
                sizes +=
                    FrameSizes(
                        content = onNodeWithTag(CONTENT).fetch().size,
                        container = Dimension(animation.size),
                        corrections = cyclesUntilStable(animation),
                        resized = false,
                    )
            }
        }
        return sizes
    }
}

@Composable
internal fun InitiallyExiting(
    exit: ExitTransition,
    modifier: SwingModifier,
    enter: EnterTransition = EnterTransition.None,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    val state = remember { MutableTransitionState(true).apply { targetState = false } }
    AnimatedVisibility(state, modifier, enter, exit, content = content)
}
