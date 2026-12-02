/*
 * Copyright 2019 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Adapted from androidx.compose.ui.CombinedModifier in AndroidX's ui; see this module's
 * META-INF/NOTICE for the synced version. CombinedSwingModifier's fold and equality contract,
 * and the Modifier.Node attach/detach/reset lifecycle checks, are upstream's.
 */

// The modifier-returning members here are not factories chaining onto a SwingModifier receiver.
@file:Suppress("SwingModifierFactoryExtensionFunction")
@file:JvmMultifileClass
@file:JvmName("SwingModifierKt")

package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Stable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.jetbrains.compose.swing.annotations.InternalSwingUiApi
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.core.OnDemandComposition
import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.modifier.layout.checkOnePlacement
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.ImplicitElementKey
import org.jetbrains.compose.swing.node.NodeAttachScope
import org.jetbrains.compose.swing.node.SwingCompositionOwner
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.SwingNodeUpdater
import org.jetbrains.compose.swing.node.checkParentElementsAccepted
import org.jetbrains.compose.swing.node.implicitDeclarations
import org.jetbrains.compose.swing.node.invalidateDemandBelow
import org.jetbrains.compose.swing.node.requireOwner
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import java.awt.Component
import kotlin.coroutines.CoroutineContext

/**
 * An ordered, immutable collection of [Element]s applied to a Swing component - the Swing analogue of
 * `androidx.compose.ui.Modifier`. Most are a [NodeElement], which carries the node that writes onto the
 * component; the rest declare something the node holder reads itself, such as where the component is
 * attached in its parent.
 *
 * Call builder extensions on the [companion][SwingModifier.Companion] and pass the result to a
 * component's `modifier` parameter. In a `Panel(PanelLayout.Border())`,
 * `SwingModifier.north().onFocus(onGained = showHint)` places the child at the top and shows a hint
 * when it gains focus. The empty modifier ([SwingModifier] itself) is the parameter default.
 *
 * Implement [NodeElement] to wrap any Swing property or listener the library does not ship a builder
 * for. See `docs/MODIFIERS.md`.
 *
 * An [NodeElement] declares the component type it targets via [NodeElement.targetType]. A modifier targeting
 * a type the node is not (e.g. `contentAreaFilled`, an `AbstractButton` property, on a bare `java.awt.Component`)
 * fails with a clear error naming the element and the required vs. actual type.
 *
 * Use `if (showHints) it.onHover(onEnter = showHint) else it` to attach a hover listener only
 * while hints are enabled. A property element removed from the modifier restores its captured
 * value by default.
 *
 * The modifier is immutable; build it in place in the composable body. It needs no `remember`: a modifier
 * declaring what the one last applied to a component declares is skipped, and each element is judged on
 * its own, so a property whose declared value has not changed is not written again, until something
 * declared before it writes. See [NodeElement] for what an element that did change costs.
 *
 * A modifier is applied *to* a node, and a node *holds* the modifier state that outlives one
 * apply pass, so `modifier` and `node` are one boundary read from two sides, not two layers - a
 * declaration belongs with the type it is an operation on.
 */
@Stable
public interface SwingModifier {
    /**
     * Accumulates a value across the modifier's elements in declaration (application) order. Rarely
     * needed directly.
     *
     * @param initial the value handed to the first element of the modifier.
     * @param operation combines the value accumulated so far with one element and yields the value the
     *   next element is handed.
     * @return the accumulated value; [initial] where the modifier has no elements.
     */
    public fun <R> foldIn(
        initial: R,
        operation: (R, Element) -> R,
    ): R

    /**
     * One entry in a modifier.
     *
     * Most entries are a [NodeElement] and carry a [ComponentNode] that writes onto the component. An entry that
     * declares something the node holder itself reads - where the component is attached, what the
     * modifier's application is tied to - is an [Element] and no more, and this library ships every one
     * of those. Extend [NodeElement] to write a modifier of your own: applying an [Element] that is
     * neither is refused, since nothing would carry it out.
     */
    public interface Element : SwingModifier {
        override fun <R> foldIn(
            initial: R,
            operation: (R, Element) -> R,
        ): R = operation(initial, this)
    }

    /**
     * An entry that describes itself to a tool showing the modifier a component carries.
     *
     * Display only: nothing here decides what is written or which slot an entry takes.
     */
    public interface InspectableElement {
        /**
         * What this entry is called. Defaults to its class name, which serves an entry declared as its own
         * class; one built by a shared builder shares that class with every other entry built the same way,
         * and names the property it writes instead.
         */
        public val name: String get() = javaClass.simpleName

        /**
         * What this entry declares, under the name each value is declared by - the argument of a
         * single-valued property under the property's own [name], and one entry per argument for an entry
         * carrying several. Empty for one that carries nothing.
         */
        public val declaredValues: Map<String, Any?> get() = emptyMap()
    }

