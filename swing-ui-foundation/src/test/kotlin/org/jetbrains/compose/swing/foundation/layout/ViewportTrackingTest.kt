// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.components.text.EditorPane
import org.jetbrains.compose.swing.foundation.Canvas
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.setContent
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.ComposeSwingTest
import org.jetbrains.compose.swing.test.interaction.SwingNodeInteraction
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.BorderLayout
import java.awt.Container
import java.awt.Dimension
import java.awt.Rectangle
import java.util.stream.Stream
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JViewport
import javax.swing.Scrollable
import javax.swing.SwingConstants
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** How a Foundation view that declares `tracksViewportWidth()` is laid out by the viewport it is the view of. */
class ViewportTrackingTest {
    @ParameterizedTest(name = "{0} under {1}")
    @MethodSource("wrappingCases")
    fun `a declared view wraps at the viewport's width with no horizontal bar`(
        caller: Caller,
        policy: HorizontalPolicy,
    ) = runComposeSwingTest {
        setContent { TrackingPane(caller, policy.value, SwingModifier.tracksViewportWidth()) }

        paneNode().assertViewFillsViewport().assertProperty(false) { horizontalScrollBar.isVisible }
        caller.assertWraps(this)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("callers")
    fun `a declared view tracks the viewport under an always horizontal policy and the bar shows`(caller: Caller) =
        runComposeSwingTest {
            setContent {
                TrackingPane(caller, JScrollPane.HORIZONTAL_SCROLLBAR_ALWAYS, SwingModifier.tracksViewportWidth())
            }

            paneNode().assertViewFillsViewport().assertProperty(true) { horizontalScrollBar.isVisible }
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("callers")
    fun `an undeclared view is laid out at its preferred width, or at its viewport's where that is wider`(
        caller: Caller,
    ) = runComposeSwingTest {
        setContent { TrackingPane(caller, JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED, SwingModifier) }

        paneNode()
            .assertProperty(true) {
                viewport.view.width == maxOf(viewport.view.preferredSize.width, viewport.extentSize.width)
            }.assertProperty(true) {
                (viewport.view.width > viewport.extentSize.width) == horizontalScrollBar.isVisible
            }
    }

    @Test
    fun `a column header view tracks its viewport width and wraps its content`() =
        runComposeSwingTest {
            setContent {
                ScrollPane(
                    modifier = SwingModifier.testTag("pane"),
                    style = { preferredSize(PANE_WIDTH, PANE_HEIGHT) },
                ) { Viewport { Label("body") } }
            }
            val pane = paneNode().fetch()
            val header = JViewport()
            pane.columnHeader = header
            val content =
                header.setContent {
                    Column(SwingModifier.tracksViewportWidth()) {
                        Html(LONG_PAGE, SwingModifier.testTag("editor"))
                    }
                }
            try {
                awaitIdle()
                paneNode().assertProperty(true, "the header view fills its viewport") {
                    columnHeader.width > 0 && columnHeader.view.width == columnHeader.width
                }
                Caller.PlainTooltip.assertWraps(this)
            } finally {
                content.dispose()
            }
        }

    @Test
    fun `a row header view asks its height at the row header viewport's width`() =
        runComposeSwingTest {
            setContent {
                ScrollPane(
                    modifier = SwingModifier.testTag("pane"),
                    style = { preferredSize(WIDE_PANE, PANE_HEIGHT) },
                ) { Viewport { Label("body") } }
            }
            val pane = paneNode().fetch()
            val header = JViewport()
            pane.rowHeader = header
            val content =
                header.setContent {
                    Column(SwingModifier.tracksViewportWidth()) {
                        Html(LONG_PAGE, SwingModifier.width(ROW_HEADER_WIDTH).testTag("editor"))
                    }
                }
            try {
                awaitIdle()
                val headerWidth = header.width
                assertTrue(headerWidth > 0, "the row header viewport has a width")
                assertNotEquals(headerWidth, pane.getViewportBorderBounds().width, "the main viewport is narrower")
                val reference = JEditorPane("text/html", callerHtml(LONG_PAGE))
                reference.setSize(headerWidth, Int.MAX_VALUE)
                assertEquals(
                    reference.preferredSize.height,
                    header.view.preferredSize.height,
                    "the header view asks its height at the row header viewport's width",
                )
            } finally {
                content.dispose()
            }
        }

    @Test
    fun `a declared view is sized as a raw tracking Scrollable is`() =
        runComposeSwingTest {
            setContent {
                Row {
                    TrackingPane(
                        Caller.PlainTooltip,
                        JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED,
                        SwingModifier.tracksViewportWidth(),
                    )
                    SwingNode(
                        factory = { rawTrackingPane() },
                        modifier = SwingModifier.styleable { preferredSize(PANE_WIDTH, PANE_HEIGHT) }.testTag("raw"),
                    )
                }
            }

            val raw = paneNode("raw").fetch()
            paneNode()
                .assertProperty(raw.viewport.view.width, "the view is as wide as the raw one") { viewport.view.width }
                .assertProperty(raw.viewport.extentSize.width, "the extents agree") { viewport.extentSize.width }
                .assertProperty(raw.horizontalScrollBar.isVisible) { horizontalScrollBar.isVisible }
        }

    @Test
    fun `narrowing the pane rewraps the view in one validation where a raw tracking view takes two`() =
        runComposeSwingTest {
            setContent { PopupScene(Caller.DocumentationPopup, LONG_PAGE) }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)
            val asked = popup.askAt(NARROW_PANE)
            popup.layoutAt(NARROW_PANE)
            popup.pane.assertProperty(asked, "the declared view is settled after the first validation") { height }
            popup.outer.validate()
            popup.pane.assertProperty(asked, "and stays settled") { height }

            val raw = RawPopup(this, callerHtml(LONG_PAGE))
            raw.packAt(WIDE_PANE)
            raw.packAt(WIDE_PANE)
            val rawFirst = raw.packAt(NARROW_PANE)
            val rawSecond = raw.packAt(NARROW_PANE)

            Caller.DocumentationPopup.assertWraps(this)
            assertNotEquals(rawSecond, rawFirst, "a raw tracking view is not settled after its first validation")
        }

    @Test
    fun `under a height cap the bar shows and the view is laid out at the narrower width in one validation`() =
        runComposeSwingTest {
            setContent { PopupScene(Caller.DocumentationPopup, LONG_PAGE, cap = CAP) }
            val popup = PopupFixture(this)
            popup.layoutAt(WIDE_PANE)

            popup.layoutAt(NARROW_PANE)

            repeat(2) {
                popup.pane
                    .assertProperty(CAP, "the cap bounds the pane") { height }
                    .assertProperty(true, "the vertical bar shows") { verticalScrollBar.isVisible }
                    .assertViewFillsViewport()
                    .assertProperty(true, "the view leaves room for the bar") { viewport.view.width < width }
                popup.outer.validate()
            }
        }

    @Test
    fun `withdrawing the declaration gives back the preferred width and the stretch of a wider viewport`() =
        runComposeSwingTest {
            var tracks by mutableStateOf(true)
            var short by mutableStateOf(false)
            setContent {
                TrackingPane(
                    if (short) Caller.ShortLabel else Caller.WideLabel,
                    JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED,
                    if (tracks) SwingModifier.tracksViewportWidth() else SwingModifier,
                )
            }
            val pane = paneNode()
            pane.assertViewFillsViewport()

            tracks = false
            awaitIdle()
            pane
                .assertProperty(true, "back at the preferred width") {
                    viewport.view.width == viewport.view.preferredSize.width
                }.assertProperty(true, "wider than the viewport") { viewport.view.width > viewport.extentSize.width }

            short = true
            awaitIdle()
            pane
                .assertViewFillsViewport("a wider viewport stretches it")
                .assertProperty(true) { viewport.extentSize.width > viewport.view.preferredSize.width }
        }

    @Test
    fun `declaring on a view whose pane is laid out tracks the viewport on the next validation`() =
        runComposeSwingTest {
            var tracks by mutableStateOf(false)
            setContent {
                TrackingPane(
                    Caller.WideLabel,
                    JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED,
                    if (tracks) SwingModifier.tracksViewportWidth() else SwingModifier,
                )
            }
            val pane = paneNode()
            pane.assertProperty(true, "undeclared, wider than the extent") {
                viewport.view.width > viewport.extentSize.width
            }

            tracks = true
            awaitIdle()

            pane.assertViewFillsViewport().assertProperty(false, "the bar is gone") { horizontalScrollBar.isVisible }
        }

    @Test
    fun `gallery cards are laid out at the viewport's width with no horizontal bar`() =
        runComposeSwingTest {
            setContent {
                TrackingPane(
                    Caller.GalleryCards,
                    JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
                    SwingModifier.tracksViewportWidth(),
                )
            }

            paneNode()
                .assertProperty(true) {
                    val cards = (viewport.view as Container).components
                    cards.size == CARDS && cards.all { it.width == viewport.extentSize.width }
                }.assertProperty(false) { horizontalScrollBar.isVisible }
        }

    @Test
    fun `undeclared gallery cards are laid out at the widest card's width`() =
        runComposeSwingTest {
            setContent {
                TrackingPane(Caller.GalleryCards, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER, SwingModifier)
            }

            paneNode().assertProperty(List(CARDS) { WIDE_CARD }) {
                (viewport.view as Container).components.map { it.width }
            }
        }

    companion object {
        @JvmStatic
        fun callers(): Stream<Arguments> = Caller.wrapping.map { Arguments.of(Named.of(it.title, it)) }.stream()

        @JvmStatic
        fun wrappingCases(): Stream<Arguments> =
            Caller.wrapping
                .flatMap { caller ->
                    HorizontalPolicy.entries.filter { it.wraps }.map {
                        Arguments.of(
                            Named.of(caller.title, caller),
                            it,
                        )
                    }
                }.stream()
    }
}

/** Where a declaration of `tracksViewportWidth()` is accepted and refused, and what it does on a `Canvas`. */
class ViewportTrackingDeclarationTest {
    @Test
    fun `the declaration on a stock label is refused with the component named`() =
        runComposeSwingTest {
            val failure =
                assertFailsWith<IllegalStateException> {
                    setContent { SwingNode(factory = { JLabel() }, modifier = SwingModifier.tracksViewportWidth()) }
                }

            val message = failure.message.orEmpty()
            assertTrue("tracksViewportWidth" in message, message)
            assertTrue("ConstrainedPanel" in message, message)
            assertTrue(JLabel::class.java.name in message, message)
        }

