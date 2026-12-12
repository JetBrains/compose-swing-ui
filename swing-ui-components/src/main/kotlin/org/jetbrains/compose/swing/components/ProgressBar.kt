// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("ComponentsKt")

package org.jetbrains.compose.swing.components

import androidx.compose.runtime.Composable
import org.jetbrains.annotations.Nls
import org.jetbrains.compose.swing.annotations.Orientation
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.components.style.ProgressBarStyleScope
import org.jetbrains.compose.swing.components.style.ProgressBars
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.SwingNodeUpdater
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.SwingStyleKind
import org.jetbrains.compose.swing.style.nestingStyleKind
import org.jetbrains.compose.swing.style.styleable
import javax.swing.BoundedRangeModel
import javax.swing.JProgressBar
import javax.swing.SwingConstants

/**
 * A `JProgressBar` reporting how far along a task is: it fills in proportion to where [value] stands
 * between [min] and [max]. The user changes nothing here - the bar renders what the composition
 * declares and reports nothing back.
 *
 * @param value the current value
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param min the value an empty bar stands at; `0` by default
 * @param max the value a full bar stands at; `100` by default, so an undeclared range makes [value] a
 *   percentage
 * @param indeterminate whether the bar animates constantly instead of filling to [value]; `false` by
 *   default. Declare `true` for work whose length is not known yet, and go back to `false` once it is
 * @param orientation the orientation of the progress bar (an [Orientation] `SwingConstants` value);
 *   `HORIZONTAL` by default, which grows the filled part along the bar's width
 * @param stringPainted whether the bar paints text over itself; `false` by default
 * @param string the text painted over the bar; `null` by default, which leaves the bar to paint the
 *   completion percentage, so [stringPainted] on its own gives a percentage readout
 * @see javax.swing.JProgressBar
 */
@Composable
public fun ProgressBar(
    value: Int,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<ProgressBarStyleScope> = SwingStyle,
    min: Int = 0,
    max: Int = 100,
    indeterminate: Boolean = false,
    @Orientation orientation: Int = SwingConstants.HORIZONTAL,
    stringPainted: Boolean = false,
    string: @Nls String? = null,
) {
    ProgressBarNode(
        modifier = modifier,
        style = style,
        indeterminate = indeterminate,
        orientation = orientation,
        stringPainted = stringPainted,
        string = string,
    ) {
        // A range write clamps the model's value to the range it leaves behind
        // (DefaultBoundedRangeModel.setMinimum and setMaximum), and nothing else moves the bar off its
        // declaration, so each range write writes the value again.
        set(min) {
            this.minimum = it
            this.value = value
        }
        set(max) {
            this.maximum = it
            this.value = value
        }
        set(value) { this.value = it }
    }
}

/**
 * A `JProgressBar` reporting the progress a caller-owned [BoundedRangeModel] holds. The model owns the
 * value and the range, so nothing is declared over it: the bar renders whatever the model holds, and a
 * model the caller mutates repaints the bar without a recomposition. Supplying a new [model] instance
 * installs it on recomposition.
 *
 * This is what lets one range drive several widgets - a [Slider] the user moves and the bar reading it out,
 * or two views of the same progress - since each of them renders the model as-is:
 *
 * ```
 * val range = remember { DefaultBoundedRangeModel(30, 0, 0, 100) }
 * Slider(model = range)
 * ProgressBar(model = range)
 * ```
 *
 * @param model the range the bar renders; owned by the caller
 * @param modifier the [SwingModifier] applied to the underlying component
 * @param style the [SwingStyle] applied to the underlying component
 * @param indeterminate whether the bar animates constantly instead of filling to the model's value;
 *   `false` by default. Declare `true` for work whose length is not known yet, and go back to `false`
 *   once it is
 * @param orientation the orientation of the progress bar (an [Orientation] `SwingConstants` value);
 *   `HORIZONTAL` by default, which grows the filled part along the bar's width
 * @param stringPainted whether the bar paints text over itself; `false` by default
 * @param string the text painted over the bar; `null` by default, which leaves the bar to paint the
 *   completion percentage, so [stringPainted] on its own gives a percentage readout
 * @see javax.swing.JProgressBar
 */
@Composable
public fun ProgressBar(
    model: BoundedRangeModel,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<ProgressBarStyleScope> = SwingStyle,
    indeterminate: Boolean = false,
    @Orientation orientation: Int = SwingConstants.HORIZONTAL,
    stringPainted: Boolean = false,
    string: @Nls String? = null,
) {
    ProgressBarNode(
        modifier = modifier,
        style = style,
        indeterminate = indeterminate,
        orientation = orientation,
        stringPainted = stringPainted,
        string = string,
    ) {
        set(model) { this.model = it }
    }
}

/**
 * The `JProgressBar` node both [ProgressBar] overloads render: all of it but the range, which
 * [installRange] declares - a value between a minimum and a maximum in one overload, the caller's own model
 * in the other.
 *
 * Inlined into its caller, so the two share one restart scope.
 */
@Composable
@SwingComponentLibraryApi
private inline fun ProgressBarNode(
    modifier: SwingModifier,
    style: SwingStyle<ProgressBarStyleScope>,
    indeterminate: Boolean,
    @Orientation orientation: Int,
    stringPainted: Boolean,
    string: @Nls String?,
    crossinline installRange: SwingNodeUpdater<JProgressBar>.() -> Unit,
) {
    SwingNode(
        factory = { JProgressBar() },
        modifier = modifier.styleable(ProgressBarKind, style),
        update = {
            installRange()
            set(indeterminate) { this.isIndeterminate = it }
            set(orientation) { this.orientation = it }
            set(string) { this.string = it }
            set(stringPainted) { this.isStringPainted = it }
        },
    )
}

/** [ProgressBarStyleScope] for ProgressBar styles. No component state is supplied. */
@SwingComponentLibraryApi
public val ProgressBarKind: SwingStyleKind<ProgressBarStyleScope, Unit> =
    nestingStyleKind<ProgressBarStyleScope, Unit>(
        { base, _ -> object : ProgressBarStyleScope, ComponentStyleScope by base {} },
    ) {
        applyNestedStyle(ProgressBars)
    }
