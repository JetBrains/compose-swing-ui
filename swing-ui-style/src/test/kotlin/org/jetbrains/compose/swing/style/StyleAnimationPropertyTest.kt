// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.KeyReadingElement
import org.jetbrains.compose.swing.animation.core.Easing
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.Spring
import org.jetbrains.compose.swing.animation.core.spring
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.components.style.horizontalAlignment
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.onNodeOfType
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.Font
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.SwingConstants
import javax.swing.plaf.FontUIResource
import javax.swing.plaf.UIResource
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class StyleAnimationPropertyTest {
    @Test
    fun boundsAnimateTheirOriginAndSize() = runComposeSwingTest {
        var target by mutableStateOf(Rectangle(-WIDE, -WIDE, WIDE, WIDE))
        setContent {
            LayeredPane {
                Label(
                    "swatch",
                    style = {
                        animate(
                            tween(RAMP_MILLIS, easing = LinearEasing),
                        ) { bounds(target.x, target.y, target.width, target.height) }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        mainClock.autoAdvance = false
        target = Rectangle(0, 0, WIDE * 2, WIDE * 2)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(true) { x in (-WIDE + 1) until 0 }
        label.assertProperty(true) { x == y }
        label.assertProperty(true) { width in (WIDE + 1) until WIDE * 2 }
        label.assertProperty(true) { width == height }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(target) { bounds }
    }

    @Test
    fun aBouncySpringShrinkingAWidthNeverWritesANegativeWidth() = runComposeSwingTest {
        var wide by mutableStateOf(true)
        val bouncy = spring<Float>(Spring.DampingRatioHighBouncy, Spring.StiffnessLow)
        // A parent without a layout manager, so only the style sizes the label.
        setContent {
            LayeredPane {
                Label("swatch", style = { animate(bouncy) { width(if (wide) WIDE else 0) } })
            }
        }
        val label = onNodeOfType<JLabel>()
        val widths = ArrayList<Int>()
        label.fetch().addComponentListener(
            object : ComponentAdapter() {
                override fun componentResized(event: ComponentEvent) {
                    widths += event.component.width
                }
            },
        )
        mainClock.autoAdvance = false
        wide = false
        repeat(300) {
            mainClock.advanceTimeByFrame()
            awaitIdle()
        }
        assertTrue(widths.distinct().size > 2, "the width animates over frames: $widths")
        assertTrue(widths.all { it >= 0 }, "no frame shows a negative width: $widths")
        label.assertProperty(0) { width }
    }

    @Test
    fun aNullableColorInterpolatesItsValuesAndSwitchesAtTheEndAtANullEndpoint() = runComposeSwingTest {
        var target: Color? by mutableStateOf(Color.RED)
        setContent { Rating({ animate(tween(RAMP_MILLIS, easing = LinearEasing)) { background(target) } }) }
        val rating = onNodeOfType<StarRating>()
        val shown = rating.fetch().newValuesOf("background")

        target = Color.BLUE
        awaitIdle()
        assertTrue(shown.size > 2, "two colors interpolate: $shown")
        rating.assertProperty(Color.BLUE) { background }

        shown.clear()
        mainClock.autoAdvance = false
        target = null
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        rating.assertProperty(Color.BLUE, "a third into the ramp the property keeps its old value") { background }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        rating.assertProperty(Color.BLUE, "past halfway the property keeps its old value") { background }
        assertTrue(shown.isEmpty(), "nothing is written before the end: $shown")
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        rating.assertProperty(false, "the null endpoint is written at the end") { isBackgroundSet }
        assertEquals(1, shown.size, "a null endpoint is written once, with no value between: $shown")
    }

    @Test
    fun aLabelsHorizontalAlignmentIsWrittenOnceAtTheEndWithNoConstantBetween() = runComposeSwingTest {
        var right by mutableStateOf(false)
        setContent {
            Label(
                "aligned",
                style = {
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                        horizontalAlignment(if (right) SwingConstants.RIGHT else SwingConstants.LEFT)
                    }
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        val shown = label.fetch().newValuesOf("horizontalAlignment")

        mainClock.autoAdvance = false
        right = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(SwingConstants.LEFT, "before halfway the alignment stays") { horizontalAlignment }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(SwingConstants.LEFT, "past halfway the alignment still stays") { horizontalAlignment }
        assertTrue(shown.isEmpty(), "nothing is written before the end: $shown")
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(SwingConstants.RIGHT, "the end switches the alignment") { horizontalAlignment }
        assertEquals(listOf<Any?>(SwingConstants.RIGHT), shown, "no value between the endpoints is written")
    }

    @Test
    fun aLayoutAlignmentInterpolatesOnBothAxes() = runComposeSwingTest {
        var end by mutableStateOf(false)
        setContent {
            Label(
                "aligned",
                style = {
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                        alignmentX(if (end) 1f else 0f)
                        alignmentY(if (end) 1f else 0f)
                    }
                },
            )
        }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        label.assertProperty(0f, "the first resolve writes at once") { alignmentX }
        label.assertProperty(0f, "the first resolve writes both axes") { alignmentY }

        mainClock.autoAdvance = false
        end = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(true, "alignmentX is between its endpoints half way") {
            alignmentX > 0f && alignmentX < 1f
        }
        label.assertProperty(true, "alignmentY is between its endpoints half way") {
            alignmentY > 0f && alignmentY < 1f
        }
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        label.assertProperty(1f, "alignmentX ends on its target") { alignmentX }
        label.assertProperty(1f, "alignmentY ends on its target") { alignmentY }
    }

    @Test
    fun aFontSizeChangeInterpolatesAndAFamilyChangeSwitchesOnceAtTheEnd() = runComposeSwingTest {
        val largeFont = Font(Font.DIALOG, Font.PLAIN, 24)
        val serifFont = Font(Font.SERIF, Font.PLAIN, 24)
        var font by mutableStateOf(SmallFont)
        setContent { Label("sized", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { font(font) } }) }
        val label = onNodeOfType<JLabel>()
        val shown = label.fetch().newValuesOf("font")

        font = largeFont
        awaitIdle()
        val sizes = shown.map { assertIs<Font>(it).size2D }
        assertTrue(sizes.any { it > SmallFont.size2D && it < largeFont.size2D }, "the size passes between: $sizes")
        assertTrue(shown.all { assertIs<Font>(it).family == SmallFont.family }, "only the size changes: $shown")
        label.assertProperty(true, "the last frame writes the target itself") { this.font === largeFont }

        shown.clear()
        mainClock.autoAdvance = false
        font = serifFont
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "a third into the ramp the family stays") { this.font === largeFont }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "past halfway the family stays") { this.font === largeFont }
        assertTrue(shown.isEmpty(), "nothing is written before the end: $shown")
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        assertEquals(listOf<Any?>(serifFont), shown, "a family change is written once, with no font between")
    }

    @Test
    fun aFamilyChangeIsWrittenOnceAtTheEndEvenWhenTheProgressReachesOneAndFallsBack() = runComposeSwingTest {
        val dialogFont = Font(Font.DIALOG, Font.PLAIN, 24)
        val serifFont = Font(Font.SERIF, Font.PLAIN, 24)
        var font by mutableStateOf(dialogFont)
        // The progress rises to 1, holds there, falls back to 0.5 and then ends on 1.
        val overshooting =
            Easing { fraction ->
                when {
                    fraction < 0.4f -> fraction / 0.4f
                    fraction <= 0.6f -> 1f
                    fraction < 0.8f -> 1f - (fraction - 0.6f) / 0.2f * 0.5f
                    else -> 0.5f + (fraction - 0.8f) / 0.2f * 0.5f
                }
            }
        setContent { Label("sized", style = { animate(tween(RAMP_MILLIS, easing = overshooting)) { font(font) } }) }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        val shown = label.fetch().newValuesOf("font")

        mainClock.autoAdvance = false
        font = serifFont
        mainClock.advanceTimeByFrame()
        var frames = 0
        while (shown.isEmpty()) {
            label.assertProperty(true, "the family holds until the end") { this.font === dialogFont }
            mainClock.advanceTimeBy(10.milliseconds)
            frames++
            assertTrue(frames < RAMP_MILLIS, "the animation settles")
        }
        assertTrue(frames > 1, "the progress passes its plateau and falls back before the write")
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        assertEquals(listOf<Any?>(serifFont), shown, "the new family is written once, at the end: $shown")
        label.assertProperty(true, "the animation ends on the new family") { this.font === serifFont }
    }

    @ParameterizedTest
    @ValueSource(strings = ["plain", "resource"])
    fun aFontSizeAnimationEndsOnTheEndpointInstanceEvenWhenAFrameEqualsIt(kind: String) = runComposeSwingTest {
        fun fontOfSize(size: Int): Font = when (kind) {
            "resource" -> FontUIResource(Font.DIALOG, Font.PLAIN, size)
            else -> Font(Font.DIALOG, Font.PLAIN, size)
        }
        val large = fontOfSize(13)
        var font by mutableStateOf(fontOfSize(12))
        setContent { Label("sized", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { font(font) } }) }
        val label = onNodeOfType<JLabel>()

        awaitIdle()
        font = large
        awaitIdle()
        label.assertProperty(true, "the last frame writes the endpoint instance") { this.font === large }
    }

    @Test
    fun aCustomPropertyUsesItsDeclaredInterpolation() = runComposeSwingTest {
        val stars =
            stylePropertyOf(PlainStarsDescriptor, interpolate = { a, b, t -> (a + (b - a) * t * t).roundToInt() })
        var target by mutableStateOf(0)
        setContent {
            Rating({ animate(tween(320, easing = LinearEasing)) { stars.provide(target) } })
        }
        mainClock.autoAdvance = false
        target = 64
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame(160.milliseconds)
        onNodeOfType<StarRating>().assertProperty(16) { plainStars }
    }

    @Test
    fun aCustomColorSubtypeRetainsOwnershipUntilTheAnimationSettles() = runComposeSwingTest {
        val original = ThemeSwatchColor(Color.RED.rgb)
        val changed = SwatchColor(Color.BLUE.rgb)
        val descriptor =
            ComponentPropertyDescriptor<SwatchLabel, SwatchColor>(
                name = "swatchColor",
                read = { it.swatchColor },
                write = { label, color -> label.swatchColor = color },
            )
        val color = stylePropertyOf(descriptor, interpolate = { _, stop, _ -> stop })
        var target by mutableStateOf<SwatchColor>(original)
        setContent {
            SwingNode(
                factory = { SwatchLabel(original) },
                modifier =
                    SwingModifier.styleable(PlainProbe) {
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) { color.provide(target) }
                    },
            )
        }
        val swatch = onNodeOfType<SwatchLabel>()
        swatch.assertProperty(true) { swatchColor === original }
        mainClock.autoAdvance = false

        target = changed
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        swatch.assertProperty(true) { swatchColor is UIResource }

        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        swatch.assertProperty(true) { swatchColor === changed }
    }

    @Test
    fun aThirdPartyPropertySwitchesAtTheEnd() = runComposeSwingTest {
        var many by mutableStateOf(false)
        setContent {
            Rating({
                animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                    PlainStars.provide(if (many) MANY_STARS else 0)
                }
            })
        }
        val rating = onNodeOfType<StarRating>()
        val plainShown = rating.fetch().newValuesOf("plainStars")

        mainClock.autoAdvance = false
        many = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        rating.assertProperty(0, "before halfway the property keeps its old value") { plainStars }
        assertTrue(plainShown.isEmpty(), "no value is written a third into the ramp")
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        rating.assertProperty(0, "past halfway the property keeps its old value") { plainStars }
        assertTrue(plainShown.isEmpty(), "no value is written before the end")
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        rating.assertProperty(MANY_STARS, "the end switches the property") { plainStars }
        assertEquals(listOf<Any?>(MANY_STARS), plainShown, "a third-party property switches once")
    }

    @Test
    fun aDescriptorBackedNodeElementValueSwitchesAtTheEnd() = runComposeSwingTest {
        val first = KeyReadingElement()
        val second = KeyReadingElement()
        var changed by mutableStateOf(false)
        setContent {
            Label(
                "label",
                style = {
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                        Payload.provide(if (changed) second else first)
                    }
                },
            )
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true) { getClientProperty(PAYLOAD_KEY) === first }
        val payloads = label.fetch().newValuesOf(PAYLOAD_KEY)

        mainClock.autoAdvance = false
        changed = true
        mainClock.advanceTimeByFrame()
        label.assertProperty(true, "the first payload holds when the tween starts") {
            getClientProperty(PAYLOAD_KEY) === first
        }
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(true, "the first payload holds during the tween") {
            getClientProperty(PAYLOAD_KEY) === first
        }
        assertTrue(payloads.isEmpty())

        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(true) { getClientProperty(PAYLOAD_KEY) === second }
        assertEquals(listOf<Any?>(second), payloads)
    }

    @Test
    fun anElementBackedBorderChangesAtTheEndWhileTheForegroundStillAnimates() = runComposeSwingTest {
        var changed by mutableStateOf(false)
        val firstBorder = BorderFactory.createEmptyBorder(1, 1, 1, 1)
        val secondBorder = BorderFactory.createEmptyBorder(2, 2, 2, 2)
        setContent {
            Label(
                "label",
                style = {
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                        border(if (changed) secondBorder else firstBorder)
                        foreground(if (changed) Color.WHITE else Color.BLACK)
                    }
                },
            )
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>()
        label.assertProperty(true, "the first border is shown") { border === firstBorder }
        val borders = label.fetch().newValuesOf("border")

        mainClock.autoAdvance = false
        changed = true
        mainClock.advanceTimeByFrame()
        label.assertProperty(true, "the element-backed border holds on the first frame") { border === firstBorder }
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(true, "the foreground is between its start and end") {
            foreground != Color.BLACK && foreground != Color.WHITE
        }
        label.assertProperty(true, "the old border holds through the foreground frames") { border === firstBorder }
        assertTrue(borders.isEmpty(), "the border is not written before completion: $borders")
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(true, "the border switches at completion") { border === secondBorder }
        assertEquals(listOf<Any?>(secondBorder), borders, "the border is set exactly once")
        label.assertProperty(Color.WHITE, "the foreground ends on its target") { foreground }
    }

    @Test
    fun elementBackedXSwitchesToBuiltInXAtTheEnd() = runComposeSwingTest {
        var useBuiltIn by mutableStateOf(false)
        val positions = mutableListOf<Int>()
        setContent {
            LayeredPane {
                SwingNode(
                    factory = {
                        object : JLabel("positioned") {
                            override fun setLocation(
                                x: Int,
                                y: Int,
                            ) {
                                positions += x
                                super.setLocation(x, y)
                            }
                        }
                    },
                    modifier =
                        SwingModifier.styleable {
                            animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                                if (useBuiltIn) {
                                    x(20)
                                } else {
                                    ElementBackedX.provide(10)
                                }
                            }
                        },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(10) { x }
        positions.clear()

        mainClock.autoAdvance = false
        useBuiltIn = true
        mainClock.advanceTimeByFrame()
        label.assertProperty(10, "the element-backed x stays on the first frame") { x }
        mainClock.advanceTimeBy((RAMP_MILLIS / 2).milliseconds)
        label.assertProperty(10, "the element-backed x stays during the animation") { x }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(10, "the element-backed x stays past halfway") { x }
        assertTrue(positions.isEmpty(), "no position setter runs during the hold: $positions")

        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(20, "the built-in x takes effect at the end") { x }
    }

    @Test
    fun aDescriptorXRetargetStartsFromTheLiveXWithAnElementEndpointPending() = runComposeSwingTest {
        var target by mutableStateOf(10)
        setContent {
            LayeredPane {
                Label(
                    "positioned",
                    style = {
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                            if (target == 20) ElementBackedX.provide(target) else x(target)
                        }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        val component = label.fetch()
        label.assertProperty(10) { x }

        mainClock.autoAdvance = false
        target = 20
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(10) { x }

        component.setLocation(15, component.y)
        target = 30
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame(0.milliseconds)
        label.assertProperty(15, "the first frame starts from the live x") { x }

        mainClock.advanceTimeByFrame((RAMP_MILLIS / 5).milliseconds)
        label.assertProperty(18, "one fifth into the tween from the live x") { x }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(30) { x }
    }
}

private const val PAYLOAD_KEY = "payload"

private val Payload =
    stylePropertyOf(
        ComponentPropertyDescriptor<JLabel, Any?>(
            PAYLOAD_KEY,
            read = { it.getClientProperty(PAYLOAD_KEY) },
            write = { label, value -> label.putClientProperty(PAYLOAD_KEY, value) },
        ),
    )

private val ElementBackedX =
    stylePropertyOf<Int> { value ->
        val modifier = SwingModifier.property(ComponentProperties.x, value)
        checkNotNull(modifier.foldIn<SwingModifier.Element?>(null) { _, element -> element })
    }

private interface LeafScope : ComponentStyleScope

private val LeafKind =
    SwingStyleKind<LeafScope, Unit>({ base, _ -> object : LeafScope, ComponentStyleScope by base {} })

private val PlainStarsDescriptor =
    ComponentPropertyDescriptor<StarRating, Int>(
        "plainStars",
        read = { it.plainStars },
        write = { rating, value -> rating.plainStars = value },
    )

private val PlainStars = stylePropertyOf(PlainStarsDescriptor)

/** A widget from outside the library, with properties of its own. */
private class StarRating : JComponent() {
    var plainStars: Int = 0
        set(value) {
            val old = field
            field = value
            firePropertyChange("plainStars", old, value)
        }
}

@Composable
private fun Rating(style: SwingStyle<LeafScope>) {
    SwingNode(factory = { StarRating() }, modifier = SwingModifier.styleable(LeafKind, style))
}

private open class SwatchColor(
    rgb: Int,
) : Color(rgb)

private class ThemeSwatchColor(
    rgb: Int,
) : SwatchColor(rgb),
    UIResource

private class SwatchLabel(
    initial: SwatchColor,
) : JLabel("swatch") {
    var swatchColor = initial
}