    /** Returns a modifier that declares this modifier's elements followed by [other]'s. */
    public infix fun then(other: SwingModifier): SwingModifier =
        if (other === SwingModifier) this else CombinedSwingModifier(this, other)

    /**
     * A long-lived node a modifier entry is backed by, mirroring `androidx.compose.ui.Modifier.Node`.
     *
     * A node is attached to its component's composition before [onAttach] runs, and detached after
     * [onDetach] returns. [coroutineScope] and the capabilities bound to this type, such as
     * [observeReads][org.jetbrains.compose.swing.node.observeReads], are available only in between.
     *
     * New nodes are marked attached before the first [onAttach] runs, and callbacks follow declaration order.
     * When nodes leave, their [onDetach] callbacks run in reverse declaration order before any of the departing
     * nodes is marked detached. Departing nodes detach before their replacements attach.
     * A [SwingModifier.key][org.jetbrains.compose.swing.modifier.key] change rebuilds the component nodes and
     * keeps parent-layout nodes whose declarations remain compatible.
     *
     * The library builds two families on it: [ComponentNode], which writes onto its component, and
     * [ParentLayoutNode][org.jetbrains.compose.swing.layout.ParentLayoutNode], which the parent's layout
     * manager interprets.
     */
    @Suppress("AbstractClassCanBeConcreteClass") // A node is always one of the library's families, never this base.
    public abstract class Node internal constructor() {
        // A scope and demand state share one slot because most nodes use neither.
        private var resources: NodeResources? = null

        private val demandState: NodeDemandState? get() = resources as? NodeDemandState

        /** Whether [onAttach] has run and [onDetach] has not, so each runs once per attachment. */
        internal var lifecycleStarted = false

        internal var parent: Node? = null
        internal var child: Node? = null

        /** The node holder whose modifier this node is attached in, or `null` while it is not attached. */
        internal var holder: SwingNodeHolder<*>? = null
            private set

        /** Whether this node is attached to a composition. */
        public val isAttached: Boolean get() = holder != null

        /**
         * Whether an element update automatically invalidates the consumer
         * of this node's state.
         * A parent-layout node invalidates its measuring parent; a component node invalidates its component's
         * [DeclaredNodesListener]. `true` by default.
         *
         * A node returning `false` requests the invalidation its update needs itself, such as
         * repainting its component. Structural changes still notify consumers regardless of this value.
         */
        public open val shouldAutoInvalidate: Boolean get() = true

        /**
         * A scope that runs for as long as this node is attached. By default, it uses the composition's
         * coroutine context, including its frame clock. A [MonotonicFrameClock] supplied through
         * [OnDemandComposition]'s `effectContext` takes precedence for this scope.
         * The scope is canceled once
         * [onDetach] returns.
         *
         * @throws IllegalStateException if this node is not attached.
         */
        public val coroutineScope: CoroutineScope
            get() {
                val context = requireOwner().coroutineContext
                val demand = demandState
                val scope = demand?.scope ?: resources as? NodeCoroutineScope
                return scope ?: NodeCoroutineScope(context + Job(context[Job])).also {
                    if (demand == null) resources = it else demand.scope = it
                }
            }

        /**
         * Runs after the modifier's new nodes are marked attached. Runs again only after [onDetach].
         * A component that moves into another composition detaches its nodes and attaches them again there; a move
         * within one composition runs neither.
         *
         * This callback can run before the current composition changes finish applying. Read composition locals in
         * the element's `update` or layout callbacks to follow those changes; see
         * [CompositionLocalConsumerModifierNode].
         *
         * A throw detaches this node and propagates to the caller applying the modifier.
         * A throw from [onDetach] during that detach is reported to the thread's uncaught-exception handler for a
         * node the modifier declares, and suppressed on the failure for a delegate.
         */
        public open fun onAttach() {}

        /**
         * Runs before this node is marked detached. This includes removal from the modifier, component release,
         * deactivation or reuse, and moves into another composition.
         *
         * A throw is reported to the thread's uncaught-exception handler and the node detaches, as if this had
         * returned.
         */
        public open fun onDetach() {}

        /**
         * Runs while the node is attached, right before the composition reuses its component for different
         * content or deactivates it. Drop state tied to the old content; [onDetach] follows.
         *
         * A throw is reported to the thread's uncaught-exception handler, as if this had returned.
         */
        public open fun onReset() {}

        /**
         * Visits the attached nodes in declaration order, including delegates at their delegator's position. This node
         * is among them. A node is visited from the start of its own [onAttach], so a callback of any node can reach
         * the nodes already attached when it runs. Visits nothing while this node is detached.
         *
         * @param block called with each node, in declaration order.
         */
        public fun visitDeclaredNodes(block: (Node) -> Unit) {
            holder?.visitDeclaredNodes(block)
        }

        internal val implicitKeys: List<ImplicitElementKey> get() = demandState?.keys.orEmpty()

