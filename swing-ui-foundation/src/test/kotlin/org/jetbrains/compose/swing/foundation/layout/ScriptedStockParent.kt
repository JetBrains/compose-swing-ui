// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.annotations.SwingComposable
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.preferredSize
import org.jetbrains.compose.swing.style.styleable
import org.jetbrains.compose.swing.test.ComposeSwingTest
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.LayoutManager
import javax.swing.JPanel
import javax.swing.JTextArea

/** A stock parent whose child placement and size preference reads are supplied by the scenario. */
internal class ScriptedStockLayout(
    sizeOf: ((Container) -> Dimension)? = null,
    private val placeChild: ScriptedStockLayout.(Component, Int) -> Unit,
) : SwingParentLayout(
        preferred = { sizeOf?.invoke(it) ?: it.getComponent(0).preferredSize },
        minimum = { sizeOf?.invoke(it) ?: it.getComponent(0).minimumSize },
        place = {},
    ) {
    /** First recorded child preferred size. */
    internal var firstPreferredSize: Dimension? = null

    /** Whether the scenario reads preferences at both widths. */
    internal var readsAtBothWidths: Boolean = true

    /** An explicit width grant, when the scenario overrides its normal grant. */
    internal var grantedWidth: Int? = null

    /** The height the scenario last asked of the child, and granted it. */
    internal var lastAskedHeight: Int = 0

    override fun layoutContainer(parent: Container) {
        super.layoutContainer(parent)
        placeChild(parent.getComponent(0), parent.width)
    }

    override fun maximumLayoutSize(target: Container): Dimension = Dimension(Int.MAX_VALUE, Int.MAX_VALUE)

    override fun getLayoutAlignmentX(target: Container): Float = 0f

    override fun getLayoutAlignmentY(target: Container): Float = 0f
}

/** A public four-hook policy with scenario-supplied intrinsic results and measured size. */
internal class ScriptedMeasurePolicy(
    private val minimumWidth: (Int) -> Int,
    private val preferredWidth: (Int) -> Int,
    private val minimumHeight: (Int) -> Int,
    private val preferredHeight: (Int) -> Int,
    private val measureSize: (Constraints) -> Dimension = { Dimension(it.minWidth, it.minHeight) },
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult = measureSize(constraints).let { layout(it.width, it.height) {} }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int = minimumWidth(height)

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int = preferredWidth(height)

    override fun IntrinsicMeasureScope.minIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int = minimumHeight(width)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int = preferredHeight(width)
}

/** Mounts content under a stock panel managed by [layout], with the given host size. */
internal fun ComposeSwingTest.setStockContent(
    layout: LayoutManager,
    width: Int = 320,
    height: Int = 600,
    content:
        @Composable
        @SwingComposable
        () -> Unit,
): Unit =
    setContent {
        SwingNode(
            factory = { JPanel(layout) },
            modifier = SwingModifier.testTag("host").styleable { preferredSize(width, height) },
            content = content,
        )
    }

/**
 * Shows the same wrapping [LineBreakCountingTextArea] directly under a stock parent or inside a Foundation column.
 * Reach the leaf with `onNodeOfType<LineBreakCountingTextArea>()`.
 */
internal fun ComposeSwingTest.setWrappingContent(
    layout: ScriptedStockLayout,
    inContainer: Boolean,
    width: Int = 320,
    height: Int = 600,
): Unit =
    if (inContainer) {
        setStockContent(layout, width, height) {
            Column {
                SwingNode(factory = { wrappingLineBreakArea() }, modifier = SwingModifier.fillMaxWidth())
            }
        }
    } else {
        setContent {
            SwingNode(
                factory = { JPanel(layout).apply { add(wrappingLineBreakArea()) } },
                modifier = SwingModifier.testTag("host").styleable { preferredSize(width, height) },
            )
        }
    }

private fun wrappingLineBreakArea(): LineBreakCountingTextArea =
    LineBreakCountingTextArea().apply {
        text = WRAPPING_TEXT
        lineWrap = true
        wrapStyleWord = true
    }

/** A wrapping Swing control shared by the native-parity scenarios. */
internal fun wrappingTextArea(): JTextArea =
    JTextArea().apply {
        text = WRAPPING_TEXT
        lineWrap = true
        wrapStyleWord = true
    }
