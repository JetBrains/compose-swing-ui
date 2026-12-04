// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.modifier.layout.layoutConstraint
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.ContainerStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.maximumSize
import org.jetbrains.compose.swing.style.minimumSize
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.util.stream.Stream
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.ScrollPaneLayout
import javax.swing.ViewportLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * A popup that asks its root host its height at a width, before it is laid out at that width, is answered with the
 * height it settles on when the host holds a pane over a view that declares `tracksViewportWidth()`.
 */
class ScrollPaneHeightAtWidthTest {
    @ParameterizedTest(name = "{0}, {1}")
    @MethodSource("askedMoments")
    fun `the height asked at a width is the height the first and the second layout settle on`(
        caller: Caller,
        moment: Moment,
    ) = runComposeSwingTest(rootSize = if (moment.cold) Dimension(0, 0) else Dimension(800, 600)) {
        var page by mutableStateOf(LONG_PAGE)
        setContent { PopupScene(caller, page) }
        val popup = PopupFixture(this)
        if (!moment.cold) popup.layoutAt(WIDE_PANE)
        if (moment.changed) {
            page = LONG_PAGE.repeat(2)
            awaitIdle()
            if (!moment.cold) popup.layoutAt(WIDE_PANE)
        }
        if (moment.invalidView) popup.invalidateView()

        val asked = popup.askAt(NARROW_PANE)
        popup.layoutAt(NARROW_PANE)
        popup.pane.assertProperty(asked, "the first layout") { height }
        popup.outer.validate()
        popup.pane.assertProperty(asked, "the second layout") { height }
        caller.assertWraps(this)
    }

    @Test
    fun `a popup whose content was never laid out is asked the height its first layout settles on`() =
        runComposeSwingTest {
            setContent { PopupScene(Caller.DocumentationPopup, LONG_PAGE, blockValidation = true) }
            val popup = PopupFixture(this)
            popup.pane.assertProperty(0, "the pane's viewport was never laid out") { viewport.width }
            popup.view.assertProperty(0, "the view was never laid out") { width }

            val asked = popup.askAt(NARROW_PANE)
            (popup.outer as NeverValidatedPanel).blocksValidation = false
            popup.layoutAt(NARROW_PANE)

            popup.pane.assertProperty(asked, "the first layout") { height }
            popup.outer.validate()
            popup.pane.assertProperty(asked, "the second layout") { height }
            Caller.DocumentationPopup.assertWraps(this)
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("callers")
    fun `after the layout the host and the pane prefer the settled height and a pack keeps it`(caller: Caller) =
        runComposeSwingTest {
            setContent { PopupScene(caller, LONG_PAGE) }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)
            val asked = popup.askAt(NARROW_PANE)
            popup.layoutAt(NARROW_PANE)
            popup.pane.assertProperty(asked, "the settled height") { height }

            popup.host.invalidate()

            popup.hostNode.assertProperty(asked, "the host prefers the settled height") { preferredSize.height }
            popup.pane.assertProperty(asked, "the pane prefers the settled height") { preferredSize.height }
            caller.assertWraps(this)
        }

    @Test
    fun `a query lays out no child of the pane and fires no viewport change`() =
        runComposeSwingTest {
            setContent { PopupScene(Caller.DocumentationPopup, LONG_PAGE) }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)
            val viewportBounds = popup.pane.valueOf { viewport.bounds }
            val viewBounds = popup.view.valueOf { bounds }
            var changes = 0
            popup.pane
                .fetch()
                .viewport
                .addChangeListener { changes++ }

            popup.askAt(NARROW_PANE)