        /**
         * Declares [key]'s element on eligible descendants, which asks them again whether a node is attached.
         * Call on the Event Dispatch Thread while attached.
         * Providing the same key again has no effect.
         */
        protected fun provideImplicitElement(key: ImplicitElementKey) {
            checkEventDispatchThread()
            val holder = checkNotNull(holder) { "Node is not attached" }
            if (key in implicitKeys) return
            resources = NodeDemandState.of(resources).apply { keys += key }
            holder.invalidateDemandBelow()
        }

        /**
         * Stops providing [key]. Losing the last provider of a key detaches the nodes it kept attached. Detach
         * withdraws every key this node provides.
         * Call on the Event Dispatch Thread while attached.
         */
        protected fun withdrawImplicitElement(key: ImplicitElementKey) {
            checkEventDispatchThread()
            val holder = checkNotNull(holder) { "Node is not attached" }
            val demand = demandState ?: return
            if (key !in demand.keys) return
            demand.keys -= key
            resources = demand.retainedResources
            holder.invalidateDemandBelow()
        }

        internal fun requireOwner(): SwingCompositionOwner {
            val holder = checkNotNull(holder) { "The modifier node is not attached" }
            return checkNotNull(holder.owner) { "The modifier node's component is not in a composition" }
        }

        /**
         * Marks the node attached in the modifier of [holder], and so to its composition, without running
         * [onAttach]; that follows once the new nodes are attached.
         */
        internal open fun attach(holder: SwingNodeHolder<*>) {
            check(!isAttached) { "A modifier node may not be attached to multiple components simultaneously" }
            // Fails for a holder no composition has attached, so an attached node always reaches its owner.
            holder.requireOwner()
            this.holder = holder
        }

        internal open fun reset() {
            check(isAttached) { "reset() called on a node that is not attached" }
            runReportingUncaught { onReset() }
        }

        internal fun markPropertyChange() {
            if (this is PropertyModifierNode) holder?.modifierState?.propertySlots()?.invalidate()
        }

        /** Marks the node detached once [runDetachLifecycle] has run, cancelling [coroutineScope]. */
        internal open fun detach() {
            check(isAttached) { "Cannot detach a node that is not attached" }
            val scope = demandState?.scope ?: resources as? NodeCoroutineScope
            try {
                scope?.cancel(ModifierNodeDetachedCancellationException())
            } finally {
                holder?.owner?.let { owner ->
                    owner.cancelAfterValidation(this)
                    owner.snapshotObserver.clear(this)
                    if (owner.diagnostics != null) owner.nodeInfos.remove(this)
                }
                markPropertyChange()
                val hadImplicitKeys = implicitKeys.isNotEmpty()
                resources = null
                lifecycleStarted = false
                val previousHolder = holder
                holder = null
                if (hadImplicitKeys) previousHolder?.invalidateDemandBelow()
            }
        }
    }

    private sealed interface NodeResources

    private class NodeCoroutineScope(
        override val coroutineContext: CoroutineContext,
    ) : NodeResources,
        CoroutineScope

    private class NodeDemandState(
        var scope: NodeCoroutineScope?,
    ) : NodeResources {
        var keys: List<ImplicitElementKey> = emptyList()

        val retainedResources: NodeResources? get() = if (keys.isNotEmpty()) this else scope

        companion object {
            fun of(resources: NodeResources?): NodeDemandState =
                resources as? NodeDemandState ?: NodeDemandState(resources as? NodeCoroutineScope)
        }
    }

    /**
     * The stateful counterpart of an [NodeElement], created once per slot and kept across recompositions.
     *
     * [onAttach] runs each time the node attaches, and the owning [NodeElement]'s [update][NodeElement.update]
     * follows it to push the latest data onto the node's fields. So a listener installed in [onAttach] is installed
     * before that `update` lands, and every field it reads needs an initial value to read until then.
     * [onDetach] runs when the element leaves the modifier, the node is released, deactivated or reused, or its
     * component moves into another composition, to restore a captured original or remove an installed listener.
     * A reused or deactivated node gets [onReset] first.
     *
     * Nodes run [onDetach] in reverse declaration order while the departing nodes are still attached.
     *
     * Implement [PropertyModifierNode] when the node sets a shared component property. See
     * `docs/MODIFIERS.md`.
     */
    public open class ComponentNode<T : Component> : Node() {
        /** Component nodes write their own component directly and opt into listener handoff where needed. */
        public override val shouldAutoInvalidate: Boolean get() = false

        /**
         * Runs [block], which writes onto the component where a listener of a caller may throw. A throw out of
         * [block] goes unchanged to the current thread's uncaught-exception handler and this function returns
         * normally, so the pass goes on applying.
         *
         * Keep the component's own checks outside [block], so their failures reach the caller.
         *
         * @param block performs the write.
         */
        @SwingComponentLibraryApi
        protected fun report(block: () -> Unit): Unit = runReportingUncaught(block)

