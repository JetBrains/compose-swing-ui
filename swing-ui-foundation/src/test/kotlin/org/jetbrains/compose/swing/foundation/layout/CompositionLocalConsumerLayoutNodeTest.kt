// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.compositionLocalWithComputedDefaultOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.swing.assertAskedForLayout
import org.jetbrains.compose.swing.assertPixelColor
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.foundation.graphics.DecoratedBox
import org.jetbrains.compose.swing.foundation.graphics.DecorationModifierNode
import org.jetbrains.compose.swing.foundation.graphics.DrawModifierNode
import org.jetbrains.compose.swing.foundation.graphics.blur
import org.jetbrains.compose.swing.foundation.graphics.decoration
import org.jetbrains.compose.swing.foundation.graphics.drawscope.ContentDrawScope
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.currentValueOf
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onWindowWithTitle
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.test.screenshot.captureToImage
import org.jetbrains.compose.swing.withRecordedRepaints
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import javax.swing.JComponent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private val LocalWidth = compositionLocalOf { 10 }

private val LocalStaticWidth = staticCompositionLocalOf { 10 }

private val LocalX = compositionLocalOf { 0 }

private val LocalStaticX = staticCompositionLocalOf { 0 }

private val LocalAlpha = compositionLocalOf { 1f }

private val LocalStaticAlpha = staticCompositionLocalOf { 1f }

private val LocalUnrelated = compositionLocalOf { "default" }

/**
 * A layout node reading composition locals through `currentValueOf` while its parent measures, places and
 * paints it.
 *
 * Every test that pins a pass running again composes into a real, showing window: pinning which of measure,
 * place and the layer block ran again needs Swing's own validity and dirty-region state, which only a shown
 * component carries.
 */
class CompositionLocalConsumerLayoutNodeTest {
    @Test
    fun aMeasureReadingAChangedLocalLaysTheComponentOutAgain() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            val probe = LocalProbe()
            var width by mutableStateOf(20)
            setWindowContent {
                CompositionLocalProvider(LocalWidth provides width) {
                    Row {
                        Panel(
                            modifier = SwingModifier.testTag("node") then LocalReadingElement(probe, LocalWidth),
                        ) {}
                    }
                }
            }
            onWindowWithTitle(WINDOW_TITLE)
                .onNodeWithTag("node")
                .assertProperty(20, "the node must measure the child at the first local's width") { this.width }

            width = 40
            awaitIdle()

