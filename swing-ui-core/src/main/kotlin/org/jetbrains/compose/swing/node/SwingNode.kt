// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("NodeKt")

package org.jetbrains.compose.swing.node

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ComposeNode
import androidx.compose.runtime.DisallowComposableCalls
import androidx.compose.runtime.currentComposer
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.annotations.SwingComposable
import org.jetbrains.compose.swing.layout.ChildPlacement
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.applyCompositionLocalMap
import org.jetbrains.compose.swing.modifier.applyModifier
import org.jetbrains.compose.swing.modifier.materialize
import java.awt.Component

/**
 * Declares a leaf or container Swing node in the composition.
 *
 * This is the primary entry point for defining a **custom component**: wrap any Swing [Component] by
 * passing a [factory] that creates it and an [update] block that maps composition state onto it.
 *
 * Where this node sits in its parent is declared on the node's own modifier chain: a layout constraint
 * the parent's layout manager understands (e.g. a `BorderLayout` region), or a slot of a host that
 * reaches its children through dedicated setters (e.g. a `JScrollPane` region). That placement reaches
 * the node through [modifier].
 *
 * A node that parks - because the reusable content around it went inactive (see
 * [androidx.compose.runtime.ReusableContentHost]), or because it moved into a parked `movableContent`
 * holder - is released for good, and the content that reactivates it gets a fresh node built by a fresh
 * call to [factory] rather than the [Component] the parked node was driving. The parked component leaves
 * its Swing parent before its modifier nodes reset and detach. Code outside the node that has to
 * reach the backing component therefore takes it from the node on every pass instead of holding
 * on to the instance it once saw: only the component the node currently holds is the one the composition
 * is driving.
 *
 * @param factory builds and returns a new backing Swing component on every call, never one built elsewhere.
 *   To show a component the caller builds and keeps, use [movableComponentOf]. To configure a component a
 *   parent already built and keeps, use [ExistingSwingNode].
 * @param modifier the [SwingModifier]. A changed modifier element is applied after
 *   [update], so its write to the same property wins on that pass. Forward the chain the enclosing
 *   composable took; defaults to [SwingModifier], the empty chain.
 * @param update typed update block that writes component values when they change. See [SwingNodeUpdater].
 *   An unchanged declaration is skipped, so a later write from [update] stays in place.
 *   An unchanged modifier or style can still override a value set by [update] when an earlier property
 *   writer changes, moves, joins, or leaves the modifier chain.
 *   For a property with a rewrite event, such as `opaque`, the declaration immediately writes its value
 *   back if [update] fires that event. Removing an earlier modifier element that writes the same property
 *   also reapplies later declarations of that property. Put an overridable default before the caller's modifiers.
 *   Install listeners through the modifier mechanism - see [org.jetbrains.compose.swing.modifier.listener].
 * @param onRelease optional teardown run once per node, when the node leaves the composition for good or parks.
 *   If it throws, the thread's uncaught-exception handler receives the failure and the node is still released.
 * @param childPlacement how children composed under this node are held; see [ChildPlacement]. Defaults
 *   to [ChildPlacement.Indexed].
 */
@Composable
@SwingComponentLibraryApi
@SwingComposable
public inline fun <reified T : Component> SwingNode(
    noinline factory: () -> T,
    modifier: SwingModifier = SwingModifier,
    crossinline update: @DisallowComposableCalls SwingNodeUpdater<T>.() -> Unit = {},
    noinline onRelease: (T.() -> Unit)? = null,
    childPlacement: ChildPlacement<T> = ChildPlacement.Indexed,
) {
    val materialized = currentComposer.materialize(modifier)
    val localMap = currentComposer.currentCompositionLocalMap
    ComposeNode<SwingNodeHolder<T>, SwingApplier>(
        factory = { CreatedNodeHolder(factory()) },
        update = {
            set(childPlacement) { this.childPlacement = it }
            val updater = SwingNodeUpdater(this)
            updater.applyCompositionLocalMap(localMap)
            updater.update()
            updater.applyModifier(materialized)
            set(onRelease) { release ->
                callerRelease = if (release != null) ({ component.release() }) else null
            }
        },
    )
}