        /**
         * The typed target, valid from [onAttach] until [onDetach]. Reading it outside that window -
         * before the node is attached, or after it has been detached - fails.
         */
        public val component: T
            get() {
                val holder = checkNotNull(holder) { "Node is not attached" }
                // A component node is created and attached only for a holder whose component is a T.
                @Suppress("UNCHECKED_CAST")
                return holder.component as T
            }
    }

    /**
     * A single unit of a [SwingModifier] chain: one property write or one installed listener, targeting
     * a component of type [T] and backed by a stateful [ComponentNode] of type [N].
     *
     * Implement this to expose an arbitrary Swing property or listener the library does not ship a
     * builder for (see `docs/MODIFIERS.md`). See [targetType] for how to declare the component
     * type the element targets; the node's [ComponentNode.component] arrives already typed [T].
     *
     * The element is immutable and throwaway: every pass builds a fresh one carrying the values declared
     * then. The [ComponentNode] is the long-lived side - [create]d once per slot, kept for as long as an
     * element of this type occupies it, and owning the mutable state (the captured original, the installed
     * listener) with its setup and teardown in [ComponentNode.onAttach]/[ComponentNode.onDetach]. An element
     * unequal to the one its slot holds costs one [update] call and nothing else: the node is not recreated
     * and a listener it installed is not reattached. So a callback written inline as a lambda is the intended
     * style and needs no `remember` - push it onto the node in [update] and have the node read it when the
     * event fires.
     *
     * [equals] and [hashCode] state each element's equality. An equal element in the same position keeps its
     * node. An unequal element of the same class updates the node. An element keeps its node when the class
     * at its matched position is the same, even after an earlier mismatch; any other element creates a new node.
     *
     * Compare a value structurally - a `data class` says that in one word - and compare anything the
     * node *registers* (a listener, a callback, a binding, a slot attachment) with
     * `===`, since such a field may carry an `equals` of its own under which two instances the node must
     * tell apart compare equal, leaving the node holding the one the composition replaced. An element
     * that carries nothing, and one whose write has to be redone whatever the declaration says, are
     * equal only to themselves - `this === other`. A freshly built instance is then unequal to the one
     * the slot holds and every pass applies it; an element declared as an `object` hands the slot the
     * same instance each pass, so it is applied once.
     */
    public abstract class NodeElement<T : Component, N : ComponentNode<T>> :
        Element,
        InspectableElement {
        /**
         * The component type this element targets. The node's [ComponentNode.component] arrives already typed
         * [T]; a node that is not a [T] is rejected at apply with a clear error. Use the most general
         * type the element needs: `Component::class.java` for a universal property,
         * `JComponent::class.java` for a `JComponent`-only one, a concrete widget class for a
         * widget-specific listener.
         */
        public abstract val targetType: Class<T>

        /**
         * Whether this kind accepts distinct declarations of one target in one modifier or one style.
         * Defaults to `true`. Bindings that hold a single value can refuse a second distinct declaration.
         */
        @SwingComponentLibraryApi
        public open val allowsRedeclaration: Boolean get() = true

        /**
         * What detaching this element puts back, [RestorePolicy.EverythingWritten] by default: every property its
         * writes landed on is written back through its setter. [RestorePolicy.DeclaredPropertyOnly] is for an
         * element whose write provokes a derivation it does not make: the property it declares is put back, and
         * what is derived from the write is left. [RestorePolicy.None] is for an element that installs content the
         * next content replaces, leaves the property to a derivation that answers afresh as it goes, or writes onto
         * a collaborator the component may have replaced since.
         * See [RestorePolicy] for what each undertakes.
         */
        public open val restores: RestorePolicy get() = RestorePolicy.EverythingWritten

        override val name: String get() = javaClass.simpleName

        /**
         * What this element declares, under the name each value is declared by. Read on demand and never
         * during an apply, so an element assembles it when asked rather than holding it.
         */
        override val declaredValues: Map<String, Any?> get() = emptyMap()

        /**
         * Whether this declaration needs a node. Core asks during modifier updates, without observing snapshot reads,
         * and reads ancestor nodes through the [NodeAttachScope] receiver. Equal elements must give the same answer
         * when their providers are unchanged. Include every other input in
         * equality and declare a new element when an input changes.
         *
         * A node whose declaration stops needing it detaches at once, as it does when the declaration is removed.
         * Core has already checked the component against [targetType] when it asks.
         */
        public open fun NodeAttachScope.needsNode(): Boolean = true

        /** Creates the stateful node when this declaration first needs one. */
        public abstract fun create(): N

        /**
         * Pushes this element's latest data onto [node] when it joins the modifier or receives an unequal element.
         *
         * @param node the node [create] returned for this slot, already attached and past
         *   [ComponentNode.onAttach], so [ComponentNode.component] is readable from here.
         */
        public abstract fun update(node: N)

        /** Pushes the element and reports whether the node's consumers need an update. */
        internal open fun updateAndInvalidate(node: N): Boolean {
            update(node)
            return node.shouldAutoInvalidate
        }

        /**
         * Refuses a declaration that replaces [previous], the element of the same [key] it follows in one chain,
         * where either disallows [redeclaration][allowsRedeclaration] and the two differ.
         *
         * @param previous the element this one replaces, or `null` where none precedes it.
         */
        internal fun requireRedeclarationAllowed(previous: NodeElement<*, *>?) {
            if (previous == null || (allowsRedeclaration && previous.allowsRedeclaration)) return
            check(this == previous) {
                "$name is declared twice on this component with different values; a component holds one: " +
                    "declare it once."
            }
        }

        abstract override fun equals(other: Any?): Boolean

        abstract override fun hashCode(): Int

        /**
         * Whether the slot this element occupies - [node] is the one it holds - can keep it for [next],
         * the element the pass being applied declares in its place, having first written onto [node]
         * whatever [next] declares that is read live rather than applied.
         *
         * Equality is the whole answer for an element that carries only values, and that is what this
         * does. An element that hands its node something read at event time rather than written onto it
         * overrides this to write the newer one there, and answers `true` for a slot whose registration
         * is unchanged; the walk that asked then leaves the node and the listener it installed alone.
         *
         * What is written belongs to [node] and to no other, so an element handed to two slots carries
         * nothing either of them can reach the other by.
         */
        internal open fun reuse(
            node: N,
            next: NodeElement<*, *>,
        ): Boolean = this == next

        final override fun <R> foldIn(
            initial: R,
            operation: (R, Element) -> R,
        ): R = operation(initial, this)
    }