            popup.pane.assertProperty(viewportBounds) { viewport.bounds }
            popup.view.assertProperty(viewBounds) { bounds }
            assertEquals(0, changes)
        }

    @Test
    fun `a raw Swing parent reads the pane's own preferred size`() =
        runComposeSwingTest {
            setContent {
                Panel(PanelLayout.Border(), SwingModifier.testTag("raw parent")) {
                    ScrollPane(modifier = SwingModifier.testTag("pane")) {
                        Viewport {
                            CallerView(
                                Caller.DocumentationPopup,
                                LONG_PAGE,
                                SwingModifier.tracksViewportWidth(),
                            )
                        }
                    }
                }
            }

            val pane = paneNode()
            val parent = pane.fetch().parent
            parent.setSize(NARROW_PANE, 3000)
            parent.validate()
            val viewportWidth = pane.valueOf { viewport.width }
            val editor = JEditorPane("text/html", callerHtml(LONG_PAGE))
            editor.setSize(viewportWidth, Short.MAX_VALUE.toInt())
            val viewHeight = JLabel("location").preferredSize.height + editor.preferredSize.height

            pane.assertProperty(viewHeight) { preferredSize.height - insets.top - insets.bottom }
        }

    companion object {
        @JvmStatic
        fun callers(): Stream<Arguments> = Caller.popups.map { Arguments.of(Named.of(it.title, it)) }.stream()

        @JvmStatic
        fun askedMoments(): Stream<Arguments> =
            Caller.popups
                .flatMap { caller -> Moment.entries.map { Arguments.of(Named.of(caller.title, caller), it) } }
                .stream()
    }
}

/** What a pane answers when a size is declared on it or below it, which `ScrollPaneLayout` reads. */
class ScrollPaneDeclaredSizeTest {
    @Test
    fun `a pane with a viewport border asked cold answers the height it settles on`() =
        runComposeSwingTest {
            val editor = JEditorPane("text/html", "")
            val page =
                (1..1000).asSequence().map { "word ".repeat(it) }.first { words ->
                    editor.text = callerHtml(words)
                    editor.setSize(NARROW_PANE - 10, Short.MAX_VALUE.toInt())
                    val borderedHeight = editor.preferredSize.height
                    editor.setSize(NARROW_PANE, Short.MAX_VALUE.toInt())
                    borderedHeight != editor.preferredSize.height
                }
            editor.text = callerHtml(page)
            editor.setSize(NARROW_PANE - 10, Short.MAX_VALUE.toInt())
            val expectedHeight = editor.preferredSize.height

            setContent {
                PopupScene(Caller.PlainTooltip, page, blockValidation = true, paneStyle = { border(null) })
            }
            val popup = PopupFixture(this)
            popup.pane.fetch().viewportBorder = BorderFactory.createEmptyBorder(0, 5, 0, 5)
            popup.pane.assertProperty(0, "the pane was never laid out") { viewport.width }

            val asked = popup.askAt(NARROW_PANE)
            (popup.outer as NeverValidatedPanel).blocksValidation = false
            popup.layoutAt(NARROW_PANE)

            popup.pane
                .assertProperty(expectedHeight, "the height wraps at the bordered width") { height }
                .assertProperty(asked, "the first ask is the settled height") { height }
                .assertProperty(expectedHeight) { preferredSize.height }
        }

    @Test
    fun `a preferred size declared on the pane is the answer`() =
        runComposeSwingTest {
            setContent {
                PopupScene(Caller.DocumentationPopup, LONG_PAGE, paneStyle = { preferredSize(150, 90) })
            }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)

