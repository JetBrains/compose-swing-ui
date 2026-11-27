// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.BorderPanelScope
import org.jetbrains.compose.swing.components.layout.GridBagPanelScope
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.components.layout.SplitPane
import org.jetbrains.compose.swing.components.layout.SplitPaneScope
import org.jetbrains.compose.swing.components.selection.ListBox
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.layout.layoutConstraint
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.onDescendants
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.withRecordedRepaints
import java.awt.Component
import java.awt.GridBagConstraints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.BoxLayout
import javax.swing.JComponent
import kotlin.test.assertEquals
import kotlin.time.Duration

/** Placement supplied by the fixture to the composable it hosts. */
abstract class HostedScope {
    /** Adds the placement to the hosted composable's own chain. */
    abstract fun SwingModifier.placed(): SwingModifier

    internal object NoPlacement : HostedScope() {
        override fun SwingModifier.placed(): SwingModifier = this
    }

    internal data class BorderPlacement(
        private val parent: BorderPanelScope,
        private val region: BorderRegion,
        private val tag: String? = null,
    ) : HostedScope() {
        enum class BorderRegion { North, East, West }

        override fun SwingModifier.placed(): SwingModifier =
            with(parent) {
                when (region) {
                    BorderRegion.North -> north()
                    BorderRegion.East -> east()
                    BorderRegion.West -> west()
                }
            }.let { if (tag == null) it else it.testTag(tag) }
    }

    internal data class RawBorder(
        private val region: String,
    ) : HostedScope() {
        override fun SwingModifier.placed(): SwingModifier = layoutConstraint(region)
    }

    internal data class GridBagPlacement(
        private val parent: GridBagPanelScope,
        private val weighty: Double = 0.0,
    ) : HostedScope() {
        override fun SwingModifier.placed(): SwingModifier =
            with(parent) {
                item(weightx = 1.0, weighty = this@GridBagPlacement.weighty, fill = GridBagConstraints.HORIZONTAL)
            }
    }

    internal data class SplitPanePlacement(
        private val parent: SplitPaneScope,
    ) : HostedScope() {
        override fun SwingModifier.placed(): SwingModifier = with(parent) { first() }
    }

    internal class StockLeafPlacement(
        private val parent: ConstrainedScope,
        private val placement: LeafPlacement,
    ) : HostedScope() {
        override fun SwingModifier.placed(): SwingModifier =
            with(parent) {
                when (placement) {
                    LeafPlacement.Preferred -> this@placed
                    LeafPlacement.FillWidth -> fillMaxWidth()
                    LeafPlacement.Weight -> with(parent as RowScope) { weight(1f) }
                    LeafPlacement.WidthIn -> widthIn(max = 200)
                    LeafPlacement.RequiredWidthIn -> requiredWidthIn(min = 200, max = 400)
                    LeafPlacement.Padding -> padding(all = 8).fillMaxWidth()
                    LeafPlacement.FilledAspectRatio -> fillMaxWidth().aspectRatio(2f)
                    LeafPlacement.AspectRatio -> aspectRatio(2f)
                }
            }.testTag("leaf")
    }
}

/** Sizing cases for a stock leaf within a Foundation container. */
enum class LeafPlacement {
    /** Uses the leaf's preferred size. */
    Preferred,

    /** Fills the available width. */
    FillWidth,

    /** Takes one share of a row's remaining width. */
    Weight,

    /** Caps the leaf's width at 200 pixels. */
    WidthIn,

    /** Requires a width between 200 and 400 pixels. */
    RequiredWidthIn,

    /** Fills the width inside eight pixels of padding on each edge. */
    Padding,

    /** Fills the available width at a 2:1 aspect ratio. */
    FilledAspectRatio,

    /** Sizes the leaf at a 2:1 aspect ratio. */
    AspectRatio,
}

/** A stock component a fixture holds in a container. */
typealias StockLeaf = @Composable HostedScope.() -> Unit

/** The placement of a container under its stock parent and the leaf it hosts. */
class ContainerScope internal constructor(
    private val placement: HostedScope,
    private val leaf: StockLeaf,
) {
    /** Places the container and tags it for the fixture's size and validation checks. */
    fun SwingModifier.placed(): SwingModifier =
        this then with(placement) { SwingModifier.placed().testTag("container") }

    /** Composes the stock leaf with the sizing required by the scenario. */
    @Composable
    context(parent: ConstrainedScope)
    fun Leaf(placement: LeafPlacement = LeafPlacement.Preferred) {
        remember(parent, placement) { HostedScope.StockLeafPlacement(parent, placement) }.leaf()
    }
}

/** A Foundation container, placed under the chain its [ContainerScope] gives, holding the stock leaf it offers. */
typealias ContainerContent = @Composable ContainerScope.() -> Unit

internal const val NARROWING_STEP = 60