            onWindowWithTitle(WINDOW_TITLE)
                .onNodeWithTag("node")
                .assertProperty(40, "and at the changed local's width after the change") { this.width }
        }

    /**
     * Swing resizes a 100 wide container to 120 and validates it alone, while a placement it reads changes to 5.
     * The parent then offers [offer]: the container's width, 120, or the 100 it was measured for. The container is
     * placed once per entry of [placedWidths], each time at that width with a result made for that same width, and
     * its child lands at the center of that width, (width - 10) / 2, plus the changed 5, which is [expectedX].
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("offers")
    fun aPlacementReadingAChangedLocalUsesAResultMadeForItsWidth(
        offer: Int,
        placedWidths: List<Int>,
        expectedX: Int,
    ) = runComposeSwingTest {
        assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
        val liveX = mutableIntStateOf(0)
        var container: JComponent? = null
        var parentOffer = 100
        // The container's width at each placement, beside the width the placed result was made for.
        val placements = mutableListOf<Pair<Int, Int>>()
        val policy =
            MeasurePolicy { measurables, constraints ->
                val placeable = measurables.single().measure(Constraints())
                val width = constraints.constrainWidth(100)
                val height = constraints.constrainHeight(placeable.height)
                layout(width, height) {
                    container?.let { placements += it.width to width }
                    // Centered in the width this result is made for, so the x names that width.
                    placeable.place((width - placeable.width) / 2, 0)
                }
            }
        val parentPolicy =
            MeasurePolicy { measurables, _ ->
                val offered = Constraints(parentOffer, parentOffer, 0, Constraints.Infinity)
                val placeable = measurables.single().measure(offered)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
        setWindowContent {
            // A state read behind a local, so a change reaches a placement without a recomposition.
            val x = remember { compositionLocalWithComputedDefaultOf { liveX.intValue } }
            Layout(measurePolicy = parentPolicy) {
                Layout(measurePolicy = policy, modifier = SwingModifier.testTag(CONTAINER_TAG)) {
                    Panel(
                        modifier = SwingModifier.testTag("child") then LocalReadingElement(width = null, x = x),
                    ) {}
                }
            }
        }
        val panel = onWindowWithTitle(WINDOW_TITLE).onNodeWithTag(CONTAINER_TAG).fetch<JComponent>()
        container = panel
        assertEquals(100, panel.width, "the parent must size the container to the result's width")

        parentOffer = offer
        panel.setSize(120, panel.height)
        panel.validate()
        liveX.intValue = 5
        awaitIdle()

        assertEquals(
            placedWidths.map { it to it },
            placements,
            "a placement must not use a result made for another width",
        )
        assertEquals(offer, panel.width, "the parent must size the container to its offer")
        onWindowWithTitle(WINDOW_TITLE)
            .onNodeWithTag("child")
            .assertProperty(expectedX, "and the changed local's x must be placed") { x }
    }

    @Test
    fun aMeasureReadsTheNewStaticLocalWidth() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            val probe = LocalProbe()
            var width by mutableStateOf(20)
            setWindowContent {
                CompositionLocalProvider(LocalStaticWidth provides width) {
                    Row {
                        Panel(
                            modifier = SwingModifier.testTag("node") then LocalReadingElement(probe, LocalStaticWidth),
                        ) {}
                    }
                }
            }
            val panel = onWindowWithTitle(WINDOW_TITLE).onNodeWithTag("node").fetch<JComponent>()
            assertEquals(20, panel.width, "the node must measure the child at the first local's width")
            val parent = checkNotNull(panel.parent as? JComponent)
            val measures = probe.measures

            withRecordedRepaints { recorded ->
                width = 40
                awaitIdle()

                assertEquals(40, panel.width, "and at the changed local's width after the change")
                assertTrue(probe.measures > measures, "a changed static local must measure the node again")
                recorded.assertAskedForLayout(panel, "a changed static local")
                assertTrue(recorded.repaintsOf(parent) > 0, "a changed static local must repaint the parent")
            }
        }

    @Test
    fun aPlacementReadingAChangedLocalPlacesAgainWithoutMeasuringAgain() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            val probe = LocalProbe()
            var x by mutableStateOf(0)
            setWindowContent {
                CompositionLocalProvider(LocalX provides x) {
                    // A parent policy measures the Row, so the Row's layout pass settles on that measure. The panel
                    // moves past the Row's layout bounds, so each move fits the Row's paint outsets too.
                    Box {
                        Row {
                            Panel(
                                modifier =
                                    SwingModifier.testTag("node") then
                                        LocalReadingElement(probe, width = null, x = LocalX),
                            ) {}
                        }
                    }
                }
            }
            // Settles what the window's first passes leave, so the counts below start from a layout that places
            // again without measuring.
            x = 3
            awaitIdle()
            onWindowWithTitle(WINDOW_TITLE)
                .onNodeWithTag("node")
                .assertProperty(3, "the node must place the child at the first local's x") { this.x }
            val measures = probe.measures
            val placements = probe.placements

            x = 7
            awaitIdle()

            onWindowWithTitle(WINDOW_TITLE)
                .onNodeWithTag("node")
                .assertProperty(7, "and at the changed local's x after the change") { this.x }
            assertEquals(measures, probe.measures, "a placement read must not measure again")
            assertEquals(placements + 1, probe.placements, "a placement read must place once again")
        }

    @Test
    fun aPlacementReadsTheNewStaticLocalPosition() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            val probe = LocalProbe()
            var x by mutableStateOf(0)
            setWindowContent {
                CompositionLocalProvider(LocalStaticX provides x) {
                    Box {
                        Row {
                            Panel(
                                modifier =
                                    SwingModifier.testTag("node") then
                                        LocalReadingElement(probe, width = null, x = LocalStaticX),
                            ) {}
                        }
                    }
                }
            }
            val panel = onWindowWithTitle(WINDOW_TITLE).onNodeWithTag("node").fetch<JComponent>()
            assertEquals(0, panel.x, "the node must place the child at the first local's x")
            val parent = checkNotNull(panel.parent as? JComponent)
            val placements = probe.placements

            withRecordedRepaints { recorded ->
                x = 3
                awaitIdle()

                assertEquals(3, panel.x, "and at the changed local's x after the change")
                assertTrue(probe.placements > placements, "a changed static local must place the node again")
                recorded.assertAskedForLayout(panel, "a changed static local")
                assertTrue(recorded.repaintsOf(parent) > 0, "a changed static local must repaint the parent")
            }
        }

    @Test
    fun aLayerBlockReadingAChangedLocalRunsAgainWithoutMeasuringOrPlacingAgain() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            val probe = LocalProbe()
            var alpha by mutableStateOf(1f)
            setWindowContent {
                CompositionLocalProvider(LocalAlpha provides alpha) {
                    // A layer needs a component that paints through a decoration, which a Box is.
                    Box {
                        Row {
                            Box(
                                modifier =
                                    SwingModifier then
                                        LocalReadingElement(probe, width = null, x = null, LocalAlpha),
                            )
                        }
                    }
                }
            }
            // Settles what the window's first passes leave, as the placement test does.
            alpha = 0.8f
            awaitIdle()
            val measures = probe.measures
            val placements = probe.placements
            val layerRuns = probe.layerRuns

            alpha = 0.5f
            awaitIdle()

            assertEquals(0.5f, probe.lastAlpha, "the layer block must read the changed alpha local")
            assertEquals(measures, probe.measures, "a layer read must not measure again")
            assertEquals(placements, probe.placements, "a layer read must not place again")
            assertEquals(layerRuns + 1, probe.layerRuns, "a layer read must run the layer block once again")
        }

    @Test
    fun aLayerReadsTheNewStaticLocalAlpha() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            val probe = LocalProbe()
            var alpha by mutableStateOf(1f)
            setWindowContent {
                CompositionLocalProvider(LocalStaticAlpha provides alpha) {
                    // A layer needs a component that paints through a decoration, which a Box is.
                    Box {
                        Row {
                            Box(
                                modifier =
                                    SwingModifier
                                        .testTag("layer-box")
                                        .then(LocalReadingElement(probe, width = null, x = null, LocalStaticAlpha))
                                        .styleable { preferredSize(Dimension(20, 20)) },
                            )
                        }
                    }
                }
            }
            val box = onWindowWithTitle(WINDOW_TITLE).onNodeWithTag("layer-box").fetch<JComponent>()
            val parent = checkNotNull(box.parent as? JComponent)
            val layerRuns = probe.layerRuns

            withRecordedRepaints { recorded ->
                alpha = 0.5f
                awaitIdle()

                assertEquals(0.5f, probe.lastAlpha, "the layer block must read the changed alpha local")
                assertTrue(probe.layerRuns > layerRuns, "a changed static local must run the layer block again")
                recorded.assertAskedForLayout(box, "a changed static local")
                assertTrue(recorded.repaintsOf(parent) > 0, "a changed static local must repaint the parent")
            }
        }

    @Test
    fun aChangeOfALocalTheNodeDoesNotReadRunsNothingAgain() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            val probe = LocalProbe()
            var unrelated by mutableStateOf("hello")
            var width by mutableStateOf(10)
            setWindowContent {
                CompositionLocalProvider(LocalUnrelated provides unrelated, LocalWidth provides width) {
                    Row { Panel(modifier = SwingModifier then LocalReadingElement(probe)) {} }
                }
            }
            val passes = probe.passes()

            unrelated = "changed"
            awaitIdle()

            assertEquals(
                passes,
                probe.passes(),
                "a change of a local the node does not read must run none of its passes",
            )

            width = 20
            awaitIdle()

            assertTrue(probe.measures > passes.first(), "a change of the local the node reads must measure it again")
        }

    @Test
    fun aNodeMovedToAnotherRowReadsTheLocalInScopeThere() =
        runComposeSwingTest {
            assumeFalse(GraphicsEnvironment.isHeadless(), "requires a display")
            var inFirstRow by mutableStateOf(true)
            setWindowContent {
                val child =
                    remember {
                        movableContentOf {
                            Panel(
                                modifier =
                                    SwingModifier.testTag("node") then
                                        LocalReadingElement(LocalProbe(), LocalStaticWidth),
                            ) {}
                        }
                    }
                Column {
                    CompositionLocalProvider(LocalStaticWidth provides 20) { Row { if (inFirstRow) child() } }
                    CompositionLocalProvider(LocalStaticWidth provides 30) { Row { if (!inFirstRow) child() } }
                }
            }
            onWindowWithTitle(WINDOW_TITLE)
                .onNodeWithTag("node")
                .assertProperty(20, "the node must read the local provided in its own row") { width }

            inFirstRow = false
            awaitIdle()

            onWindowWithTitle(WINDOW_TITLE)
                .onNodeWithTag("node")
                .assertProperty(30, "and the new row's local after the child moves there") { width }
        }

    @Test
    fun readingALocalWhileDetachedFails() =
        runComposeSwingTest {
            val probe = LocalProbe()
            var present by mutableStateOf(true)
            setContent {
                Row {
                    if (present) {
                        Panel(modifier = SwingModifier then LocalReadingElement(probe)) {}
                    }
                }
            }
            val node = checkNotNull(probe.node)

            present = false
            awaitIdle()

            assertFailsWith<IllegalStateException> { node.currentValueOf(LocalWidth) }
        }

    @ParameterizedTest(name = "{0}")
    @MethodSource("paintLocals")
    fun aPaintNodeReadsDefaultsProvidersAndReusableContent(
        local: ProvidableCompositionLocal<Int>,
        beforeMove: Int,
        afterMove: Int,
    ) = runComposeSwingTest {
        var provided by mutableStateOf<Int?>(null)
        var reuseKey by mutableIntStateOf(0)
        lateinit var node: LocalPaintElement.Node
        val element = LocalPaintElement(local) { node = it }
        setContent {
            val value = provided
            val inputs = if (value == null) emptyArray() else arrayOf(local provides value)
            CompositionLocalProvider(*inputs) {
                ReusableContent(reuseKey) {
                    DecoratedBox(
                        modifier = SwingModifier.testTag("paint").decoration(element),
                        style = { preferredSize(Dimension(20, 20)) },
                    )
                }
            }
        }
        val decorated = onNodeWithTag("paint")
        decorated.captureToImage().assertPixelColor(Color.BLACK, 5, 5, "the default is painted")

        provided = 2
        awaitIdle()
        assertEquals(2, node.currentValueOf(local))
        decorated.captureToImage().assertPixelColor(Color(2, 0, 0), 5, 5, "the provided value is painted")

        provided = 3
        awaitIdle()
        assertEquals(3, node.currentValueOf(local))
        decorated.captureToImage().assertPixelColor(Color(3, 0, 0), 5, 5, "the changed value is painted")

        provided = beforeMove
        awaitIdle()
        decorated.captureToImage().assertPixelColor(Color(beforeMove, 0, 0), 5, 5, "the value before reuse is painted")

        reuseKey = 1
        provided = afterMove
        awaitIdle()
        decorated.captureToImage().assertPixelColor(Color(afterMove, 0, 0), 5, 5, "reused content paints the new value")
    }

    @Test
    fun aLocalReadWhilePaintingRepaintsTheComponentUnderABlurWithTheNewValue() =
        runComposeSwingTest {
            var value by mutableStateOf(10)
            val element = PaintReadElement(LocalStaticWidth)
            setContent {
                CompositionLocalProvider(LocalStaticWidth provides value) {
                    Box(
                        modifier =
                            SwingModifier
                                .testTag("blurred")
                                .blur(2)
                                .decoration(element)
                                .styleable { preferredSize(Dimension(40, 40)) },
                    )
                }
            }
            val decorated = onNodeWithTag("blurred")
            decorated.captureToImage().assertPixelColor(Color(10, 0, 0), 20, 20, "the first value is painted")

            // The second paint is the one the blur serves from its cache.
            decorated.captureToImage()
            value = 200
            awaitIdle()

            decorated
                .captureToImage()
                .assertPixelColor(Color(200, 0, 0), 20, 20, "the changed value shows through the blur")
        }

    companion object {
        @JvmStatic
        fun paintLocals(): List<Arguments> =
            listOf(
                Arguments.of(Named.of("dynamic local", compositionLocalOf { 0 }), 42, 86),
                Arguments.of(Named.of("static local", staticCompositionLocalOf { 0 }), 32, 64),
            )

        @JvmStatic
        fun offers(): List<Arguments> =
            listOf(
                Arguments.of(Named.of("an offer of another width", 100), listOf(100, 100), 50),
                Arguments.of(Named.of("an offer of the width Swing already set", 120), listOf(120), 60),
            )
    }
}

/** What a [LocalReadingNode] saw: itself, how many times each of its passes ran, and the alpha it last read. */
private class LocalProbe {
    var node: LocalReadingNode? = null
    var measures = 0
    var placements = 0
    var layerRuns = 0
    var lastAlpha = Float.NaN