            assertEquals(90, popup.askAt(NARROW_PANE))
        }

    @Test
    fun `a minimum size declared on the pane answers the minimum height and leaves the preferred height settled`() =
        runComposeSwingTest {
            setContent {
                PopupScene(Caller.DocumentationPopup, LONG_PAGE, paneStyle = { minimumSize(50, 77) })
            }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)

            val preferred = popup.askAt(NARROW_PANE)
            popup.host.invalidate()
            val minimum = popup.host.minIntrinsicHeight(NARROW_PANE)
            popup.layoutAt(NARROW_PANE)

            assertEquals(77, minimum)
            popup.pane.assertProperty(preferred) { height }
            Caller.DocumentationPopup.assertWraps(this)
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sizesSetBelowThePane")
    fun `a size declared below the pane is honored as a raw pane honors it`(sizeSetter: SizeSetter) =
        runComposeSwingTest {
            setContent {
                PopupScene(
                    Caller.PlainTooltip,
                    LONG_PAGE,
                    viewportStyle = sizeSetter.viewportStyle,
                    viewModifier = sizeSetter.viewModifier,
                )
            }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)
            val raw = RawPopup(this, callerHtml(LONG_PAGE))
            sizeSetter.setRaw(raw.pane, raw.view)
            raw.packAt(WIDE_PANE)

            val asked = popup.askAt(NARROW_PANE)
            popup.layoutAt(NARROW_PANE)

            assertEquals(raw.pane.preferredSize.height, asked)
        }

    @Test
    fun `a viewport maximum size is ignored as a raw pane ignores it`() =
        runComposeSwingTest {
            setContent {
                PopupScene(
                    Caller.DocumentationPopup,
                    LONG_PAGE,
                    viewportStyle = { maximumSize(Dimension(NARROW_PANE, MAXIMUM_HEIGHT)) },
                )
            }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)

            val asked = popup.askAt(NARROW_PANE)
            popup.layoutAt(NARROW_PANE)

            popup.pane.assertProperty(asked) { height }
        }

    @Test
    fun `a pane subclass answers its own preferred size`() =
        runComposeSwingTest {
            setContent { PopupScene(Caller.DocumentationPopup, LONG_PAGE, tallerPane = true) }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)

            val asked = popup.askAt(NARROW_PANE)
            popup.layoutAt(NARROW_PANE)

            popup.pane.assertProperty(asked) { preferredSize.height }.assertProperty(asked) { height }
            Caller.DocumentationPopup.assertWraps(this)
        }

    companion object {
        @JvmStatic
        fun sizesSetBelowThePane(): Stream<Arguments> =
            SizeSetter.entries.map { Arguments.of(Named.of(it.title, it)) }.stream()
    }
}

/** What a popup, a tooltip and a container of the pane settle on in one validation, as a raw pane settles on it. */
class ScrollPaneSettleTest {
    @Test
    fun `under a height cap the query answers the cap and the layout shows the bar in one validation`() =
        runComposeSwingTest {
            setContent { PopupScene(Caller.DocumentationPopup, LONG_PAGE, cap = CAP) }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)

            val asked = popup.askAt(NARROW_PANE)
            popup.layoutAt(NARROW_PANE)