    /** The empty modifier and the entry point for building modifiers. */
    public companion object : SwingModifier {
        override fun <R> foldIn(
            initial: R,
            operation: (R, Element) -> R,
        ): R = initial

        override infix fun then(other: SwingModifier): SwingModifier = other
    }
}

/**
 * Internal cons-cell joining two modifiers.
 *
 * Two cells are equal when both halves are, so a modifier rebuilt from equal parts equals the modifier
 * built on the previous composition and the whole apply is skipped.
 */
internal open class CombinedSwingModifier(
    internal val outer: SwingModifier,
    internal val inner: SwingModifier,
) : SwingModifier {
    override fun <R> foldIn(
        initial: R,
        operation: (R, SwingModifier.Element) -> R,
    ): R = inner.foldIn(outer.foldIn(initial, operation), operation)

    override fun equals(other: Any?): Boolean =
        other is CombinedSwingModifier && outer == other.outer && inner == other.inner

    override fun hashCode(): Int = outer.hashCode() + 31 * inner.hashCode()
}

/** Identifies one installed component node from its first write to its restore. */
internal class NodeInfo(
    override val component: Component,
    override var modifier: SwingModifier.Element,
) : ModifierInfo

/**
 * What a modifier declared last and the node each declaration carries, as `androidx.compose.ui.node.NodeChain.current`
 * holds them: one entry per declaration, in declaration order, with a `null` node where the declaration needs none.
 */
@Suppress("ArrayInDataClass") // Tables are never compared: a holder compares its declarations one by one.
@JvmInline
internal value class CurrentEntries private constructor(
    private val entries: Array<Any?>,
) {
    /** How many declarations the table holds. */
    val size: Int get() = entries.size / 2

    /** The declaration at [index]. */
    fun elementAt(index: Int): SwingModifier.Element = entries[2 * index] as SwingModifier.Element

    /** The node of the declaration at [index], or `null` where it needs none. */
    fun nodeAt(index: Int): SwingModifier.Node? = entries[2 * index + 1] as SwingModifier.Node?

    /** The index of [node], or -1 where the table holds no such node. */
    fun indexOf(node: SwingModifier.Node): Int {
        val at = entries.indexOfFirst { it === node }
        return if (at < 0) -1 else at / 2
    }

    /** The declaration [node] carries, or `null` where the table holds no such node. */
    fun elementOf(node: SwingModifier.Node): SwingModifier.Element? {
        val index = indexOf(node)
        return if (index < 0) null else elementAt(index)
    }

    /** Hands each node with its declaration to [block], in declaration order. */
    inline fun forEachNode(block: (SwingModifier.Element, SwingModifier.Node) -> Unit) {
        repeat(size) { index -> nodeAt(index)?.let { block(elementAt(index), it) } }
    }

    /** As [forEachNode], in reverse declaration order. */
    inline fun forEachNodeReversed(block: (SwingModifier.Element, SwingModifier.Node) -> Unit) {
        repeat(size) { step ->
            val index = size - 1 - step
            nodeAt(index)?.let { block(elementAt(index), it) }
        }
    }

    /** This table with the nodes [remove] accepts taken out and their declarations kept. */
    fun without(remove: (SwingModifier.Node) -> Boolean): CurrentEntries {
        val kept = entries.copyOf()
        repeat(size) { index ->
            val node = nodeAt(index)
            if (node != null && remove(node)) kept[2 * index + 1] = null
        }
        return CurrentEntries(kept)
    }

    companion object {
        /** The table of a modifier that declares nothing. */
        val Empty = CurrentEntries(emptyArray())

        /** The table holding [elements] and, at each, the node [nodeAt] gives for its index. */
        fun of(
            elements: List<SwingModifier.Element>,
            nodeAt: (Int) -> SwingModifier.Node?,
        ): CurrentEntries {
            if (elements.isEmpty()) return Empty
            val entries = arrayOfNulls<Any?>(2 * elements.size)
            elements.fastForEachIndexed { index, element ->
                entries[2 * index] = element
                entries[2 * index + 1] = nodeAt(index)
            }
            return CurrentEntries(entries)
        }
    }
}

