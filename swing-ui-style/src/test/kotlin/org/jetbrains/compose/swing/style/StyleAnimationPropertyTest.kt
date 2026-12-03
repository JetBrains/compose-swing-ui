// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.animation.core.Easing
import org.jetbrains.compose.swing.animation.core.LinearEasing
import org.jetbrains.compose.swing.animation.core.Spring
import org.jetbrains.compose.swing.animation.core.spring
import org.jetbrains.compose.swing.animation.core.tween
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.desktop.LayeredPane
import org.jetbrains.compose.swing.modifier.ComponentProperties
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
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
import javax.swing.plaf.FontUIResource
import javax.swing.plaf.UIResource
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
    fun aNullableColorInterpolatesItsValuesAndSwitchesAtHalfwayAtANullEndpoint() = runComposeSwingTest {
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
        rating.assertProperty(false, "the null endpoint is written past halfway") { isBackgroundSet }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        rating.assertProperty(false, "the null endpoint stays") { isBackgroundSet }
        assertEquals(1, shown.size, "a null endpoint is written once, with no value between: $shown")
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
    fun aFontSizeChangeInterpolatesAndAFamilyChangeSwitchesOnceAtHalfway() = runComposeSwingTest {
        val largeFont = Font(Font.DIALOG, Font.PLAIN, 24)
        val serifFont = Font(Font.SERIF, Font.PLAIN, 24)
        var font by mutableStateOf(SmallFont)
        setContent { Label("sized", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { font(font) } }) }
        val label = onNodeOfType<JLabel>()
        val shown = label.fetch().newValuesOf("font")

        font = largeFont
        awaitIdle()
        val sizes = shown.map { assertIs<Font>(it).size2D }
        assertTrue(
            sizes.any { it > SmallFont.size2D && it < largeFont.size2D },
            "the size takes values between: $sizes",
        )
        assertTrue(shown.all { assertIs<Font>(it).family == SmallFont.family }, "only the size changes: $shown")
        label.assertProperty(true, "the last frame writes the target itself") { this.font === largeFont }

        shown.clear()
        mainClock.autoAdvance = false
        font = serifFont
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "a third into the ramp the family stays") { this.font === largeFont }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "past halfway the family switches") { this.font === serifFont }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        assertEquals(listOf<Any?>(serifFont), shown, "a family change is written once, with no font between")
    }

    @Test
    fun aFamilyChangeSwitchesBackWhenTheProgressFallsBelowHalfwayAndAgainWhenItRisesAbove() = runComposeSwingTest {
        val dialogFont = Font(Font.DIALOG, Font.PLAIN, 24)
        val serifFont = Font(Font.SERIF, Font.PLAIN, 24)
        var font by mutableStateOf(dialogFont)
        // The progress rises to 1, holds there, falls back to 0.2 and then ends on 1.
        val overshooting =
            Easing { fraction ->
                when {
                    fraction < 0.2f -> fraction / 0.2f
                    fraction <= 0.4f -> 1f
                    fraction < 0.6f -> 1f - (fraction - 0.4f) / 0.2f * 0.8f
                    else -> 0.2f + (fraction - 0.6f) / 0.4f * 0.8f
                }
            }
        setContent { Label("sized", style = { animate(tween(RAMP_MILLIS, easing = overshooting)) { font(font) } }) }
        val label = onNodeOfType<JLabel>()
        awaitIdle()
        val shown = label.fetch().newValuesOf("font")

        mainClock.autoAdvance = false
        font = serifFont
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS * 2).milliseconds)
        assertEquals(
            listOf<Any?>(serifFont, dialogFont, serifFont),
            shown,
            "the family switches at each crossing of halfway: $shown",
        )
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
    fun aCustomColorInterpolationSuppliesTheFrameValue() = runComposeSwingTest {
        val original = ThemeSwatchColor(Color.RED.rgb)
        val changed = SwatchColor(Color.BLUE.rgb)
        val frame = SwatchColor(Color.GREEN.rgb)
        val color = stylePropertyOf(SwatchColorDescriptor, interpolate = { _, _, _ -> frame })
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

        swatch.assertProperty(true, "the component receives the frame value returned by the interpolator") {
            swatchColor === frame
        }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        swatch.assertProperty(true) { swatchColor === changed }
    }

    @Test
    fun twoAnimatedElementsOfOneClassEachSwitchToTheirOwnValue() = runComposeSwingTest {
        var changed by mutableStateOf(false)
        setContent {
            Label(
                "label",
                style = {
                    animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                        ClientPropertyA.provide(if (changed) "a2" else "a1")
                        ClientPropertyB.provide(if (changed) "b2" else "b1")
                    }
                },
            )
        }
        awaitIdle()
        val label = onNodeOfType<JLabel>()
        label.assertProperty("a1") { getClientProperty("a") }
        label.assertProperty("b1") { getClientProperty("b") }

        mainClock.autoAdvance = false
        changed = true
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty("a1", "the first value holds before halfway") { getClientProperty("a") }
        label.assertProperty("b1", "the second value holds before halfway") { getClientProperty("b") }

        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty("a2", "the first element ends on its own value") { getClientProperty("a") }
        label.assertProperty("b2", "the second element ends on its own value") { getClientProperty("b") }
    }

    @Test
    fun aBorderChangesAtHalfwayWhileTheForegroundStillAnimates() = runComposeSwingTest {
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
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the foreground is between its start and end") {
            foreground != Color.BLACK && foreground != Color.WHITE
        }
        label.assertProperty(true, "the old border holds through the foreground frames before halfway") {
            border === firstBorder
        }
        assertTrue(borders.isEmpty(), "the border is not written before halfway: $borders")
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(true, "the border switches past halfway") { border === secondBorder }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        assertEquals(listOf<Any?>(secondBorder), borders, "the border is set exactly once")
        label.assertProperty(Color.WHITE, "the foreground ends on its target") { foreground }
    }

    @Test
    fun anElementBackedXHoldsUntilHalfwayWhenDescriptorXIsAlsoDeclared() = runComposeSwingTest {
        var target by mutableStateOf(20)
        setContent {
            LayeredPane {
                Label(
                    "positioned",
                    style = {
                        x(10)
                        animate(tween(RAMP_MILLIS, easing = LinearEasing)) {
                            ElementBackedX.provide(target)
                        }
                    },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(20) { x }

        mainClock.autoAdvance = false
        target = 30
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(20, "the element-backed x holds before halfway") { x }

        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(30, "the element-backed x switches past halfway") { x }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(30, "the element-backed x stays at its target") { x }
    }

    @Test
    fun anElementBackedXLeavesAtHalfwayWithNoSetterBefore() = runComposeSwingTest {
        var declared by mutableStateOf(true)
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
                            if (declared) {
                                animate(
                                    tween(RAMP_MILLIS, easing = LinearEasing),
                                ) { ElementBackedX.provide(10) }
                            }
                        },
                )
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(10) { x }
        positions.clear()

        mainClock.autoAdvance = false
        declared = false
        mainClock.advanceTimeByFrame()
        label.assertProperty(10, "the element-backed x stays on the first frame") { x }
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(10, "the element-backed x stays before halfway") { x }
        assertTrue(positions.isEmpty(), "no position setter runs during the hold: $positions")

        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        label.assertProperty(0, "the original x returns past halfway") { x }
    }

    @Test
    fun aDescriptorXRetargetStartsFromTheDisplayedX() = runComposeSwingTest {
        var target by mutableStateOf(10)
        setContent {
            LayeredPane {
                Label("positioned", style = { animate(tween(RAMP_MILLIS, easing = LinearEasing)) { x(target) } })
            }
        }
        val label = onNodeOfType<JLabel>()
        label.assertProperty(10) { x }

        mainClock.autoAdvance = false
        target = 20
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy((RAMP_MILLIS / 3).milliseconds)
        var displayed = 0
        label.assertProperty(true, "the x is between its start and target") {
            displayed = x
            x in 11..19
        }

        target = 30
        mainClock.advanceTimeByFrame()
        label.assertProperty(true, "the retarget continues from the displayed x") { x in displayed..(displayed + 2) }
        mainClock.advanceTimeBy(RAMP_MILLIS.milliseconds)
        label.assertProperty(30) { x }
    }
}

private val ElementBackedX =
    stylePropertyOf<Int> { value ->
        val modifier = SwingModifier.property(ComponentProperties.x, value)
        checkNotNull(modifier.foldIn<SwingModifier.Element?>(null) { _, element -> element })
    }

private val ClientPropertyA =
    stylePropertyOf<String> { value ->
        val modifier = SwingModifier.clientProperty("a", value)
        checkNotNull(modifier.foldIn<SwingModifier.Element?>(null) { _, element -> element })
    }

private val ClientPropertyB =
    stylePropertyOf<String> { value ->
        val modifier = SwingModifier.clientProperty("b", value)
        checkNotNull(modifier.foldIn<SwingModifier.Element?>(null) { _, element -> element })
    }

private interface LeafScope : ComponentStyleScope

private val LeafKind =
    SwingStyleKind<LeafScope, Unit>({ base, _ -> object : LeafScope, ComponentStyleScope by base {} })

/** A widget from outside the library. */
private class StarRating : JComponent()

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

private val SwatchColorDescriptor =
    ComponentPropertyDescriptor<SwatchLabel, SwatchColor>(
        name = "swatchColor",
        read = { it.swatchColor },
        write = { label, color -> label.swatchColor = color },
    )