            assertEquals(CAP, asked)
            popup.pane
                .assertProperty(CAP) { height }
                .assertProperty(true, "the vertical bar shows in the first validation") { verticalScrollBar.isVisible }
                .assertViewFillsViewport()
        }

    @Test
    fun `a wrapping text area keeps its answer`() =
        runComposeSwingTest {
            setContent {
                Panel(PanelLayout.Border()) {
                    ConstrainedContentHost(modifier = SwingModifier.center().testTag("host")) {
                        Column { WrappingText.PlainTextArea(SwingModifier.fillMaxWidth()) }
                    }
                }
            }
            val host = onNodeWithTag("host").fetch<ConstrainedPanel>()
            val outer = host.parent as Container
            outer.setSize(WIDE_PANE, 3000)
            outer.validate()
            host.invalidate()

            val asked = host.maxIntrinsicHeight(NARROW_PANE)
            outer.setSize(NARROW_PANE, 3000)
            outer.validate()

            onNodeOfType<JTextArea>().assertProperty(asked) { height }
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("longPages")
    fun `an expanding tooltip asks its settled size in one pack where a raw tracking view takes two`(long: String) =
        runComposeSwingTest {
            var page by mutableStateOf(SHORT_PAGE)
            setContent { TooltipScene(page) }
            val tooltip = TooltipFixture(this)
            tooltip.pack()
            page = long
            awaitIdle()

            val first = tooltip.pack()
            val second = tooltip.pack()

            val raw = RawPopup(this, callerHtml(SHORT_PAGE), tooltip = true)
            raw.packTooltip()
            raw.packTooltip()
            raw.editor.text = callerHtml(long)
            val rawFirst = raw.packTooltip()
            val rawSecond = raw.packTooltip()

            assertEquals(second, first, "the declared view is settled after one pack")
            assertNotEquals(rawSecond, rawFirst, "a raw tracking view needs a second pack")
            assertEquals(NARROW_PANE, second.width, "the tooltip widens to the width cap in that pack")
            Caller.LineTooltip.assertWraps(this)
        }

    @Test
    fun `a packed line tooltip opens at its settled size`() =
        runComposeSwingTest {
            setContent { TooltipScene(LONG_PAGE) }
            val tooltip = TooltipFixture(this)

            val packed = tooltip.pack()
            settleWithPaint()

            tooltip.hostNode
                .assertProperty(packed) { size }
                .assertProperty(packed.height) { preferredSize.height }
            Caller.LineTooltip.assertWraps(this)
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("containers")
    fun `a tracking pane takes no more layout passes than a raw tracking pane in its stock parent`(container: String) {
        val problems = mutableListOf<String>()
        for ((slotName, slot) in PreferenceSlots) {
            val rawPasses = rawTwinPasses(slot)
            runComposeSwingTest {
                var width by mutableIntStateOf(START_WIDTH)
                runCatching {
                    setContent { slot(width, SettleContainers.getValue(container)) }
                    val subject = onNodeWithTag("container").fetch<JComponent>()
                    cyclesUntilStable(subject)
                    val layouts = LayoutPasses()
                    paneNode().fetch().apply {
                        layout = CountingScrollPaneLayout(layouts)
                        viewport.layout = CountingViewportLayout(layouts)
                    }
                    repeat(2) { step ->
                        width -= NARROWING_STEP
                        val before = layouts.count
                        awaitIdle()
                        val cycles = cyclesUntilStable(subject)
                        if (cycles != 0) problems += "$slotName: $cycles corrective validations at $width"
                        val passes = layouts.count - before
                        val allowed = rawPasses[step]
                        if (passes > allowed) problems += "$slotName: $passes pane layouts at $width, raw twin $allowed"
                        runCatching { paneNode().assertViewFillsViewport("the view does not track at $width") }
                            .exceptionOrNull()
                            ?.let { failure -> problems += "$slotName: ${failure.message}" }
                    }
                    subject.revalidate()
                    awaitIdle()
                    if (!subject.isValid) problems += "$slotName: not valid after an unchanged tree"
                }.exceptionOrNull()?.let { problems += "$slotName: ${it.message.orEmpty().lines().first()}" }
            }
        }
        assertEquals(emptyList(), problems)
    }

    /**
     * A pane whose capped layout showed the vertical bar, given content that now fits without it, answers on the
     * first pack the height it settles at, and the bar hides.
     */
    @Test
    fun `after a capped layout showed the bar, content that now fits is asked its settled height and hides the bar`() =
        runComposeSwingTest {
            var page by mutableStateOf(LONG_PAGE)
            setContent { PopupScene(Caller.DocumentationPopup, page, paneStyle = { border(null) }) }
            val popup = PopupFixture(this)
            popup.outer.setSize(NARROW_PANE, CAP)
            popup.outer.validate()
            popup.pane.assertProperty(true, "the capped layout shows the bar") {
                verticalScrollBar.isVisible && viewport.width < NARROW_PANE
            }

            page = staleBarWords()
            awaitIdle()
            val firstAsk = popup.packAt(NARROW_PANE)
            val settledAsk = popup.packAt(NARROW_PANE)

            assertEquals(settledAsk, firstAsk, "the first pack asks the settled height")
            popup.pane.assertProperty(false, "the bar hides once the content fits") { verticalScrollBar.isVisible }
        }

    companion object {
        @JvmStatic
        fun longPages(): Stream<Arguments> = Stream.of(Arguments.of(Named.of("longer page", LONG_PAGE.repeat(2))))

        @JvmStatic
        fun containers(): Stream<Arguments> = SettleContainers.keys.map { Arguments.of(Named.of(it, it)) }.stream()
    }
}

/** When the host is asked its height. */
enum class Moment(
    val cold: Boolean = false,
    val changed: Boolean = false,
    val invalidView: Boolean = false,
) {
    ValidView,
    InvalidView(invalidView = true),
    ChangedContent(changed = true),
    Cold(cold = true),
    ColdChangedContent(cold = true, changed = true),
}

/** A size declared below the pane, which `ScrollPaneLayout` reads, and the same size set on a raw pane. */
enum class SizeSetter(
    val title: String,
    val viewportStyle: SwingStyle<ContainerStyleScope> = SwingStyle,
    val viewModifier: () -> SwingModifier = { SwingModifier },
) {
    ViewportPreferredHeight("a viewport preferred height", viewportStyle = { preferredSize(NARROW_PANE, 80) }) {
        override fun setRaw(
            pane: JScrollPane,
            view: JComponent,
        ) {
            pane.viewport.preferredSize = Dimension(NARROW_PANE, 80)
        }
    },
    ViewPreferredHeight(
        "a view preferred height",
        viewModifier = { SwingModifier.styleable { preferredSize(NARROW_PANE, 120) } },
    ) {
        override fun setRaw(
            pane: JScrollPane,
            view: JComponent,
        ) {
            view.preferredSize = Dimension(NARROW_PANE, 120)
        }
    },
    ;

    abstract fun setRaw(
        pane: JScrollPane,
        view: JComponent,
    )
}

private const val MAXIMUM_HEIGHT = 60

private const val START_WIDTH = 320

/**
 * The layout passes of a raw `JScrollPane` over a tracking `JEditorPane`, placed in [slot] without a library layout,
 * for each of the two narrowings: what a stock parent that reads the pane at another width costs without the library.
 */
private fun rawTwinPasses(slot: Slot): List<Int> {
    val passes = mutableListOf<Int>()
    runComposeSwingTest {
        var width by mutableIntStateOf(START_WIDTH)
        setContent {
            slot(width) {
                SwingNode(factory = { rawTrackingPane() }, modifier = SwingModifier.placed().testTag("container"))
            }
        }
        val pane = onNodeWithTag("container").fetch<JScrollPane>()
        cyclesUntilStable(pane)
        val layouts = LayoutPasses()
        pane.layout = CountingScrollPaneLayout(layouts)
        pane.viewport.layout = CountingViewportLayout(layouts)
        repeat(2) {
            width -= NARROWING_STEP
            val before = layouts.count
            awaitIdle()
            cyclesUntilStable(pane)
            passes += layouts.count - before
        }
    }
    return passes
}

/** A raw `JScrollPane` of a tracking view holding a wrapping page. */
private fun rawTrackingPane(): JScrollPane =
    JScrollPane(RawTrackingView().apply { add(JEditorPane("text/html", callerHtml(LONG_PAGE))) })

/** The slot contents of the settle tests: a container holding the pane over a tracking view. */
private val SettleContainers: Map<String, @Composable HostedScope.() -> Unit> =
    mapOf(
        "a policy reading preferences narrower than it measures" to {
            Layout(
                content = { SettlePane() },
                modifier = SwingModifier.placed().testTag("container"),
                measurePolicy =
                    MeasurePolicy { measurables, constraints ->
                        val child = measurables.single()
                        child.maxIntrinsicHeight(constraints.maxWidth.narrower())
                        val placeable = child.measure(constraints)
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    },
            )
        },
        "Column filling the width" to {
            Column(SwingModifier.placed().testTag("container")) { SettlePane() }
        },
    )

@Composable
context(scope: ConstrainedScope)
private fun SettlePane() {
    ScrollPane(modifier = SwingModifier.fillMaxWidth().testTag("pane")) {
        Viewport { CallerView(Caller.DocumentationPopup, LONG_PAGE, SwingModifier.tracksViewportWidth()) }
    }
}

/** A raw `JScrollPane`, the pane subclass of a caller that adds to its own preferred size. */
private class TallerPane : JScrollPane() {
    override fun getPreferredSize(): Dimension = super.getPreferredSize().let { Dimension(it.width, it.height + EXTRA) }

    private companion object {
        const val EXTRA = 30
    }
}

/**
 * The words of a page that fits the cap without a vertical bar at the pane's width but not beside the bar, so a pane
 * that still holds the bar's narrower viewport asks it taller than the pane's own width does.
 */
internal fun staleBarWords(): String {
    val barWidth = JScrollPane().verticalScrollBar.preferredSize.width
    val location = JLabel("location").preferredSize.height
    val editor = JEditorPane("text/html", "")

    fun heightAt(
        words: String,
        width: Int,
    ): Int {
        editor.text = callerHtml(words)
        editor.setSize(width, Short.MAX_VALUE.toInt())
        return editor.preferredSize.height + location
    }
    return (1..MAX_WORDS)
        .map { "word ".repeat(it) }
        .first { heightAt(it, NARROW_PANE) <= CAP && heightAt(it, NARROW_PANE - barWidth) > CAP }
}

private const val MAX_WORDS = 1000

/** A panel that, while [blocksValidation] holds, lays none of what it holds out, as a popup not yet shown. */
internal class NeverValidatedPanel : JPanel(BorderLayout()) {
    var blocksValidation: Boolean = true

    override fun validateTree() {
        if (!blocksValidation) super.validateTree()
    }
}

/**
 * A host holding a pane over the view of [caller], laid out by a plain parent, or while [blockValidation] holds by a
 * [NeverValidatedPanel] that keeps it from ever being laid out until the test lets it. [tallerPane] builds the pane
 * as a [TallerPane]. [viewModifier] gives the modifier the view carries.
 */
@Composable
internal fun PopupScene(
    caller: Caller,
    page: String,
    cap: Int? = null,
    tallerPane: Boolean = false,
    blockValidation: Boolean = false,
    paneStyle: SwingStyle<ContainerStyleScope> = SwingStyle,
    viewportStyle: SwingStyle<ContainerStyleScope> = SwingStyle,
    viewModifier: () -> SwingModifier = { SwingModifier },
) {
    val spec = PopupSpec(caller, page, cap, tallerPane, paneStyle, viewportStyle, viewModifier)
    if (blockValidation) {
        BlockedPopupScene(spec)
    } else {
        PlainPopupScene(spec)
    }
}

/** The arguments a [PopupScene] passes down unchanged to its pane, its view and their styles. */
private data class PopupSpec(
    val caller: Caller,
    val page: String,
    val cap: Int?,
    val tallerPane: Boolean,
    val paneStyle: SwingStyle<ContainerStyleScope>,
    val viewportStyle: SwingStyle<ContainerStyleScope>,
    val viewModifier: () -> SwingModifier,
)

@Composable
private fun PlainPopupScene(spec: PopupSpec) {
    Panel(PanelLayout.Border()) {
        PopupHost(SwingModifier.center(), spec)
    }
}

@Composable
private fun BlockedPopupScene(spec: PopupSpec) {
    SwingNode<JPanel>(factory = { NeverValidatedPanel() }) {
        PopupHost(SwingModifier.layoutConstraint(BorderLayout.CENTER), spec)
    }
}

@Composable
private fun PopupHost(
    modifier: SwingModifier,
    spec: PopupSpec,
) {
    ConstrainedContentHost(modifier = modifier.testTag("host")) {
        Column {
            ScrollPane(
                factory = if (spec.tallerPane) ({ TallerPane() }) else ({ JScrollPane() }),
                modifier =
                    SwingModifier
                        .fillMaxWidth()
                        .then(if (spec.cap == null) SwingModifier else SwingModifier.heightIn(max = spec.cap))
                        .testTag("pane"),
                style = spec.paneStyle,
                horizontalScrollbar =
                    if (spec.caller == Caller.DocumentationPopup) {
                        JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
                    } else {
                        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
                    },
            ) {
                Viewport(style = spec.viewportStyle) {
                    CallerView(spec.caller, spec.page, SwingModifier.tracksViewportWidth().then(spec.viewModifier()))
                }
            }
        }
    }
}

/** The line tooltip, packed to the width of its content within 200. */
@Composable
private fun TooltipScene(page: String) {
    Panel(PanelLayout.Border()) {
        ConstrainedContentHost(modifier = SwingModifier.north().testTag("host")) {
            Column(SwingModifier.width(IntrinsicSize.Max)) {
                ScrollPane(
                    modifier =
                        SwingModifier
                            .weight(
                                1f,
                                fill = false,
                            ).fillMaxWidth()
                            .widthIn(max = NARROW_PANE)
                            .testTag("pane"),
                    horizontalScrollbar = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
                ) {
                    Viewport { CallerView(Caller.LineTooltip, page, SwingModifier.tracksViewportWidth()) }
                }
            }
        }
    }
}

/**
 * The components of a [PopupScene], and the validations a popup runs on them. [host] and [outer] are fetched only for
 * the calls a popup makes on them; what a test reads goes through [hostNode], [pane] and [view].
 */
internal class PopupFixture(
    test: ComposeSwingTest,
) {
    val host = test.onNodeWithTag("host").fetch<ConstrainedPanel>()
    val outer = host.parent as Container
    val hostNode: SwingNodeInteraction<ConstrainedPanel> = test.onNodeWithTag("host").assertIsOfType()
    val pane: SwingNodeInteraction<JScrollPane> = test.paneNode()
    val view: SwingNodeInteraction<ConstrainedPanel> = test.onNodeWithTag("view").assertIsOfType()

    fun invalidateView() = view.fetch().invalidate()

    fun layoutAt(width: Int) {
        outer.setSize(width, 3000)
        outer.validate()
    }

    /** The height the host answers at [width], as a popup asks it after the host is invalidated. */
    fun askAt(width: Int): Int {
        host.invalidate()
        return host.maxIntrinsicHeight(width)
    }

    /** One pack: the height asked at [width], then the host laid out at that size. Returns the height. */
    fun packAt(width: Int): Int {
        val asked = askAt(width)
        outer.setSize(width, asked)
        outer.validate()
        return asked
    }
}

/**
 * The value [read] gives on this node now, taken through the property assertion, for a later assertion that nothing
 * changed it. Only for a value no other source gives, such as a bounds the layout settled.
 */
internal fun <T : Component, V> SwingNodeInteraction<T>.valueOf(read: T.() -> V): V {
    var value: V? = null
    assertProperty(true) {
        value = read()
        true
    }
    // assertProperty ran the block above, so value holds what read gave, a V even where V is nullable.
    @Suppress("UNCHECKED_CAST")
    return value as V
}

/** The tooltip of a [TooltipScene] and its pack. */
private class TooltipFixture(
    test: ComposeSwingTest,
) {
    val host = test.onNodeWithTag("host").fetch<ConstrainedPanel>()
    val hostNode: SwingNodeInteraction<ConstrainedPanel> = test.onNodeWithTag("host").assertIsOfType()
    private val outer = host.parent as Container

    /** Packs the host to its preferred size and returns the size it settles at. */
    fun pack(): Dimension {
        host.invalidate()
        val preferred = host.preferredSize
        outer.setSize(preferred.width, 3000)
        outer.validate()
        return hostNode.valueOf { size }
    }
}

/** A raw `JScrollPane` over a tracking `JPanel` of an editor and a label, in a plain parent. */
internal class RawPopup(
    test: ComposeSwingTest,
    markup: String,
    tooltip: Boolean = false,
) {
    val editor = JEditorPane("text/html", markup)
    val view =
        RawTrackingView().apply {
            add(editor, BorderLayout.CENTER)
            if (tooltip) add(JLabel("!"), BorderLayout.WEST) else add(JLabel("location"), BorderLayout.SOUTH)
        }
    val pane = JScrollPane(view, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER)
    val root = JPanel(BorderLayout()).apply { add(pane, BorderLayout.CENTER) }

    init {
        test.root.add(root)
    }

    /** One pack at [width]: the height the parent asks for, then the parent laid out at it. Returns the height. */
    fun packAt(width: Int): Int {
        root.invalidate()
        val asked = root.preferredSize.height
        root.setSize(width, asked)
        root.validate()
        return asked
    }

    /** One pack of a tooltip held to 200 wide. Returns the size it is laid out at. */
    fun packTooltip(): Dimension {
        root.invalidate()
        val asked = root.preferredSize
        root.setSize(minOf(asked.width, NARROW_PANE), asked.height)
        root.validate()
        return root.size
    }
}

/** The layout passes of a pane and its viewport. */
private class LayoutPasses {
    var count: Int = 0
}

private class CountingScrollPaneLayout(
    private val passes: LayoutPasses,
) : ScrollPaneLayout() {
    override fun layoutContainer(parent: Container) {
        passes.count++
        super.layoutContainer(parent)
    }
}

private class CountingViewportLayout(
    private val passes: LayoutPasses,
) : ViewportLayout() {
    override fun layoutContainer(parent: Container) {
        passes.count++
        super.layoutContainer(parent)
    }
}