/**
 * The diff state for one node's modifier: the elements applied last, and the buffers the modifier
 * being applied is partitioned into.
 *
 * Marked [InternalSwingUiApi]; it may change without notice in any release.
 */
@InternalSwingUiApi
public class SwingModifierState internal constructor() {
    /** Whether a provider of an implicit element changed since the demand of this node's declarations was checked. */
    internal var demandInvalidated: Boolean = false
        private set

    /** Records that a provider of an implicit element changed, until [markDemandChecked]. */
    internal fun markDemandInvalidated() {
        demandInvalidated = true
    }

    /** Records that the demand of this node's declarations was checked, so none is out of date. */
    internal fun markDemandChecked() {
        demandInvalidated = false
    }

    /** What this modifier declares and the node each declaration carries; shared while it declares nothing. */
    internal var current: CurrentEntries = CurrentEntries.Empty
        private set

    /**
     * Makes [elements] the declarations, each carrying the node [nodeAt] gives for its index.
     *
     * @param elements the declarations in order.
     * @param nodeAt the node of the declaration at an index, or `null` where it needs none.
     */
    internal fun updateFrom(
        elements: List<SwingModifier.Element>,
        nodeAt: (Int) -> SwingModifier.Node?,
    ) {
        current = CurrentEntries.of(elements, nodeAt)
    }

    /**
     * Drops the nodes [matches] accepts and keeps their declarations.
     *
     * @param matches whether a node is dropped.
     */
    internal fun removeNodes(matches: (SwingModifier.Node) -> Boolean) {
        current = current.without(matches)
    }

    /** Drops every declaration and node. */
    internal fun clearEntries() {
        current = CurrentEntries.Empty
    }

    /**
     * Records the declaration whose application completed.
     *
     * @param modifier the declaration that was applied.
     */
    internal fun adopt(modifier: SwingModifier) {
        declared = modifier
    }

    /**
     * Records application keys before diffing and reports whether they changed.
     *
     * @param keys the keys the modifier being applied ties its application to, or `null` where it declares none.
     */
    internal fun takeKeys(keys: List<Any?>?): Boolean {
        val changed = declaredKeys != keys
        declaredKeys = keys
        return changed
    }

    /**
     * The modifier last declared for this node, which the next pass compares its own declaration against. Every
     * pass that finishes replaces it with the modifier it declared, whether the walk wrote the slots in place or
     * the diff applied it. An update that throws leaves it as it was.
     * [org.jetbrains.compose.swing.node.SwingComponentNode.modifier] reads it.
     *
     * Reuse decides what reaches the component, not what is held: a slot that reuses its element writes
     * nothing, but it still takes the new instance, releasing everything the replaced one captured.
     *
     * A style resolution leaves it alone.
     */
    @Suppress("RememberedSwingModifier")
    // A demand update can replay the last successful declaration.
    internal var declared: SwingModifier = SwingModifier
        private set

    private var properties: StyleableProperties? = null

    /** Whether any node of the modifier is attached. */
    internal val hasAttachedNodes: Boolean get() = current.anyAttached()

    /**
     * Runs [block], resolves the property slots against [holder]'s component, runs [afterResolve], then [settleLayout],
     * and ends with [notifyDeclaredNodes]. The first failure of [block], of the resolution or of
     * [settleLayout] propagates. [afterResolve] runs only after [block] and the
     * resolution succeeded; [settleLayout] runs whether they did or not, so the parent is told of a delegate a failed
     * update left written.
     *
     * @param holder the component whose property slots are resolved.
     * @param changed whether the update changed the declared nodes without marking them, read once it has ended.
     * @param afterResolve runs once [block] and the resolution have succeeded.
     * @param settleLayout publishes what the delegates of [holder] declare to its parent.
     * @param block the update itself.
     */
    internal inline fun updateProperties(
        holder: SwingNodeHolder<*>,
        noinline changed: () -> Boolean = { false },
        crossinline afterResolve: () -> Unit = {},
        crossinline settleLayout: () -> Unit = { holder.declaration.delegated.settle() },
        crossinline block: () -> Unit,
    ) {
        // Outside a snapshot delivery, the update is itself the delivery the owner flushes after, so a request made
        // inside it waits for its end, inside an apply batch as well.
        val owner = holder.owner
        if (owner != null && !owner.snapshotObserver.isDelivering) {
            owner.deliverSnapshotChanges { runPropertyUpdate(holder, changed, afterResolve, settleLayout, block) }
        } else {
            runPropertyUpdate(holder, changed, afterResolve, settleLayout, block)
        }
    }