    @Test
    fun `the declaration on a Label is refused`() =
        runComposeSwingTest {
            val failure =
                assertFailsWith<IllegalStateException> {
                    setContent { Label("text", modifier = SwingModifier.tracksViewportWidth()) }
                }

            val message = failure.message.orEmpty()
            assertTrue("tracksViewportWidth" in message, message)
            assertTrue("ConstrainedPanel" in message, message)
            assertTrue(JLabel::class.java.name in message, message)
        }

    @Test
    fun `the declaration under a panel is refused with the viewport named`() =
        runComposeSwingTest {
            val failure =
                assertFailsWith<IllegalStateException> {
                    setContent { Panel { Column(SwingModifier.tracksViewportWidth()) { Label("x") } } }
                }

            assertTrue("viewport" in failure.message.orEmpty().lowercase(), failure.message)
        }

    @Test
    fun `the declaration on a child of the viewport's view is refused with the viewport named`() =
        runComposeSwingTest {
            val failure =
                assertFailsWith<IllegalStateException> {
                    setContent {
                        ScrollPane {
                            Viewport { Column { Column(SwingModifier.tracksViewportWidth()) { Label("x") } } }
                        }
                    }
                }

            assertTrue("viewport" in failure.message.orEmpty().lowercase(), failure.message)
        }

