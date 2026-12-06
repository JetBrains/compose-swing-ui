// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.foundation.layout

import java.awt.Dimension

/** A framework measurable that carries the context of a preference read through its own adapter. */
internal sealed interface PreferencesMeasurable : Measurable {
    val maySizeStockChildren: Boolean get() = false

    override fun measure(constraints: Constraints): Placeable =
        measureWithStockChildSizing(constraints, maySizeStockChildren)

    override fun minIntrinsicHeight(width: Int): Int =
        intrinsicHeightUnder(IntrinsicSize.Min, 0, width, maySizeStockChildren)

    override fun maxIntrinsicHeight(width: Int): Int =
        intrinsicHeightUnder(IntrinsicSize.Max, 0, width, maySizeStockChildren)

    override fun intrinsicPlaceable(
        width: Int,
        height: Int,
    ): Placeable? = intrinsicPlaceable(width, height, maySizeStockChildren)

    fun intrinsicHeightUnder(
        intrinsicSize: IntrinsicSize,
        minWidth: Int,
        maxWidth: Int,
        maySizeStockChildren: Boolean,
    ): Int

    fun measureWithStockChildSizing(
        constraints: Constraints,
        maySizeStockChildren: Boolean,
    ): Placeable

    fun intrinsicPlaceable(
        width: Int,
        height: Int,
        maySizeStockChildren: Boolean,
    ): Placeable?
}

internal fun IntrinsicMeasurable.measureWithStockChildSizing(
    constraints: Constraints,
    maySizeStockChildren: Boolean,
): Placeable =
    when (this) {
        is PreferencesMeasurable -> measureWithStockChildSizing(constraints, maySizeStockChildren)
    }

internal fun IntrinsicMeasurable.intrinsicPlaceable(
    width: Int,
    height: Int,
    maySizeStockChildren: Boolean,
): Placeable? =
    when (this) {
        is PreferencesMeasurable -> intrinsicPlaceable(width, height, maySizeStockChildren)
    }

/** Carries a width offer and sizing permission through intrinsic calls that have no scope parameter. */
internal class OfferedMinWidthMeasurable(
    val source: IntrinsicMeasurable,
    override val maySizeStockChildren: Boolean,
    val minWidth: Int = 0,
) : PreferencesMeasurable {
    override val parentData: Any? get() = source.parentData

    override fun minIntrinsicWidth(height: Int): Int = source.minIntrinsicWidth(height)

    override fun maxIntrinsicWidth(height: Int): Int = source.maxIntrinsicWidth(height)

    override fun minIntrinsicHeight(width: Int): Int =
        source.intrinsicHeightUnder(IntrinsicSize.Min, minWidth.coerceAtMost(width), width, maySizeStockChildren)

    override fun maxIntrinsicHeight(width: Int): Int =
        source.intrinsicHeightUnder(IntrinsicSize.Max, minWidth.coerceAtMost(width), width, maySizeStockChildren)

    override fun intrinsicHeightUnder(
        intrinsicSize: IntrinsicSize,
        minWidth: Int,
        maxWidth: Int,
        maySizeStockChildren: Boolean,
    ): Int =
        source.intrinsicHeightUnder(
            intrinsicSize,
            minWidth,
            maxWidth,
            maySizeStockChildren || this.maySizeStockChildren,
        )

    override fun maximumSize(): Dimension? = source.maximumSize()

    override fun measureWithStockChildSizing(
        constraints: Constraints,
        maySizeStockChildren: Boolean,
    ): Placeable = source.measureWithStockChildSizing(constraints, maySizeStockChildren || this.maySizeStockChildren)

    override fun intrinsicPlaceable(
        width: Int,
        height: Int,
        maySizeStockChildren: Boolean,
    ): Placeable? = source.intrinsicPlaceable(width, height, maySizeStockChildren || this.maySizeStockChildren)
}

/**
 * What [read] works out from this container's policy over the children an intrinsic query walks. The result the
 * last pass settled on is set aside while it runs and restored after.
 */