    internal val hasDirtyProperties: Boolean get() = properties?.isDirty == true

    internal fun propertySlots(): StyleableProperties = properties ?: StyleableProperties().also { properties = it }

    internal fun resolveProperties(holder: SwingNodeHolder<*>) {
        properties?.resolve(this, holder)
    }

    /**
     * The keys the modifier applied last tied its application to, `null` where it declared none - which
     * is what tells a modifier declaring no key apart from one declaring `null`.
     *
     * The next pass has to compare its own keys against these, and the modifier itself is what carries
     * them, so this is the list [declared] declares. It is written before the diff and [declared] after
     * it: a teardown that throws partway leaves the keys that reached it installed, and the pass that
     * follows tears down again rather than diffing onto records the last one abandoned. See
     * [org.jetbrains.compose.swing.modifier.key].
     */
    private var declaredKeys: List<Any?>? = null
}

/**
 * Applies [modifier] to this node, diffing against the modifier applied on the previous composition:
 * new elements are applied, persisting elements re-applied, and elements that disappeared are
 * [detached][SwingModifier.ComponentNode.onDetach] (restoring the value the component had before the modifier
 * first touched that property).
 *
 * Runs after the component's own `set`s, so a modifier can override what they wrote. A modifier
 * declaring what the one applied last declares is skipped whole - a listener callback the pass rebuilt
 * reaches the node that reads it without counting as a change - and in a modifier that did change, every
 * element ahead of the first write is skipped with it.
 *
 * A modifier carrying a placement - [org.jetbrains.compose.swing.modifier.layout.layoutConstraint] or a host
 * slot - declares where the node is attached in its parent, and this is the channel through which that
 * placement reaches the node: it is written onto the node here, before the applier attaches the
 * component. A modifier declaring both kinds of placement is refused here, since a parent holds a child by
 * one of the two.
 *
 * @param modifier the modifier the node declares; [SwingModifier] clears its chain.
 */
@PublishedApi
internal fun SwingNodeUpdater<out Component>.applyModifier(modifier: SwingModifier) {
    updater.set(modifier) { if (!usedUp) applyModifierDiff(it) }
}

/**
 * The property update [SwingModifierState.updateProperties] runs: [block], then the resolution, then [afterResolve],
 * then [settleLayout].
 */
internal inline fun SwingModifierState.runPropertyUpdate(
    holder: SwingNodeHolder<*>,
    noinline changed: () -> Boolean,
    crossinline afterResolve: () -> Unit,
    crossinline settleLayout: () -> Unit,
    crossinline block: () -> Unit,
) {
    val hadNodes = hasAttachedNodes
    val owner = holder.owner
    val batch = owner?.updateBatch
    val outerState = batch?.updatingState
    val outerChanged = batch?.nodesChangedIn
    val outerLayoutUpdated = batch?.layoutUpdatedIn
    batch?.enterUpdate(this)
    var completed = false
    try {
        val blockFailure = collectFailure(null, block)
        // A request raised before the resolution is the one it answers, even where it fails and leaves the retry to
        // the slots' own dirty mark; one raised while the slots resolved stays queued where the resolution fails.
        owner?.answerPropertyRequest(holder)
        val resolveFailure =
            collectFailure(null) {
                resolveProperties(holder)
                owner?.answerPropertyRequest(holder)
            }
        val afterFailure =
            if (blockFailure == null && resolveFailure == null) collectFailure(null, afterResolve) else null
        val settleFailure = collectFailure(null, settleLayout)
        (blockFailure ?: resolveFailure ?: afterFailure ?: settleFailure)?.let { throw it }
        completed = true
    } finally {
        val marked = batch?.exitUpdate(this, outerState, outerChanged, outerLayoutUpdated) == true
        if (marked || changed() || !completed) holder.notifyDeclaredNodes(hadNodes)
        owner?.diagnostics?.let { runReportingUncaught { it.afterModifierUpdate(holder.component) } }
    }
}

/**
 * Applies [modifier] and publishes changes to the holder's declared nodes and parent layout.
 */