/** The slots whose parent takes its width from the width its child prefers. */
private val PreferredWidthSlots: Map<String, Slot> =
    widthTakingSlots(listOf(400)) +
        mapOf<String, Slot>(
            "BorderLayout EAST" to preferenceBorderSlot(HostedScope.BorderPlacement.BorderRegion.East),
            "BorderLayout WEST" to preferenceBorderSlot(HostedScope.BorderPlacement.BorderRegion.West),
            "BoxLayout X_AXIS" to boxLayoutSlot(BoxLayout.X_AXIS),
            "JSplitPane first side" to { width, subject ->
                SplitPane(style = { preferredSize(width, SLOT_HEIGHT) }) {
                    HostedScope.SplitPanePlacement(this).subject()
                    Label("Second", modifier = SwingModifier.second())
                }
            },
        )

private fun preferenceBorderSlot(region: HostedScope.BorderPlacement.BorderRegion): Slot =
    { width, subject ->
        Panel(PanelLayout.Border(), style = { preferredSize(width, SLOT_HEIGHT) }) {
            HostedScope.BorderPlacement(this, region).subject()
        }
    }

/** The slots of Swing layout managers whose parent reads a container's size, and lays it out at the size it grants. */
val PreferenceSlots: Map<String, Slot> = WidthSettingSlots + PreferredWidthSlots

/** The name of the [DefaultLeaves] leaf holding a [ResizeCountingTextArea] in a `JPanel`. */
const val WRAPPING_TEXT_AREA_PANEL: String = "JPanel holding a wrapping JTextArea"

/**
 * The stock components a layout resizes with the width it grants: those whose height follows their width, and
 * containers that lay their children out again at a new width, as a scroll pane revalidates when its view is resized.
 */
val DefaultLeaves: Map<String, StockLeaf> =
    mapOf<String, StockLeaf>(
        "JScrollPane holding a JList" to {
            ScrollPane(modifier = SwingModifier.placed()) {
                Viewport {
                    ListBox(items = listOf("One", "Two", "Three"))
                }
            }
        },
        WRAPPING_TEXT_AREA_PANEL to {
            Panel(PanelLayout.Border(), SwingModifier.placed()) {
                SwingNode(factory = { ResizeCountingTextArea() }, modifier = SwingModifier.center())
            }
        },
    ) +
        WrappingTexts.mapValues { (_, text) ->
            val leaf: StockLeaf = { text(SwingModifier.placed()) }
            leaf
        }

/**
 * Exercises every compatible container under each of [slots], named as in [PreferenceSlots], with the leaves given for
 * that slot. A name that is not one of [PreferenceSlots] fails. Narrows the slot twice and asserts
 * that a preference read at a width the layout does not grant lays nothing out there, so one validation settles:
 * - the composition becomes idle, and a paint requests no validation within a few of them;
 * - no component is left invalid, and none requests a validation once idle;
 * - a component the stock child holds is resized at most once by the validation a narrower slot starts, and by none
 *   that revalidates the unchanged tree;
 * - [sizeProblems], given the container and stock child, names nothing wrong once each narrowing has settled.
 *
 * A wrapping text area in the stock child may be resized once more, at the width it was given, for the height it takes
 * there. With a [transitionTime] each narrowing is checked that far into the animation; without one, after it finishes.
 *
 * [widthFromLeafHeight] are containers whose preferred width depends on a leaf's height at an unbounded width, as a
 * `Column` does for an aspect-ratio leaf. Under these slots, a stock leaf reports at the width it holds, so each width
 * change can change the result and keep the container from settling. The test's `Constrainable` returns a size for
 * that query independently of its held bounds.
 */
fun assertPreferencesSettle(
    containers: Map<String, ContainerContent>,
    slots: Map<String, Map<String, StockLeaf>> = PreferenceSlots.mapValues { DefaultLeaves },
    transitionTime: Duration? = null,
    sizeProblems: (container: JComponent, leaf: JComponent) -> List<String> = { _, _ -> emptyList() },
    widthFromLeafHeight: Map<String, ContainerContent> = emptyMap(),
) {
    require(transitionTime == null || transitionTime > Duration.ZERO) {
        "transitionTime must be positive, or null to run the animation to the end: $transitionTime"
    }
    val unknownSlots = slots.keys - PreferenceSlots.keys
    require(unknownSlots.isEmpty()) { "$unknownSlots are not among the PreferenceSlots ${PreferenceSlots.keys}" }
    val unsettled = mutableListOf<String>()
    for ((slotName, slotLeaves) in slots) {
        for ((containerName, containerContent) in containers + widthFromLeafHeight) {
            val needsConstrainable = containerName in widthFromLeafHeight && slotName in PreferredWidthSlots
            if (needsConstrainable) {
                unsettled +=
                    unsettledAfterNarrowing(
                        slotName,
                        containerContent,
                        leaf = {
                            SwingNode(
                                factory = {
                                    object : JComponent(), Constrainable {
                                        override var constrainedWidth: Int = 0
                                            private set

                                        override var constrainedHeight: Int = 0
                                            private set

                                        override fun measure(constraints: Constraints) {
                                            constrainedWidth =
                                                constraints.constrainWidth(maxIntrinsicWidth(Constraints.Infinity))
                                            constrainedHeight =
                                                constraints.constrainHeight(maxIntrinsicHeight(constrainedWidth))
                                        }

                                        override fun minIntrinsicWidth(height: Int): Int = 80

                                        override fun maxIntrinsicWidth(height: Int): Int = 320

                                        override fun minIntrinsicHeight(width: Int): Int = maxIntrinsicHeight(width)

                                        // Intrinsic heights vary with width without changing this component's bounds.
                                        override fun maxIntrinsicHeight(width: Int): Int {
                                            val lineHeight = 20
                                            if (width == Constraints.Infinity) return lineHeight
                                            val laidOutAt = maxOf(width, minIntrinsicWidth(Constraints.Infinity))
                                            val naturalWidth = maxIntrinsicWidth(Constraints.Infinity)
                                            val remainder = if (naturalWidth % laidOutAt == 0) 0 else 1
                                            return lineHeight * (naturalWidth / laidOutAt + remainder)
                                        }
                                    }
                                },
                                modifier = SwingModifier.placed(),
                            )
                        },
                        transitionTime,
                        sizeProblems,
                    ).map { "$slotName, $containerName, width-dependent Constrainable: $it" }
            }
            val selectedLeaves =
                if (needsConstrainable) {
                    slotLeaves - WRAPPING_TEXT_AREA_PANEL - WrappingTexts.keys
                } else {
                    slotLeaves
                }
            for ((leafName, leaf) in selectedLeaves) {
                unsettled +=
                    unsettledAfterNarrowing(
                        slotName,
                        containerContent,
                        leaf,
                        transitionTime,
                        sizeProblems,
                    ).map { "$slotName, $containerName, $leafName: $it" }
            }
        }
    }
    assertEquals(emptyList(), unsettled, "the preference reads that leave the layout unsettled")
}