internal inline fun <T> ChildMeasurables.readPolicyPreferences(
    maySizeStockChildren: Boolean = false,
    read: MeasurePolicy.(List<Measurable>) -> T,
): T =
    synchronized(panel.treeLock) {
        withdrawDetachedNodes()
        val children = intrinsicChildren.map { OfferedMinWidthMeasurable(it, maySizeStockChildren) }
        val retained = measured
        measured = null
        try {
            owner.policy.read(children)
        } finally {
            measured = retained
        }
    }

/** The width offer and sizing permission owned by one intrinsic query. */
internal class PreferencesScope(
    private val inheritedMinWidth: Int = 0,
    val maySizeStockChildren: Boolean = false,
    val offersReadWidth: Boolean = false,
    val policyLayout: MeasurePolicyLayout? = null,
    val measurables: List<IntrinsicMeasurable>? = null,
    private val assignedWidth: Int? = null,
) : IntrinsicMeasureScope {
    override val offeredMinWidth: Int
        get() = assignedWidth?.let { checkNotNull(policyLayout).policy.readMinWidthAt(it) } ?: inheritedMinWidth

    /** Starts a width query without the preferred height's offer, keeping the policy for nested height queries. */
    fun withoutAssignedWidth(): PreferencesScope =
        if (assignedWidth == null) {
            this
        } else {
            PreferencesScope(inheritedMinWidth, maySizeStockChildren, offersReadWidth, policyLayout, measurables)
        }

    /** A stock parent's height read takes the policy's offer at the queried extent. */
    fun offeredMinWidthOf(
        policy: MeasurePolicy,
        axis: IntrinsicWidthHeight,
        extent: Int,
    ): Int =
        when {
            axis == IntrinsicWidthHeight.Width -> inheritedMinWidth
            offersReadWidth -> policy.readMinWidthAt(extent)
            else -> inheritedMinWidth.coerceAtMost(extent)
        }
}

private fun MeasurePolicy.readMinWidthAt(width: Int): Int {
    if (width == Constraints.Infinity) return 0
    val offered = offeredMinWidthAtAssignedWidth(width)
    check(offered >= 0) {
        "offeredMinWidthAtAssignedWidth returned $offered for width $width; it must be nonnegative, so " +
            "return the minimum width of the constraints measureAtAssignedSize would pass to measure."
    }
    return offered.coerceAtMost(width)
}

/** Routes the default Swing size through the same intrinsic answers as a Foundation parent. */
internal fun IntrinsicMeasureScope.policyIntrinsic(
    policy: MeasurePolicy,
    measurables: List<IntrinsicMeasurable>,
    intrinsicSize: IntrinsicSize,
    axis: IntrinsicWidthHeight,
    extent: Int,
): Int {
    val scope = this as? PreferencesScope
    val layout = scope?.policyLayout
    if (layout != null && policy === layout.policy && measurables === scope.measurables) {
        return layout.intrinsics.query(intrinsicSize, axis, extent, scope)
    }
    return with(uncachedReadScope(policy, axis, extent)) {
        with(policy) {
            when {
                axis == IntrinsicWidthHeight.Height && intrinsicSize == IntrinsicSize.Max -> {
                    maxIntrinsicHeight(measurables, extent)
                }

                axis == IntrinsicWidthHeight.Height -> {
                    minIntrinsicHeight(measurables, extent)
                }

                intrinsicSize == IntrinsicSize.Max -> {
                    maxIntrinsicWidth(measurables, extent)
                }

                else -> {
                    minIntrinsicWidth(measurables, extent)
                }
            }
        }
    }
}

/** The scope a read outside the host's cache runs under: a root height read carries the host policy's offer. */
private fun IntrinsicMeasureScope.uncachedReadScope(
    policy: MeasurePolicy,
    axis: IntrinsicWidthHeight,
    extent: Int,
): IntrinsicMeasureScope {
    val scope = this as? PreferencesScope
    return when {
        scope == null || !scope.offersReadWidth -> {
            this
        }

        axis == IntrinsicWidthHeight.Width -> {
            scope.withoutAssignedWidth()
        }

        else -> {
            PreferencesScope(
                scope.offeredMinWidthOf(scope.policyLayout?.policy ?: policy, axis, extent),
                scope.maySizeStockChildren,
                measurables = scope.measurables,
            )
        }
    }
}

internal fun ChildMeasurable.invalidateSizePreferences() {
    preferred = null
    if (constrainable == null) owner.owner.intrinsics.invalidate()
}