    fun passes(): List<Int> = listOf(measures, placements, layerRuns)
}

/**
 * Measures the content as wide as [width] reads, places it at [x], and fades it by [alpha]; each pass reads no
 * local where its local is `null`.
 */
private class LocalReadingElement(
    private val probe: LocalProbe = LocalProbe(),
    private val width: CompositionLocal<Int>? = LocalWidth,
    private val x: CompositionLocal<Int>? = LocalX,
    private val alpha: CompositionLocal<Float>? = null,
) : LayoutModifierNodeElement<LocalReadingNode>() {
    override val declaredValues: Map<String, Any?> get() =
        mapOf(
            "probe" to probe,
            "width" to width,
            "x" to x,
            "alpha" to alpha,
        )

    override fun create(): LocalReadingNode = LocalReadingNode(probe, width, x, alpha).also { probe.node = it }

    override fun update(node: LocalReadingNode) = Unit

    override fun equals(other: Any?): Boolean =
        other is LocalReadingElement && other.probe === probe && other.width === width && other.x === x &&
            other.alpha === alpha

    override fun hashCode(): Int {
        var result = System.identityHashCode(probe)
        result = 31 * result + System.identityHashCode(width)
        result = 31 * result + System.identityHashCode(x)
        result = 31 * result + System.identityHashCode(alpha)
        return result
    }
}