private fun unsettledAfterNarrowing(
    slotName: String,
    containerContent: ContainerContent,
    leaf: StockLeaf,
    transitionTime: Duration?,
    sizeProblems: (container: JComponent, leaf: JComponent) -> List<String>,
): List<String> {
    val problems = mutableListOf<String>()
    val slot = PreferenceSlots.getValue(slotName)
    runComposeSwingTest {
        var width by mutableIntStateOf(320)
        runCatching {
            mainClock.autoAdvance = transitionTime == null
            setContent {
                slot(width) {
                    remember(this, leaf) { ContainerScope(this, leaf) }.containerContent()
                }
            }
            if (transitionTime != null) {
                mainClock.advanceTimeBy(transitionTime)
                awaitIdle()
            }
            val container = onNodeWithTag("container").fetch<JComponent>()
            val leafComponent = onNodeWithTag("leaf").fetch<JComponent>()
            val held = onNodeWithTag("leaf").onDescendants().fetchAll()
            val textAreas = held.filterIsInstance<ResizeCountingTextArea>()
            val resized = mutableListOf<Component>()
            val listener =
                object : ComponentAdapter() {
                    override fun componentResized(event: ComponentEvent) {
                        resized += event.component
                    }
                }
            held.forEach { it.addComponentListener(listener) }
            cyclesUntilStable(container)
            repeat(2) { _ ->
                width -= NARROWING_STEP
                resized.clear()
                textAreas.forEach { it.resetCounts() }
                // A held clock needs a frame to apply the new width, and the animation must not move with it.
                if (transitionTime != null) mainClock.advanceTimeByFrame(Duration.ZERO)
                awaitIdle()
                problems += repeatedResizes(held, resized, width)
                cyclesUntilStable(container)
                problems += sizeProblems(container, leafComponent).map { "$it at $width" }
            }
            resized.clear()
            container.revalidate()
            awaitIdle()
            problems +=
                held
                    .filter { component -> resized.any { it === component } }
                    .map { "${it.javaClass.simpleName} is resized by an unchanged tree" }
            problems += unsettledWhenIdle()
        }.exceptionOrNull()?.let {
            problems += "${it.javaClass.simpleName}: ${it.message.orEmpty().lines().first()}"
        }
    }
    return problems
}

/**
 * Names each of [held] resized more than once at [width]; a [ResizeCountingTextArea] may be resized once more at the
 * width it was given.
 */
private fun repeatedResizes(
    held: List<Component>,
    resized: List<Component>,
    width: Int,
): List<String> =
    buildList {
        held
            .filter { component -> component !is ResizeCountingTextArea && resized.count { it === component } > 1 }
            .mapTo(this) { "${it.javaClass.simpleName} is resized again at $width" }
        for (area in held.filterIsInstance<ResizeCountingTextArea>()) {
            if (area.widthChanges > 1) add("JTextArea is given another width at $width")
            if (area.resizes > 2) add("JTextArea is resized again at $width")
        }
    }

/** Names each component left invalid after an unchanged tree is validated, and each requesting validation when idle. */
private suspend fun ComposeSwingTest.unsettledWhenIdle(): List<String> =
    buildList {
        val root = onRoot()
        (listOf(root.fetch()) + root.onDescendants().fetchAll()).filterNot { it.isValid }.mapTo(this) {
            "${it.javaClass.simpleName} is invalid after an unchanged tree"
        }
        withRecordedRepaints { recorder ->
            awaitIdle()
            recorder.relayouts.mapTo(this) { "${it.javaClass.simpleName} requests a validation when idle" }
        }
    }
