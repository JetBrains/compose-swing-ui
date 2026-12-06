// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.layout

import java.awt.Component
import java.awt.Container
import java.awt.LayoutManager2

/**
 * A parent layout manager that interprets its children's [ParentLayoutElement]s.
 *
 * The runtime gives a manager the child's folded `parentData` and all remaining parent-layout
 * `elements` in one call, after the child has been added to the parent. It leaves out an
 * [inheritable][ParentLayoutElement.inheritable] element whose protocol refuses this parent. It calls
 * again when either declaration changes and when a retained [ParentLayoutNode] among the elements is written,
 * without removing and adding the child, so implementations retain whatever per-child state belongs to the
 * component. `elements` are in modifier declaration
 * order, outermost first, after those of every
 * [VirtualSwingNode][org.jetbrains.compose.swing.node.VirtualSwingNode] between the child and this parent,
 * outermost group first. Every [ParentLayoutNode] among them is attached when delivered. The runtime
 * adopts layout values and their order as it reaches them. It calls again when the declaration changes, from any
 * source, and when a retained layout node is written, and at no other time. A change made during a modifier pass
 * reaches the manager before the component's `onAttach` or `update` runs that depends on it, and once more when
 * the pass ends, including a pass that fails.
 * After a child moves to another composition, the destination manager receives the child's initial layout declaration
 * after its modifier nodes reattach.
 * Swing calls [LayoutManager2.removeLayoutComponent] when parking removes a child.
 *
 * Until the modifier pass ends, the last publication can contain a layout node that detached earlier
 * in that pass. A manager that lays out during the pass must skip nodes whose
 * [isAttached][ParentLayoutNode.isAttached] is `false`.
 *
 * A layout manager that does not implement this interface receives ordinary `LayoutManager2` parent-data
 * registration and cannot accept remaining parent-layout elements.
 */
@Suppress(
    // The measure-policy implementation that Layout runs on.
    "PreferFoundationLayout",
)
public interface MeasurementLayoutManager : LayoutManager2 {
    /** Declares how [component] is placed and measured by this parent. */
    public fun declareComponentLayout(
        component: Component,
        parentData: Any?,
        elements: List<ParentLayoutElement>,
    )

    /** Factory for tokens interpreted by a [MeasurementLayoutManager]. */
    public companion object {
        /**
         * Creates a stable family token for declarations interpreted by a measurement-layout parent.
         *
         * Foundation and custom policies can keep this opaque token without depending on a concrete
         * manager implementation; the runtime checks the actual parent uniformly before mutation.
         */
        public fun parentProtocol(description: String): ParentProtocol<Container> =
            parentProtocolOf(description) { parent: Container -> parent.layout is MeasurementLayoutManager }
    }
}