    @Test
    fun `a node moved between two viewports keeps tracking`() =
        runComposeSwingTest {
            var place by mutableStateOf(Place.First)
            setContent { MovingView(place, tracks = true) }
            paneNode("first").assertViewFillsViewport()

            place = Place.Second
            awaitIdle()

            paneNode("second").assertViewFillsViewport().assertProperty(false) { horizontalScrollBar.isVisible }
            paneNode("first").assertProperty(0) { viewport.viewSize.width }
        }

    @Test
    fun `a node moved under a panel with the declaration is refused with the viewport named`() =
        runComposeSwingTest {
            var place by mutableStateOf(Place.First)
            setContent { MovingView(place, tracks = true) }

            val failure =
                assertFailsWith<IllegalStateException> {
                    place = Place.Panel
                    awaitIdle()
                }

            assertTrue("viewport" in failure.message.orEmpty().lowercase(), failure.message)
        }

    @Test
    fun `a node moved under a panel with the declaration withdrawn is accepted`() =
        runComposeSwingTest {
            var place by mutableStateOf(Place.First)
            var tracks by mutableStateOf(true)
            setContent { MovingView(place, tracks) }

            tracks = false
            place = Place.Panel
            awaitIdle()

            onNodeWithTag("panel").assertProperty(1) { (this as Container).componentCount }
        }