/**
 * Container variant of [SwingNode] that hosts composable [content] as children.
 *
 * Use this overload when your custom Swing component is a [java.awt.Container] that should host
 * further composables. See `docs/CUSTOM-COMPONENTS.md`.
 *
 * The children [content] emits are exactly the ones the current composition declares. A container that
 * lets callers declare its children through a scope therefore builds and fills that scope afresh on
 * every pass: a child the caller stops declaring (behind an `if`, say) then drops out of [content] and
 * is removed, where a remembered, mutated scope would go on emitting the stale declaration.
 *
 * Identity within [content] is positional: the state a child remembers belongs to the position it is
 * emitted at rather than to the declaration made there, so reordering declarations leaves that state
 * where it was unless [androidx.compose.runtime.key] gives each child an identity of its own.
 *
 * [childPlacement] states how the component holds those children: added to it by index, which is what a
 * container with a layout manager does and what this defaults to, or each in a named region the component
 * reaches through a setter of its own, the way a `JScrollPane` shows one component per region. Under a
 * region-holding placement every child names the region it fills, on its own modifier chain and usually
 * through a builder the container's scope offers; under the indexed placement no child may name one. A
 * child that does not match the placement is refused as it arrives, naming this component and the
 * builders that would place it.
 *
 * The component's own child array holds the indexed children in the order [content] emits them, whatever
 * layout constraint each of them declares, so a layout manager of your own can read `getComponents` as
 * the structure this composition declared and derive from all of it at measure or layout time.
 *
 * @param factory builds and returns a new backing Swing container on every call, never one built elsewhere.
 *   To show a component the caller builds and keeps, use [movableComponentOf]. To configure a component a
 *   parent already built and keeps, use [ExistingSwingNode].
 * @param modifier the [SwingModifier]. A changed modifier element is applied after
 *   [update], so its write to the same property wins on that pass. Forward the chain the enclosing
 *   composable took; defaults to [SwingModifier], the empty chain.
 * @param update typed update block that writes component values when they change. See [SwingNodeUpdater].
 *   An unchanged declaration is skipped, so a later write from [update] stays in place.
 *   An unchanged modifier or style can still override a value set by [update] when an earlier property
 *   writer changes, moves, joins, or leaves the modifier chain.
 *   For a property with a rewrite event, such as `opaque`, the declaration immediately writes its value
 *   back if [update] fires that event. Removing an earlier modifier element that writes the same property
 *   also reapplies later declarations of that property. Put an overridable default before the caller's modifiers.
 *   Install listeners through the modifier mechanism - see [org.jetbrains.compose.swing.modifier.listener].
 * @param onRelease optional teardown run once per node, when the node leaves the composition for good or parks.
 *   If it throws, the thread's uncaught-exception handler receives the failure and the node is still released.
 * @param childPlacement how children composed under this node are held; see [ChildPlacement]. Defaults
 *   to [ChildPlacement.Indexed].
 * @param content the composables this component holds as its children.
 */
@Composable
@SwingComponentLibraryApi
@SwingComposable
public inline fun <reified T : Component> SwingNode(
    noinline factory: () -> T,
    modifier: SwingModifier = SwingModifier,
    crossinline update: @DisallowComposableCalls SwingNodeUpdater<T>.() -> Unit = {},
    noinline onRelease: (T.() -> Unit)? = null,
    childPlacement: ChildPlacement<T> = ChildPlacement.Indexed,
    crossinline content:
        @Composable @SwingComposable
        () -> Unit,
) {
    val materialized = currentComposer.materialize(modifier)
    val localMap = currentComposer.currentCompositionLocalMap
    ComposeNode<SwingNodeHolder<T>, SwingApplier>(
        factory = { CreatedNodeHolder(factory()) },
        update = {
            set(childPlacement) { this.childPlacement = it }
            val updater = SwingNodeUpdater(this)
            updater.applyCompositionLocalMap(localMap)
            updater.update()
            updater.applyModifier(materialized)
            set(onRelease) { release ->
                callerRelease = if (release != null) ({ component.release() }) else null
            }
        },
        content = content,
    )
}