internal fun SwingNodeHolder<*>.applyModifierDiff(modifier: SwingModifier) {
    val state = modifierState ?: SwingModifierState().also { modifierState = it }
    val incoming = partitionModifier(modifier, state)
    state.markDemandChecked()
    val batch = owner?.updateBatch
    val previousState = batch?.diffingState
    batch?.diffingState = state
    var changes = ModifierChanges.None
    var reset = false
    var layoutChanges = ModifierChanges.ParentLayoutNodesAddedOrRemoved + ModifierChanges.ParentLayoutUpdated
    state.updateProperties(
        this,
        changed = { reset || changes.needsDeclaredNodes },
        afterResolve = { state.adopt(modifier) },
    ) {
        try {
            val failure =
                collectFailure(null) {
                    if (state.takeKeys(incoming.keys)) {
                        reset = unwindComponentNodes(state)
                        state.resolveProperties(this)
                    }
                    changes = writeModifierNodes(incoming.elements)
                    layoutChanges = changes.parentLayoutChanges
                }
            val layoutFailure =
                collectFailure(null) {
                    declaration.applyComponentLayout(
                        incoming.resolved(),
                        incoming.parentLayoutElements,
                        layoutChanges,
                        state,
                        modifier,
                    )
                }
            (failure ?: layoutFailure)?.let { throw it }
        } finally {
            batch?.diffingState = previousState
        }
    }
}

/**
 * Folds [modifier] into a partition sized for the records of [state], checks its placement, and records the declared
 * slot on this holder.
 */
private fun SwingNodeHolder<*>.partitionModifier(
    modifier: SwingModifier,
    state: SwingModifierState,
): ModifierPartition {
    // Walk the modifier once, routing each entry to whatever reads it. The partition is the fold's
    // accumulator, so the walk carries its destinations rather than capturing them. It is sized for the records
    // installed, which a modifier changing its values rather than its shape declares again.
    val incoming = ModifierPartition(state.current.size)
    modifier.foldIn(incoming) { partition, element ->
        partition.take(element)
        partition
    }
    incoming.inherit(implicitDeclarations(incoming.elements), state.current)

    // A placement says where the node is attached rather than what its component looks like, so the walk
    // routes it here rather than into a slot, which is what keeps it away from the element diff it has no
    // node for. The walk has resolved parent declarations, folded their parent data, and retained the
    // non-data declarations a measuring parent interprets. A modifier declaring a slot with any parent
    // declaration is refused here.
    //
    // Writing it here puts it on the node before the applier reads it: an inserted node runs its update
    // changes between the applier's top-down and bottom-up passes, and the bottom-up pass is the one
    // that attaches the component. A modifier declaring no placement leaves nothing to take off and resets
    // the node to none; applyComponentLayout gates on equality, so an unchanged declaration writes nothing.
    // The declared host region is recorded rather than filled: the applier alone installs a component
    // into a region, and it moves one whose modifier declares a region other than the one it is in.
    val slot = incoming.slot
    val parentDeclarations = incoming.parentDeclarations
    checkOnePlacement(slot, parentDeclarations)
    checkDeclaredPlacement(slot, parentDeclarations)
    declaration.checkParentElementsAccepted(parentDeclarations)
    declaredSlot = slot?.declared()
    return incoming
}

/**
 * Detaches every node of the modifier, both the component nodes and the layout nodes its parent interprets,
 * and restores every modified property to the value captured before the modifier touched it. Invoked by
 * [SwingNodeHolder] on release, reuse and deactivate, so a node's modifier state never carries over to
 * content it no longer drives.
 *
 * The whole chain comes apart in phases: on reuse and deactivation ([reset] set) every node runs
 * [SwingModifier.Node.onReset], then every node runs [SwingModifier.Node.onDetach], and only then is any node
 * marked detached. A measuring parent that received a layout node is then declared to without them, with the parent
 * data it received and nothing merged or checked, and lays the component out anew unless it is being released. Each
 * of these steps is attempted even when an earlier one throws; the first failure reaches the caller, with the later
 * ones suppressed on it, once the holder carries no modifier state.
 *
 * @param reset whether the holder is being reused or deactivated rather than released.
 */
internal fun SwingNodeHolder<*>.resetModifierState(reset: Boolean = false) {
    val state = modifierState ?: return
    val hadNodes = state.hasAttachedNodes
    val unwinding = state.nodesInUnwindOrder()
    try {
        state.updateProperties(this, changed = { hadNodes }, settleLayout = {}) {
            try {
                runEveryStep(
                    { if (reset) unwinding.fastForEach { it.reset() } },
                    { unwinding.detachAll(this) },
                    { declaration.withdrawLayoutNodes()?.let { if (reset) it.revalidate() } },
                )
            } finally {
                state.clearEntries()
            }
        }
    } finally {
        modifierState = null
        declaration.delegated.clear()
    }
}

/**
 * Cheap to throw: a cancellation reaching every coroutine a detached node's [SwingModifier.Node.coroutineScope]
 * ran costs no stack trace, matching AndroidX's `PlatformOptimizedCancellationException`.
 */
internal class ModifierNodeDetachedCancellationException : CancellationException("The modifier node was detached") {
    override fun fillInStackTrace(): Throwable = this
}

/** Visits the attached node and its delegates in declaration order. */
internal fun SwingModifier.Node.visitInPlace(block: (SwingModifier.Node) -> Unit) {
    if (!isAttached) return
    block(this)
    if (this is DelegatingNode<*>) forEachImmediateDelegate { it.visitInPlace(block) }
}