    @Test
    fun `a canvas that declares it is laid out at the viewport's width with no horizontal bar`() =
        runComposeSwingTest {
            setContent {
                ScrollPane(
                    modifier = SwingModifier.testTag("pane"),
                    style = { preferredSize(CANVAS_PANE_WIDTH, PANE_HEIGHT) },
                ) {
                    Viewport {
                        Canvas(
                            SwingModifier.tracksViewportWidth().styleable {
                                preferredSize(CANVAS_WIDTH, CANVAS_HEIGHT)
                            },
                        ) {}
                    }
                }
            }

            paneNode()
                .assertViewFillsViewport()
                .assertProperty(true, "narrower than the canvas asks") { viewport.view.width < CANVAS_WIDTH }
                .assertProperty(false) { horizontalScrollBar.isVisible }
        }

    @Test
    fun `a canvas that does not declare it keeps its preferred width and the bar shows`() =
        runComposeSwingTest {
            setContent {
                ScrollPane(
                    modifier = SwingModifier.testTag("pane"),
                    style = { preferredSize(CANVAS_PANE_WIDTH, PANE_HEIGHT) },
                ) {
                    Viewport { Canvas(SwingModifier.styleable { preferredSize(CANVAS_WIDTH, CANVAS_HEIGHT) }) {} }
                }
            }

            paneNode()
                .assertProperty(CANVAS_WIDTH) { viewport.view.width }
                .assertProperty(true) { horizontalScrollBar.isVisible }
        }
}

private enum class Place { First, Second, Panel }

private const val CANVAS_PANE_WIDTH = 300
private const val CANVAS_WIDTH = 600
private const val CANVAS_HEIGHT = 100

/** One wide view that is composed under the pane, the second pane or the panel [place] names, as one node. */
@Composable
private fun MovingView(
    place: Place,
    tracks: Boolean,
) {
    val moved =
        remember {
            movableContentOf { declared: Boolean ->
                Column(
                    (if (declared) SwingModifier.tracksViewportWidth() else SwingModifier).testTag("moved"),
                ) { Label("wide", style = { preferredSize(WIDE_CARD, 40) }) }
            }
        }
    Row {
        for ((tag, own) in listOf("first" to Place.First, "second" to Place.Second)) {
            ScrollPane(
                modifier = SwingModifier.testTag(tag),
                style = { preferredSize(PANE_WIDTH, PANE_HEIGHT) },
            ) { Viewport { if (place == own) moved(tracks) } }
        }
        Panel(modifier = SwingModifier.testTag("panel")) { if (place == Place.Panel) moved(tracks) }
    }
}

/** The horizontal scroll bar policies under which the declared view wraps at the viewport's width. */
enum class HorizontalPolicy(
    val value: Int,
    val wraps: Boolean = true,
) {
    AsNeeded(JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED),
    Never(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER),
}

/** The views of the callers of `tracksViewportWidth()`. */
enum class Caller(
    val title: String,
) {
    DocumentationPopup("documentation popup"),
    LineTooltip("line tooltip"),
    PlainTooltip("plain tooltip text"),
    GalleryCards("gallery cards"),
    ShortLabel("short label"),
    WideLabel("wide label"),
    ;

    /** Asserts that the editor this caller's view holds is wrapped into several lines. */
    fun assertWraps(test: ComposeSwingTest) {
        if (this == GalleryCards || this == ShortLabel || this == WideLabel) return
        test
            .onNodeWithTag("editor")
            .assertIsOfType<JEditorPane>()
            .assertProperty(true, "the editor fits the view") {
                width <= generateSequence(parent) { it.parent }.first { it is ConstrainedPanel }.width
            }.assertProperty(true, "the editor wraps into lines") { height > 2 * getFontMetrics(font).height }
    }

    companion object {
        val popups: List<Caller> = listOf(DocumentationPopup, LineTooltip, PlainTooltip)
        val wrapping: List<Caller> = popups + GalleryCards
    }
}

internal const val PANE_WIDTH = 200
internal const val PANE_HEIGHT = 200
internal const val WIDE_PANE = 400
internal const val NARROW_PANE = 200
internal const val CAP = 100
private const val ROW_HEADER_WIDTH = 100
private const val CARDS = 3
private const val WIDE_CARD = 600

internal const val SHORT_PAGE = "short"
internal val LONG_PAGE = "wrapping content ".repeat(40)

internal fun callerHtml(words: String) = "<html>$words</html>"

/** The pane tagged [tag], as the scroll pane it is. */
internal fun ComposeSwingTest.paneNode(tag: String = "pane"): SwingNodeInteraction<JScrollPane> =
    onNodeWithTag(tag).assertIsOfType<JScrollPane>()

/** Asserts that the view is exactly as wide as its viewport's extent. */
internal fun SwingNodeInteraction<JScrollPane>.assertViewFillsViewport(
    message: String = "the view is as wide as its viewport",
): SwingNodeInteraction<JScrollPane> =
    assertProperty(true, message) { viewport.view.width == viewport.extentSize.width }

/** A pane with a preferred size, holding the view of [caller] as the `Viewport`'s content. */
@Composable
internal fun TrackingPane(
    caller: Caller,
    horizontal: Int,
    modifier: SwingModifier,
    page: String = LONG_PAGE,
) {
    ScrollPane(
        modifier = SwingModifier.testTag("pane"),
        style = { preferredSize(PANE_WIDTH, PANE_HEIGHT) },
        horizontalScrollbar = horizontal,
    ) {
        Viewport { CallerView(caller, page, modifier) }
    }
}

/** The view a caller of the library holds in its pane, tagged "view", with its editor tagged "editor". */
@Composable
internal fun CallerView(
    caller: Caller,
    page: String,
    modifier: SwingModifier,
) {
    val view = modifier.testTag("view")
    when (caller) {
        Caller.DocumentationPopup -> {
            Column(view) {
                Label("location")
                Html(page, SwingModifier.testTag("editor"))
                Box(SwingModifier.weight(1f)) {}
            }
        }

        Caller.LineTooltip -> {
            Row(view) {
                Label("!")
                Html(page, SwingModifier.weight(1f).testTag("editor"))
            }
        }

        Caller.PlainTooltip -> {
            Column(view) {
                Html(page, SwingModifier.testTag("editor"))
            }
        }

        Caller.GalleryCards -> {
            Column(view) {
                Panel(modifier = SwingModifier.fillMaxWidth()) { Label("Short") }
                Panel(modifier = SwingModifier.fillMaxWidth()) { Label("Another card") }
                Panel(modifier = SwingModifier.fillMaxWidth(), style = { preferredSize(WIDE_CARD, 40) }) {}
            }
        }

        Caller.ShortLabel -> {
            Column(view) { Label("x") }
        }

        Caller.WideLabel -> {
            Column(view) { Label("wide", style = { preferredSize(WIDE_CARD, 40) }) }
        }
    }
}

@Composable
private fun Html(
    page: String,
    modifier: SwingModifier,
) = EditorPane(markup = callerHtml(page), onLinkActivate = {}, modifier = modifier, contentType = "text/html")

/** A fresh scroll pane of a raw Swing client, holding [RawTrackingView] with the wrapping page in it. */
private fun rawTrackingPane(): JScrollPane =
    JScrollPane(RawTrackingView().apply { add(JEditorPane("text/html", callerHtml(LONG_PAGE))) })

/** The scroll view a raw Swing client writes to lay wrapping content out at its viewport's width. */
internal class RawTrackingView :
    JPanel(BorderLayout()),
    Scrollable {
    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

    override fun getScrollableUnitIncrement(
        visibleRect: Rectangle,
        orientation: Int,
        direction: Int,
    ): Int = 1

    override fun getScrollableBlockIncrement(
        visibleRect: Rectangle,
        orientation: Int,
        direction: Int,
    ): Int = if (orientation == SwingConstants.VERTICAL) visibleRect.height else visibleRect.width

    override fun getScrollableTracksViewportWidth(): Boolean = true

    override fun getScrollableTracksViewportHeight(): Boolean = false
}