private class LocalReadingNode(
    private val probe: LocalProbe,
    private val width: CompositionLocal<Int>?,
    private val x: CompositionLocal<Int>?,
    private val alpha: CompositionLocal<Float>?,
) : LayoutModifierNode(),
    CompositionLocalConsumerModifierNode {
    // Stored once, so every placement passes the same block and a new instance repaints nothing.
    private val layerBlock: PlacementLayerScope.() -> Unit = {
        probe.layerRuns++
        this.alpha = currentValueOf(checkNotNull(this@LocalReadingNode.alpha)).also { probe.lastAlpha = it }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        probe.measures++
        val placeable = measurable.measure(Constraints.fixed(width?.let { currentValueOf(it) } ?: 10, 10))
        return layout(placeable.width, placeable.height) {
            probe.placements++
            val x = x?.let { currentValueOf(it) } ?: 0
            if (alpha == null) placeable.place(x, 0) else placeable.placeWithLayer(x, 0, layerBlock = layerBlock)
        }
    }
}

private data class LocalPaintElement(
    private val local: CompositionLocal<Int>,
    private val onCreate: (Node) -> Unit,
) : SwingModifier.NodeElement<Component, LocalPaintElement.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, Any?> get() = mapOf("local" to local)

    override fun create(): Node = Node(local).also(onCreate)

    override fun update(node: Node) = Unit

    class Node(
        private val local: CompositionLocal<Int>,
    ) : DrawModifierNode<Component>(),
        CompositionLocalConsumerModifierNode {
        override fun ContentDrawScope.draw() {
            drawRect(Color(currentValueOf(local), 0, 0))
        }
    }
}

/** Fills the component with the red a local holds, read while painting, which no observer follows. */
private data class PaintReadElement(
    private val local: CompositionLocal<Int>,
) : SwingModifier.NodeElement<Component, PaintReadElement.Node>() {
    override val targetType: Class<Component> get() = Component::class.java

    override val declaredValues: Map<String, Any?> get() = mapOf("local" to local)

    override fun create(): Node = Node(local)

    override fun update(node: Node) = Unit

    class Node(
        private val local: CompositionLocal<Int>,
    ) : DecorationModifierNode<Component>(),
        CompositionLocalConsumerModifierNode {
        // Its metadata never changes, so an element update would not republish the decoration and repaint it.
        override val shouldAutoInvalidate: Boolean get() = false

        override fun paint(
            graphics: Graphics2D,
            width: Int,
            height: Int,
            content: (Graphics2D, Int, Int) -> Unit,
        ) {
            graphics.color = Color(currentValueOf(local), 0, 0)
            graphics.fillRect(0, 0, width, height)
            content(graphics, width, height)
        }
    }
}
