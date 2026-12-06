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

import androidx.compose.runtime.CompositionLocalMap
import androidx.compose.runtime.Stable
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.jetbrains.compose.swing.annotations.InternalSwingUiApi
import org.jetbrains.compose.swing.annotations.SwingComponentLibraryApi
import org.jetbrains.compose.swing.core.SwingCompositionDiagnostics
import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.core.runEveryStep
import org.jetbrains.compose.swing.core.watchRestore
import org.jetbrains.compose.swing.core.watchWrite
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.requireInheritableIsNotAdditive
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.DelegatingNode
import org.jetbrains.compose.swing.node.ImplicitElementKey
import org.jetbrains.compose.swing.node.ImplicitProviders
import org.jetbrains.compose.swing.node.ImplicitPublication
import org.jetbrains.compose.swing.node.InitialModifierLayoutPass
import org.jetbrains.compose.swing.node.LocalReadMode
import org.jetbrains.compose.swing.node.NodeDemandScope
import org.jetbrains.compose.swing.node.RetainedModifierLayoutPass
import org.jetbrains.compose.swing.node.SwingCompositionOwner
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.SwingNodeUpdater
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.awaitingAttachment
import org.jetbrains.compose.swing.node.detachDelegateLifecycles
import org.jetbrains.compose.swing.node.detachDelegates
import org.jetbrains.compose.swing.node.hasIdleRetiring
import org.jetbrains.compose.swing.node.observesLocals
import org.jetbrains.compose.swing.node.recheckDemand
import org.jetbrains.compose.swing.node.recheckDemandNow
import org.jetbrains.compose.swing.node.requireOwner
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.node.scheduleProviderSweep
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFilter
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component
import java.beans.PropertyChangeEvent
import java.util.Collections
import java.util.IdentityHashMap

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

    /** An entry that describes itself to a tool showing the modifier a component carries. */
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

    /**
     * Returns a modifier that applies this one and then [other] in declaration order.
     * The last non-[additive][NodeElement.additive] element of each [NodeElement.key] takes precedence.
     * Each [additive][NodeElement.additive] element keeps its own slot.
     *
     * @return the two applied in order; this modifier itself where [other] is the empty modifier.
     */
    public infix fun then(other: SwingModifier): SwingModifier =
        if (other === SwingModifier) this else CombinedSwingModifier(this, other)

    /**
     * A long-lived node a modifier entry is backed by, mirroring `androidx.compose.ui.Modifier.Node`.
     *
     * A node is attached to its component's composition before [onAttach] runs, and detached after
     * [onDetach] returns. [coroutineScope] and the capabilities bound to this type, such as
     * [observeReads][org.jetbrains.compose.swing.node.observeReads], are available only in between.
     *
     * Known sibling slots are marked attached before their first [onAttach] callback. Delegates join the chain
     * after their delegator supplies its declarations. Departing siblings stay attached through their [onDetach]
     * callbacks. A `key` change detaches and attaches again only the [ComponentNode]s.
     *
     * The library builds two families on it: [ComponentNode], which writes onto its component, and
     * [ParentLayoutNode][org.jetbrains.compose.swing.layout.ParentLayoutNode], which the parent's layout
     * manager interprets.
     */
    @Suppress("AbstractClassCanBeConcreteClass") // A node is always one of the library's families, never this base.
    public abstract class Node internal constructor() {
        private var scope: CoroutineScope? = null

        /** The node holder whose modifier this node is attached in, or `null` while it is not attached. */
        internal var holder: SwingNodeHolder<*>? = null
            private set

        internal open val delegatingNode: DelegatingNode<*>? get() = null

        internal open val affectsLayout: Boolean get() = false

        internal open fun markDeparture() = Unit

        /** Whether this node is attached to a composition. */
        public val isAttached: Boolean get() = holder != null

        /**
         * Whether an element update or composition-local refresh automatically invalidates the consumer
         * of this node's state.
         * A parent-layout node invalidates its measuring parent; a component node invalidates its component's
         * [DeclaredNodesListener]. `true` by default.
         *
         * A node returning `false` requests the invalidation its update or local refresh needs itself, such as
         * repainting its component. Structural changes still notify consumers regardless of this value.
         */
        public open val shouldAutoInvalidate: Boolean get() = true

        internal var localReadMode = LocalReadMode.Unread
        internal var needsLocalRefresh: Boolean = false

        /** Whether the component node reads a local outside observation, so a replaced local map refreshes it. */
        internal val refreshesOnLocalMap: Boolean
            get() = this is CompositionLocalConsumerModifierNode && localReadMode == LocalReadMode.Unobserved

        /** Whether such a map refreshes the parent-layout node: it read no observed local, or read unobserved. */
        internal val refreshesParentLayoutOnLocalMap: Boolean
            get() = this is CompositionLocalConsumerModifierNode && localReadMode != LocalReadMode.ObservedOnly

        /** Whether this node or a record it holds is refreshed by such a map. */
        internal open val holdsLocalConsumers: Boolean get() = refreshesParentLayoutOnLocalMap

        /** Whether this node holds attached delegates that a declared-nodes listener can receive. */
        internal open val holdsDeclaredNodes: Boolean get() = false

        /**
         * A scope that runs for as long as this node is attached, on the composition's own coroutine
         * context and frame clock. Created on first access and cancelled once [onDetach] returns.
         *
         * @throws IllegalStateException if this node is not attached.
         */
        public val coroutineScope: CoroutineScope
            get() {
                val context = requireOwner().coroutineContext
                return scope ?: CoroutineScope(context + Job(context[Job])).also { scope = it }
            }

        /**
         * Runs in modifier declaration order once the node is attached. Runs again only after [onDetach].
         * A component that moves into another composition detaches its nodes and attaches them again there; a move
         * within one composition runs neither.
         *
         * This callback can run before the current composition changes finish applying. Read composition locals in
         * the element's `update` or layout callbacks to follow those changes; see
         * [CompositionLocalConsumerModifierNode].
         *
         * On a move, a retained parent-layout node receives its replacement declaration before this callback.
         *
         * A throw propagates to the caller applying the modifier and fails the pass; the node is detached first.
         * A throw from [onDetach] during that detach is suppressed on it, not reported.
         */
        public open fun onAttach() {}

        /**
         * Runs in reverse declaration order when the entry leaves the modifier or the node is released,
         * deactivated or reused, while the nodes being detached are still attached.
         * It also runs when the component moves into another composition.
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
         * Visits the nodes of the modifier this node is attached in that hold a place in it: every [ComponentNode] of
         * an [additive][NodeElement.additive] element and every [ParentLayoutNode], including delegates at their
         * delegator's position. This node is among them if it is one of those. During any node's [onAttach],
         * [onDetach] or [onReset] on this component, every additive node of the chain is attached and visited,
         * including when another node makes the visit.
         * Visits nothing while this node is detached.
         *
         * @param block called with each node, in declaration order.
         */
        public fun visitDeclaredNodes(block: (Node) -> Unit) {
            holder?.visitDeclaredNodes(includeLifecycleNodes = true, block = block)
        }

        /**
         * Declares [key]'s element on the components below this node whose modifier has no element with its key.
         * Call on the Event Dispatch Thread while attached. Providing the same key again has no effect.
         *
         * Each eligible descendant receives one implicit declaration per key while any ancestor provides it, with
         * demand checked at occurrence zero and declarations applied after its own modifier in order from the farthest
         * provider to the nearest.
         * New descendants receive keys already in scope on their first modifier pass, and existing descendants
         * receive provider changes by the end of the apply batch.
         *
         * @param key the shared declaration to provide.
         */
        protected fun provideImplicitElement(key: ImplicitElementKey) {
            checkEventDispatchThread()
            val holder = checkNotNull(holder) { "Node is not attached" }
            val publications =
                holder.publications
                    ?: IdentityHashMap<SwingModifier.Node, ImplicitPublication>().also { holder.publications = it }
            publications.getOrPut(this) { ImplicitPublication() }.provide(holder, key)
        }

        /**
         * Stops providing [key]. Detach withdraws every key this node provides.
         * Call on the Event Dispatch Thread while attached.
         *
         * @param key the shared declaration to withdraw.
         */
        protected fun withdrawImplicitElement(key: ImplicitElementKey) {
            checkEventDispatchThread()
            val holder = checkNotNull(holder) { "Node is not attached" }
            holder.publications?.get(this)?.withdraw(holder, key)
        }

        internal val lifecycleState: SwingModifierState
            get() = checkNotNull(holder) { "Node is not attached" }.modifierState ?: SwingModifierState()

        internal fun requireOwner(): SwingCompositionOwner =
            checkNotNull(checkNotNull(holder) { "The modifier node is not attached" }.owner) {
                "The modifier node is not attached"
            }

        /**
         * Marks the node attached in the modifier of [holder], and so to its composition, without running
         * [onAttach]; [runAttachLifecycle] follows.
         */
        internal fun attach(holder: SwingNodeHolder<*>) {
            check(!isAttached) { "A modifier node may not be attached to multiple components simultaneously" }
            // Fails for a holder no composition has attached, so an attached node always reaches its owner.
            val owner = holder.requireOwner()
            this.holder = holder
            if (this is TraversableNode) {
                owner.traversableNodeCount++
            }
        }

        internal open fun runAttachLifecycle() {
            check(isAttached) { "attach(holder) must run before runAttachLifecycle()" }
            lifecycleState.runLifecycleCallback { onAttach() }
        }

        /** Marks the node detached once [NodeRecord.runDetachLifecycle] has run, cancelling [coroutineScope]. */
        internal fun detach() {
            val attachedHolder = checkNotNull(holder) { "Cannot detach a node that is not attached" }
            if (affectsLayout || delegatingNode?.declarations?.hasLayout == true) {
                holder?.declaration?.markLayoutDirty()
            }
            try {
                runEveryStep(
                    { delegatingNode?.detachDelegates() },
                    { scope?.cancel(ModifierNodeDetachedCancellationException()) },
                )
            } finally {
                attachedHolder.owner?.let { owner ->
                    owner.cancelAfterValidation(this)
                    owner.snapshotObserver.clear(this)
                    if (this is TraversableNode) {
                        owner.traversableNodeCount--
                    }
                }
                scope = null
                localReadMode = LocalReadMode.Unread
                needsLocalRefresh = false
                markDeparture()
                holder = null
                val publications = attachedHolder.publications
                val publication = publications?.remove(this)
                if (publications != null && publications.isEmpty()) attachedHolder.publications = null
                publication?.detach(attachedHolder)
                attachedHolder.drainProviderChanges()
            }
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
     * The modifier checks all targets before creating nodes, and creates every new node before the first
     * [onAttach]. Attachment, the first update of each node, and reset follow declaration order. Detachment
     * and release follow reverse declaration order. During lifecycle callbacks, [visitDeclaredNodes] sees the
     * whole attached modifier chain, including departing nodes during [onDetach].
     * Departing nodes detach before the incoming declarations apply. If attachment or update throws, the
     * declarations before the failure stay applied.
     * A modifier node that completes [onAttach] stays attached if its first [update][NodeElement.update] throws
     * and receives [onDetach] once when that attachment ends.
     *
     * Subclass this to back a custom [NodeElement]: capture the property's original in a field in
     * [onAttach], write the new value in `update`, and restore it in [onDetach]. Use [declareProperties] for
     * descriptor-backed properties that the modifier should write and restore. See `docs/MODIFIERS.md`.
     */
    public open class ComponentNode<T : Component> : Node() {
        /** Component nodes write their own component directly and opt into listener handoff where needed. */
        public override val shouldAutoInvalidate: Boolean get() = false

        /**
         * Returns whether [event] warrants replaying this node's current declaration.
         *
         * Called for bean properties named by [NodeElement.rewriteOn] when declaration order permits a replay. The
         * default accepts every such event. Returning false leaves the component as it stands.
         *
         * Inspect the event without changing the component. Returning true lets the modifier runtime update this
         * node and reapply later overlapping declarations.
         */
        @SwingComponentLibraryApi
        public open fun shouldRewrite(event: PropertyChangeEvent): Boolean = true

        internal var propertyDeclarations: StyleableProperties? = null

        /**
         * Declares the properties this node writes, in order, replacing its previous list.
         *
         * Each property follows the rules of `property(...)` at this node's position in the modifier.
         * Replay within the list starts at the first changed, moved, added, or removed entry, or at an earlier
         * writer holding a released property. A callback replacement replays later modifier records whose
         * declarations overlap the properties written or released during the replacement.
         * When a delegating node replaces properties and delegates in one update, departing delegates detach first,
         * the property list is reconciled second, and retained and entering delegates apply last.
         * A call from a synchronous listener during this node's replacement takes effect after that
         * replacement finishes. Multiple nested calls take effect in call order. During event replay,
         * their writes and releases also determine which later declarations replay.
         * Call on the Event Dispatch Thread while attached. A repeated name or unsupported component
         * causes an [IllegalArgumentException].
         *
         * Releasing entries can reassert earlier declarations outside this list. Return an empty set from
         * [NodeElement.heldProperties] when this list accounts for every property write.
         *
         * @param properties the declarations in write order.
         */
        protected fun declareProperties(properties: List<ComponentProperty<*>>) {
            checkEventDispatchThread()
            val holder = checkNotNull(holder) { "Node is not attached" }
            val state = checkNotNull(holder.modifierState)
            val table = propertyDeclarations ?: StyleableProperties(this).also { propertyDeclarations = it }
            val elements = properties.toElements(component, table.entries)
            DeclaredPropertyUpdate.withTable(table) { update ->
                val declarations = delegatingNode?.declarations
                if (declarations?.collecting == true) {
                    declarations.stage(update.stage(elements))
                } else {
                    val inPass = state.isDiffing(holder) || update.isUpdating
                    val callbacks = if (inPass) null else CallbackPropertyWrites(state, this)
                    update.declare(elements, callbacks)
                }
            }
        }

        /**
         * Returns the value of the nearest earlier bean-property declaration of [descriptor]'s name,
         * or the original bean value.
         * During [NodeElement.update], the lookup follows the incoming modifier order.
         *
         * For a custom direct writer, reads [NodeElement.declaredValues] by property name. Returns null when
         * the value is null or the nearest writer supplies no value for the name, as with a companion property.
         * When reading the original, returns null if a custom direct writer at this node or later holds the property.
         * Call on the Event Dispatch Thread while attached.
         *
         * @param descriptor the handle for the property to read.
         */
        protected fun <V> propertyValueBelow(descriptor: ComponentPropertyDescriptor<*, V>): V? {
            checkEventDispatchThread()
            return PropertyLookup(this, descriptor).read()
        }

        /**
         * Whether this node has no work left now that its element no longer [needs a node][NodeElement.needsNode],
         * such as an exit animation. Core reads it when `needsNode` returns `false` and after each [idle] call, and
         * removes the node once it is `true`. Defaults to `true`, so a node whose element stopped needing it is
         * removed right after its last update.
         */
        protected open val isIdle: Boolean get() = true

        /** [isIdle], for core. */
        internal val idleNow: Boolean get() = isIdle

        /**
         * Tells core this node became [idle][isIdle], so a node its element no longer needs can be removed.
         * Call on the Event Dispatch Thread. Does nothing while the node is detached.
         */
        protected fun idle() {
            checkEventDispatchThread()
            holder?.recheckDemandNow()
        }

        /** What the element declared through [NodeElement.overwrites] and [NodeElement.rewriteOn], while attached. */
        internal var declared: DeclaredOverwrites<T>? = null

        internal override fun runAttachLifecycle() {
            val declaration = declared
            declaration?.capture()
            holder?.declaration?.flushLayout()
            super.runAttachLifecycle()
            declaration?.listen()
        }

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
                // ComponentNodeRecord.mark attaches this node only to a holder whose component is a T.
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
     * A **property** element (the default) writes a component property. A **subscription** element
     * registers a listener, as `onFocus` does. See [additive] and [key] for how each kind is
     * matched across recompositions.
     *
     * [equals] and [hashCode] define when an incoming element can reuse its node without an [update].
     * When a property writer changes, moves, joins, or leaves the chain, every later writer updates in
     * declaration order, including additive writers. An element is a writer for that pass if it has
     * [heldProperties], its node declares properties with [ComponentNode.declareProperties], or one of its
     * delegates writes properties. The declaration counts if it writes a property before or after the change.
     * Replay starts at the changed position, or at the first earlier writer that holds a released name.
     * Each replayed writer applies its direct writes and its whole property list. A list-only writer replays
     * its entries without calling [update] on its equal element.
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
         * Identifies the property this element owns. Defaults to the element's runtime class, so each
         * element type is its own identity; override only when distinct instances of the same type must
         * be independent slots (e.g. a client property keyed by its property key). Ignored when
         * [additive] is `true`. Additive elements match by occurrence among elements of their class.
         * Elements that [repeat][repeats] count occurrences by key and reuse a node of the same element class.
         */
        public open val key: Any get() = javaClass

        /**
         * Whether this element accumulates rather than replaces. `false` (the default) makes it a
         * keyed, last-wins **property** slot - correct for a value like a color or a border. `true`
         * keeps every occurrence in declaration order. This lets two applications of a listener builder
         * both install and fire.
         */
        public open val additive: Boolean get() = false

        /**
         * Whether this element matches other non-additive, repeating elements with this [key] by occurrence.
         * Its zero-based occurrence counts earlier non-additive, repeating declarations of the same key that
         * remain after key resolution, including those that need no node. Each occurrence holds at most one node.
         * Removing the first of two leaves the second to the node the first held, which is updated only when the
         * element differs, and the node of the last occurrence leaves. `false` by default. Ignored when [additive]
         * is `true`.
         */
        public open val repeats: Boolean get() = false

        /**
         * Whether this element needs a node. The default is `true`. Keep the check free of side effects.
         *
         * Core checks demand before applying a new or unequal declaration. It may also check when another element
         * in the same modifier changes. A move triggers a recheck only when the modifier providers in scope change.
         *
         * For equal declarations at the same occurrence, keep the answer stable until Core rechecks after an
         * inherited context change or an ancestor's call to
         * [invalidateBelow][org.jetbrains.compose.swing.node.invalidateBelow].
         * Pass other changing inputs, including facts about the Swing parent, as declaration values included in
         * element equality. Snapshot reads in this check are unobserved.
         *
         * When [needsNode] returns `false`, the declaration has no node unless it already holds one. A held node
         * receives one final [update] and stays until it is [idle][ComponentNode.isIdle].
         * If the same occurrence needs its node again before then, it keeps it.
         * Core checks demand again when a retiring node becomes idle.
         *
         * Throw if the declaration is invalid for [NodeDemandScope.component], even if it would need no node.
         * When providers change, a failing demand check is reported and independent components continue to reconcile.
         *
         * @param scope this element's component, occurrence, and ancestor lookups.
         */
        public open fun needsNode(scope: NodeDemandScope): Boolean = true

        /**
         * Whether a later keyed declaration may replace an earlier, different declaration with the same [key].
         * Defaults to `true`.
         *
         * Direct elements of one modifier chain are checked together. Declarations collected by one styleable block
         * are also checked together. Within either group, equal elements coalesce. If two elements differ and either
         * disallows redeclaration, the second declaration throws [IllegalStateException].
         *
         * Across the chain and a styleable block, or across separate styleable blocks, the later declaration in
         * modifier order wins. `runComposeSwingTest` reports such a conflict once the pass settles.
         *
         * A declaration may change value on a later recomposition. Ignored when [additive] is `true`.
         */
        @SwingComponentLibraryApi
        public open val allowsRedeclaration: Boolean get() = true

        /**
         * The properties this element's write lands on that no declaration of them names, besides the one
         * [name] names. Each is captured before [ComponentNode.onAttach] and put back after
         * [ComponentNode.onDetach], and the original is shared by property name with every other declaration
         * of the same name in the chain, so the last restore leaves the value the component came with.
         *
         * Read once, when the node attaches; a later element handed to the same slot does not change it.
         */
        @SwingComponentLibraryApi
        public open val overwrites: List<ComponentPropertyDescriptor<T, *>> get() = emptyList()

        /**
         * The bean properties whose announced change means something other than this element overwrote what it
         * declared, such as a look and feel installing its own value. While the node is attached, a change of
         * any of them runs [update] again with the element last declared, and then writes again the later
         * declarations of the chain that hold a property this element holds ([heldProperties]) or overwrites
         * ([overwrites]), or one that a declaration so written holds, so they keep precedence. A later declaration
         * holding none of those is not written, so a value changed from outside stays; a style writes again only
         * its own entries that qualify.
         *
         * An element that declares any is ordered with the others that do: an earlier declaration does not
         * answer a change a later declaration's write announced, and every [update] and
         * [ComponentNode.onDetach] of this element is part of that order. The node is retained, so it tells a
         * first [update] from a replay by its own state.
         *
         * Read once, when the node attaches; a later element handed to the same slot does not change it. The node
         * filters these changes by payload through [ComponentNode.shouldRewrite].
         */
        @SwingComponentLibraryApi
        public open val rewriteOn: List<String> get() = emptyList()

        /**
         * What detaching this element puts back, [RestorePolicy.EverythingWritten] by default. See
         * [RestorePolicy] for what each undertakes.
         */
        public open val restores: RestorePolicy get() = RestorePolicy.EverythingWritten

        /**
         * [key] is what tells one slot from another, so two elements sharing a name still occupy their own
         * slots and neither replaces the other.
         */
        override val name: String get() = javaClass.simpleName

        /**
         * The properties this element goes on holding while it is installed: the one [name] names, and every
         * other its own write lands on. Defaults to [name] alone. Return an empty set for an element
         * that writes no component property.
         *
         * A property named here is held whether or not a write of this element's moves it: a coarse
         * declaration re-writing the value already installed holds it the same as one that changes it.
         * That is what tells a watching check the properties no read around the write can reveal.
         */
        public open val heldProperties: Set<String> get() = setOf(name)

        /**
         * What this element declares, under the name each value is declared by. For direct property writes,
         * values keyed by [heldProperties] use the property's value type so a later node can read them
         * through [ComponentNode.propertyValueBelow].
         */
        override val declaredValues: Map<String, Any?> get() = emptyMap()

        internal open fun declaredPropertyValue(name: String) = declaredValues[name]

        internal open val isClientProperty: Boolean get() = false

        internal open val liveCallback: Boolean get() = false

        /** Creates the stateful node. Called once per slot, when the element first enters the modifier. */
        public abstract fun create(): N

        /**
         * Pushes this element's latest data onto [node]. Called on add, on a modifier change that hands
         * this slot an element unequal to the one it holds, or when an earlier change requires a property
         * it holds to be written again.
         *
         * @param node the node [create] returned for this slot, already attached and past
         *   [ComponentNode.onAttach], so [ComponentNode.component] is readable from here.
         */
        public abstract fun update(node: N)

        /**
         * [update]s [node], where [mode] determines whether earlier declarations require rewriting,
         * and returns whether the write automatically invalidates its consumer. The default returns
         * [node]'s [shouldAutoInvalidate][SwingModifier.Node.shouldAutoInvalidate] value. An element whose node
         * owns records writes each of them again instead of reusing equal elements under [WriteMode.RewriteEqual].
         *
         * @param node the node [create] returned for this element, already attached.
         * @param mode whether equal declarations may be reused or must be written again.
         */
        internal open fun update(
            node: N,
            mode: WriteMode,
        ): Boolean {
            update(node)
            return node.shouldAutoInvalidate
        }

        /**
         * Validates [previous], the element this one replaces in the same partition under its key, or `null` where
         * none precedes it. Throws where the two cannot share a component. Accepts any predecessor by default.
         *
         * @param previous the element this one replaces, or `null` where none precedes it.
         */
        internal open fun checkPreviousDeclaration(previous: SwingModifier.Element?) = Unit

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
        this === other || (other is CombinedSwingModifier && outer == other.outer && inner == other.inner)

    override fun hashCode(): Int = outer.hashCode() + 31 * inner.hashCode()
}

/** The key the record of this element is held under: `null` where additive, the element key otherwise. */
internal val SwingModifier.NodeElement<*, *>.recordKey: Any?
    get() = if (additive) null else key

/** Whether the record of this element is one occurrence of a repeating element. */
internal val SwingModifier.NodeElement<*, *>.recordRepeated: Boolean
    get() = repeats && !additive

/** Whether [record], by its key, is of the same slot as this element, ignoring which occurrence it holds. */
internal fun SwingModifier.NodeElement<*, *>.sharesSlotWith(record: NodeRecord<*, *>): Boolean =
    record.key == recordKey && record.repeated == recordRepeated

/** Retains a modifier slot's node and declaration until permanent removal. */
internal open class RetainedNodeRecord<N : SwingModifier.Node, E : SwingModifier.Element>(
    /** The retained node, cleared after permanent removal. */
    private var retainedNode: N?,
    /** The retained declaration, cleared after permanent removal. */
    private var retainedElement: E?,
) {
    /** Whether the retained node still occupies an attached lifecycle window. */
    val isAttached: Boolean get() = retainedNode?.isAttached == true

    /** Whether the node is marked attached and still owes its attach callback. */
    var pendingAttach: Boolean = false
        protected set

    fun markAttachment(holder: SwingNodeHolder<*>) {
        node.attach(holder)
        pendingAttach = true
    }

    fun reset() {
        val node = node
        check(node.isAttached) { "reset() called on a node that is not attached" }
        node.lifecycleState.runLifecycleCallback {
            node.delegatingNode?.records?.fastForEach { if (it.isAttached) it.reset() }
            runReportingUncaught { node.onReset() }
        }
    }

    /** The node retained by a standing record. */
    val node: N get() = checkNotNull(retainedNode)

    val nodeOrNull: N? get() = retainedNode

    /** The declaration retained by a standing record. */
    var element: E
        get() = checkNotNull(retainedElement)
        protected set(value) {
            retainedElement = value
        }

    /** Releases the removed record's node and declaration. */
    fun clear() {
        retainedNode?.delegatingNode?.declarations?.clear()
        retainedNode = null
        retainedElement = null
    }
}

/**
 * Mutable per-slot state held by the node holder across recompositions: one slot's node and the element
 * currently occupying it.
 *
 * The node hosts only elements of the exact class of the one it holds, as AndroidX reuses a node only for an
 * element of the same class; [canUpdate] checks that, so an update's narrowing is a verified [Class.cast].
 */
internal abstract class NodeRecord<N : SwingModifier.Node, E : SwingModifier.Element>(
    node: N?,
    element: E?,
    /** The key of the keyed record, or null for a positional record. */
    val key: Any?,
    /** The node declaring this record, or null for the outer modifier. */
    val declaringNode: SwingModifier.Node?,
    /** Whether the record is one occurrence of a repeating element, which [key] is shared by. */
    val repeated: Boolean = false,
) : RetainedNodeRecord<N, E>(node, element) {
    /** Whether this record stands in the declaration chain. */
    var isStanding: Boolean = false

    /** The existing node family used for matching and lifecycle ordering. */
    abstract val nodeType: ModifierNodeType<*>

    open val demanded: Boolean get() = true

    open val askedByScope: Boolean get() = false

    /** Properties this record releases when it leaves its declaring node. */
    open val heldProperties: Set<String> get() = emptySet()

    /** Whether this record writes component properties. */
    open val writesProperties: Boolean get() = false

    /** Whether this record owes an element update, including after a write threw. */
    var needsUpdate: Boolean = false

    /**
     * Reports the consumers affected by an update of this record.
     *
     * @param holder the holder whose consumers are affected.
     * @param invalidates whether the update automatically invalidates its consumer.
     */
    abstract fun updateChanges(
        holder: SwingNodeHolder<*>,
        invalidates: Boolean,
    ): ModifierChanges

    /** Whether this record is standing for [declaringNode] and, unless [nodeType] is null, in that family. */
    fun isStandingFor(
        nodeType: ModifierNodeType<*>?,
        declaringNode: SwingModifier.Node?,
    ): Boolean = isStanding && this.declaringNode === declaringNode && (nodeType == null || this.nodeType === nodeType)

    /**
     * Runs the committed record's attach callback and its first write. A retained layout node with a replacement
     * receives it before its destination callback. If `onAttach` throws, withdraws the record and detaches the node.
     * If the write throws after attachment, keeps the record so the next pass can retry it.
     * Returns whether the write automatically invalidates its consumer.
     *
     * @param state owns the record and withdraws it if the node's `onAttach` throws.
     * @param diagnostics where a failing callback is reported, or `null` for none.
     * @param replay carries the forward walk's "later writers must replay" state, or `null` for none.
     * @param updateBeforeAttach whether the node receives its replacement element before `onAttach`.
     * @param propertyReplay the property writes a style event replays through this record, or `null` for none.
     */
    open fun runAttachLifecycle(
        state: SwingModifierState,
        diagnostics: SwingCompositionDiagnostics?,
        replay: WriterReplay? = null,
        updateBeforeAttach: Boolean = false,
        propertyReplay: PropertyReplay? = null,
    ): Boolean {
        check(isStanding && pendingAttach) { "Commit the attachment slot before running its lifecycle" }
        val updated =
            updateBeforeAttach && updateTo(element, null, WriteMode.ReuseEqual, replay, propertyReplay)
        pendingAttach = false
        // Re-throws every exception after withdrawing the record and detaching the node; catching Throwable ensures
        // errors during attach are unwound rather than leaving a half-attached node in the chain.
        try {
            node.runAttachLifecycle()
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            state.records?.withdraw(this)
            // The caller gets the attach failure, so a throw from the rollback is suppressed on it, not reported.
            val node = node
            runEveryStep(
                { collectFailure(failure) { detach(diagnostics, reportCallbackFailure = false) } },
                {
                    state.records?.clear(ComponentNodeType, node)
                    state.records?.clear(ParentLayoutNodeType, node)
                    state.records?.remove(this)
                    declaringNode?.delegatingNode?.declarations?.removeFailedRecord(this)
                    clear()
                },
            )
            throw failure
        }
        return if (updateBeforeAttach) {
            updated
        } else {
            updateTo(element, null, WriteMode.ReuseEqual, replay, propertyReplay)
        }
    }

    /**
     * Runs the node's [SwingModifier.Node.onDetach]; a throw is reported unless [reportCallbackFailure] is false.
     *
     * @param diagnostics where a failing callback is reported, or `null` for none.
     * @param reportCallbackFailure whether a throw from `onDetach` is reported instead of propagating.
     */
    open fun runDetachLifecycle(
        diagnostics: SwingCompositionDiagnostics?,
        reportCallbackFailure: Boolean = true,
    ): Unit = node.lifecycleState.detachNode(node, reportCallbackFailure)

    /**
     * Runs the node's [SwingModifier.Node.onDetach] and marks the node detached, even when the first fails. The first
     * failure propagates, with the later one suppressed on it. A throw from `onDetach` is reported unless
     * [reportCallbackFailure] is false, in which case it propagates.
     *
     * @param diagnostics where a failing callback is reported, or `null` for none.
     * @param reportCallbackFailure whether a throw from `onDetach` is reported instead of propagating.
     */
    open fun detach(
        diagnostics: SwingCompositionDiagnostics?,
        reportCallbackFailure: Boolean = true,
    ): Unit = runEveryStep({ runDetachLifecycle(diagnostics, reportCallbackFailure) }, node::detach)

    /**
     * Updates the record to [element] and writes it against its node's component whatever the record already carries.
     * Only call when [canUpdate] holds. [mode] controls reuse and rewriting; see [refresh].
     *
     * @param element the declaration the record holds from now on.
     * @param diagnostics where a failing write is reported, or `null` for none.
     * @param mode whether equal declarations may be reused or must be written again.
     * @param replay carries the forward walk's "later writers must replay" state, or `null` for none.
     * @param propertyReplay the property writes a style event replays through this record, or `null` for none.
     */
    fun updateTo(
        element: SwingModifier.Element,
        diagnostics: SwingCompositionDiagnostics?,
        mode: WriteMode,
        replay: WriterReplay? = null,
        propertyReplay: PropertyReplay? = null,
    ): Boolean {
        this.element = this.element.javaClass.cast(element)
        needsUpdate = true
        val invalidates = refresh(checkNotNull(node.holder).component, diagnostics, mode, replay, propertyReplay)
        needsUpdate = false
        return invalidates
    }

    fun attachTo(
        incoming: SwingModifier.Element,
        state: SwingModifierState,
        diagnostics: SwingCompositionDiagnostics?,
        replay: WriterReplay?,
        propertyReplay: PropertyReplay?,
    ): Boolean {
        val replacedLayout = replacesLayout(incoming)
        element = element.javaClass.cast(incoming)
        return runAttachLifecycle(state, diagnostics, replay, replacedLayout, propertyReplay)
    }

    protected open fun replacesLayout(incoming: SwingModifier.Element): Boolean = false

    /**
     * Whether this record can keep the element it holds for [incoming], the element the pass being applied
     * declares in its place - having handed the node whatever [incoming] carries as read, not applied. See
     * [SwingModifier.NodeElement.reuse].
     *
     * Where it can, [incoming] becomes the element the record holds. Nothing is written - it declares what
     * the one held did - but the element the last diff installed is released, and with it everything the
     * callbacks it carries capture.
     *
     * @param incoming the declaration the pass being applied declares in this record's place.
     */
    abstract fun reuse(incoming: SwingModifier.Element): Boolean

    open fun reuseDuringRewrite(incoming: SwingModifier.Element): Boolean = false

    /**
     * Pushes the retained declaration onto the node under [mode]'s ordering policy.
     *
     * @param target the component the declaration is written against.
     * @param diagnostics where a failing write is reported, or `null` for none.
     * @param mode whether equal declarations may be reused or must be written again.
     * @param replay carries the forward walk's "later writers must replay" state, or `null` for none.
     * @param propertyReplay the property writes a style event replays through this record, or `null` for none.
     */
    abstract fun refresh(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
        mode: WriteMode,
        replay: WriterReplay? = null,
        propertyReplay: PropertyReplay? = null,
    ): Boolean

    companion object {
        /**
         * Whether [record]'s node was created for the exact class of [element].
         *
         * @param record the record whose node is checked.
         * @param element the declaration the record would hold.
         */
        fun canUpdate(
            record: NodeRecord<*, *>,
            element: SwingModifier.Element,
        ): Boolean = element.javaClass === record.element.javaClass

        /**
         * Creates and marks attached the node of [element], an entry of [ModifierPartition.elements].
         *
         * @param element the declaration the new record holds.
         * @param holder the holder whose component the node targets.
         * @param declaringNode the node declaring the record, or `null` for the outer modifier.
         */
        fun mark(
            element: SwingModifier.Element,
            holder: SwingNodeHolder<*>,
            declaringNode: SwingModifier.Node? = null,
        ): NodeRecord<*, *> =
            when (element) {
                is SwingModifier.NodeElement<*, *> -> {
                    ComponentNodeRecord.mark(element, holder, element.recordKey, declaringNode, element.recordRepeated)
                }

                else -> {
                    ParentLayoutNodeRecord.mark(
                        element as ParentLayoutNodeElement<*>,
                        holder,
                        declaringNode = declaringNode,
                    )
                }
            }
    }
}

/**
 * The record of a [SwingModifier.NodeElement], whose node writes onto the component: the target is injected before
 * the node attaches and checked again on every write, and the composition's diagnostics watch each write and
 * restore.
 */
internal class ComponentNodeRecord<T : Component, N : SwingModifier.ComponentNode<T>>(
    node: N,
    element: SwingModifier.NodeElement<T, N>,
    /** The keyed identity, or null for a positional modifier record. */
    key: Any? = null,
    /** The declaring node, or null for the outer modifier. */
    declaringNode: SwingModifier.Node? = null,
    /** Whether the record is one occurrence of a repeating element. */
    repeated: Boolean = false,
) : NodeRecord<N, SwingModifier.NodeElement<T, N>>(node, element, key, declaringNode, repeated),
    ModifierInfo {
    override val component: Component get() = node.component

    override val modifier: SwingModifier.NodeElement<*, *> get() = element

    /** The family used by the shared store for this record. */
    override val nodeType: ModifierNodeType<*> get() = ComponentNodeType

    /**
     * Whether the element holding this record last answered that it needs a node. A record whose element no longer
     * does stays until its node is idle.
     */
    override var demanded: Boolean = true

    /** Whether the last demand answer read the component or its ancestors. */
    override var askedByScope: Boolean = false

    /** The occurrence among the elements of its key that the element holding this record last ran at. */
    var occurrence: Int = 0

    /** Properties held directly by the element, including its companions. */
    val elementHeldProperties: Set<String>
        get() {
            val held = element.heldProperties
            val overwrites = element.overwrites
            return if (overwrites.isEmpty()) held else overwrites.mapTo(HashSet(held)) { it.name }
        }

    override val heldProperties: Set<String>
        get() {
            val elementProperties = elementHeldProperties
            val properties = node.propertyDeclarations?.heldProperties ?: return elementProperties
            return if (elementProperties.isEmpty()) properties else elementProperties + properties
        }

    override val writesProperties: Boolean
        get() = element.writesComponentProperties || managesPropertyList

    override fun updateChanges(
        holder: SwingNodeHolder<*>,
        invalidates: Boolean,
    ): ModifierChanges =
        if (invalidates && (key == null || node.delegatingNode != null)) {
            ModifierChanges.ListenerNeedsUpdatedNodes
        } else {
            ModifierChanges.None
        }

    override fun runAttachLifecycle(
        state: SwingModifierState,
        diagnostics: SwingCompositionDiagnostics?,
        replay: WriterReplay?,
        updateBeforeAttach: Boolean,
        propertyReplay: PropertyReplay?,
    ): Boolean {
        var invalidates = false
        val rewriteOn = element.rewriteOn
        if (element.overwrites.isNotEmpty() || rewriteOn.isNotEmpty()) {
            node.declared =
                DeclaredOverwrites(node, state, element.overwrites, rewriteOn, element.heldProperties)
        }
        var completed = false
        try {
            diagnostics.watchWrite(this) {
                val delegator = node.delegatingNode
                invalidates =
                    if (delegator == null) {
                        super.runAttachLifecycle(state, diagnostics, replay, updateBeforeAttach, propertyReplay)
                    } else {
                        delegator.declarations.collect {
                            super.runAttachLifecycle(state, diagnostics, replay, updateBeforeAttach, propertyReplay)
                        }
                    }
            }
            completed = true
        } finally {
            // The inner update clears the flag before the delegates apply; a failure there leaves the update owed.
            if (!completed && isStanding) needsUpdate = true
        }
        return invalidates
    }

    /** Runs the node's [SwingModifier.Node.onDetach], while the target is still injected. */
    override fun runDetachLifecycle(
        diagnostics: SwingCompositionDiagnostics?,
        reportCallbackFailure: Boolean,
    ): Unit =
        // A node restores its captured original through component.
        diagnostics.watchRestore(this) {
            val declaration = node.declared
            node.declared = null
            runEveryStep(
                { node.delegatingNode?.detachDelegateLifecycles(diagnostics, reportCallbackFailure) },
                {
                    if (declaration == null) {
                        node.lifecycleState.detachNode(node, reportCallbackFailure)
                    } else {
                        declaration.detach(reportCallbackFailure)
                    }
                },
                {
                    val properties = node.propertyDeclarations
                    node.propertyDeclarations = null
                    if (reportCallbackFailure) {
                        runReportingUncaught { properties?.detach() }
                    } else {
                        properties?.detach()
                    }
                },
            )
        }

    override fun reuseDuringRewrite(incoming: SwingModifier.Element): Boolean = !writesProperties && reuse(incoming)

    // Only a component element is paired with a component record.
    override fun reuse(incoming: SwingModifier.Element): Boolean {
        if (!canUpdate(this, incoming) ||
            !element.reuse(node, incoming as SwingModifier.NodeElement<*, *>)
        ) {
            return false
        }
        element = element.javaClass.cast(incoming)
        return true
    }

    /**
     * Re-narrows the target and pushes the element this record currently holds onto the node.
     *
     * @param target the component the declaration is written against.
     * @param diagnostics where a failing write is reported, or `null` for none.
     * @param mode whether equal declarations may be reused or must be written again.
     * @param replay carries the forward walk's "later writers must replay" state, or `null` for none.
     * @param propertyReplay the property writes a style event replays through this record, or `null` for none.
     */
    override fun refresh(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
        mode: WriteMode,
        replay: WriterReplay?,
        propertyReplay: PropertyReplay?,
    ): Boolean {
        node.needsLocalRefresh = false
        val element = element
        val node = node
        var invalidates = false
        // An update that throws leaves the record owing it, so the next pass runs it again.
        needsUpdate = true
        diagnostics.watchWrite(this) {
            checkedTarget(element, target)
            node.holder?.declaration?.flushLayout()
            val delegator = node.delegatingNode
            if (delegator == null) {
                invalidates = updateObservingLocals(element, node, mode, propertyReplay?.ownFootprint)
            } else {
                val writerReplay = replay ?: WriterReplay()
                writerReplay.include(mode.rewritesEqual && propertyReplay == null)
                invalidates =
                    delegator.declarations.collect {
                        updateObservingLocals(element, node, mode, propertyReplay?.ownFootprint)
                    }
                val holder = node.holder
                if (holder != null && holder.modifierState?.applyingChain != true) {
                    val declarations = delegator.declarations
                    declarations.acceptEmpty()
                    declarations.flush(delegator, writerReplay, propertyReplay?.footprint)
                    if (!declarations.applied.hasEffectiveElements) {
                        completeDeclarations(holder) {
                            // A completion can fail after the declaration's writes and layout have settled.
                            needsUpdate = false
                        }
                    }
                }
            }
        }
        needsUpdate = false
        return invalidates
    }

    private fun updateObservingLocals(
        element: SwingModifier.NodeElement<T, N>,
        node: N,
        mode: WriteMode,
        footprint: PropertyFootprint?,
    ): Boolean {
        if (node !is CompositionLocalConsumerModifierNode) return update(element, node, mode, footprint)
        val observed = ObservedUpdate(element, node, mode, footprint)
        node.requireOwner().snapshotObserver.observeReads(node, OnLocalReadChanged, observed)
        return observed.invalidates
    }

    private inner class ObservedUpdate(
        private val element: SwingModifier.NodeElement<T, N>,
        private val node: N,
        private val mode: WriteMode,
        private val footprint: PropertyFootprint?,
    ) : () -> Unit {
        var invalidates = false
            private set

        override fun invoke() {
            invalidates = update(element, node, mode, footprint)
        }
    }

    private fun update(
        element: SwingModifier.NodeElement<T, N>,
        node: N,
        mode: WriteMode,
        footprint: PropertyFootprint?,
    ): Boolean {
        val table = node.propertyDeclarations
        return if (table == null) {
            node.declared?.ordered { element.update(node, mode) } ?: element.update(node, mode)
        } else {
            DeclaredPropertyUpdate.withTable(table) { properties ->
                properties.during(mode, footprint) {
                    node.declared?.ordered { element.update(node, mode) } ?: element.update(node, mode)
                }
            }
        }
    }

    companion object {
        /**
         * Creates a node for a target-checked [element] and marks it attached without running its `onAttach`.
         *
         * Typing [N] here keeps `create()`/`update()` together with no cast: the returned record holds the
         * concrete node, so a later recomposition pushes fresh data without re-narrowing the node's type.
         *
         * @param element the declaration the new record holds.
         * @param holder the holder whose component the node targets.
         * @param key the key of the record, or `null` for a positional record.
         * @param declaringNode the node declaring the record, or `null` for the outer modifier.
         * @param repeated whether the record is one occurrence of a repeating element.
         */
        fun <T : Component, N : SwingModifier.ComponentNode<T>> mark(
            element: SwingModifier.NodeElement<T, N>,
            holder: SwingNodeHolder<*>,
            key: Any? = null,
            declaringNode: SwingModifier.Node? = null,
            repeated: Boolean = false,
        ): ComponentNodeRecord<T, N> {
            val node = element.create()
            return ComponentNodeRecord(node, element, key, declaringNode, repeated).also { it.markAttachment(holder) }
        }
    }
}

/** The record of a [ParentLayoutNodeElement], whose node the parent's layout manager reads. */
internal class ParentLayoutNodeRecord(
    node: ParentLayoutNode,
    element: ParentLayoutNodeElement<*>,
    /** The keyed identity, or null for a positional modifier record. */
    key: Any? = null,
    /** The declaring node, or null for the outer modifier. */
    declaringNode: SwingModifier.Node? = null,
) : NodeRecord<ParentLayoutNode, ParentLayoutNodeElement<*>>(node, element, key, declaringNode) {
    /** The family used by the shared store for this record. */
    override val nodeType: ModifierNodeType<*> get() = ParentLayoutNodeType

    override fun replacesLayout(incoming: SwingModifier.Element): Boolean = element != incoming

    override fun updateChanges(
        holder: SwingNodeHolder<*>,
        invalidates: Boolean,
    ): ModifierChanges = if (invalidates) ModifierChanges.ListenerNeedsUpdatedNodes else ModifierChanges.None

    override fun reuse(incoming: SwingModifier.Element): Boolean {
        if (!canUpdate(this, incoming) || element != incoming) return false
        element = element.javaClass.cast(incoming)
        return true
    }

    override fun runAttachLifecycle(
        state: SwingModifierState,
        diagnostics: SwingCompositionDiagnostics?,
        replay: WriterReplay?,
        updateBeforeAttach: Boolean,
        propertyReplay: PropertyReplay?,
    ): Boolean {
        node.holder?.declaration?.markLayoutDirty()
        return super.runAttachLifecycle(state, diagnostics, replay, updateBeforeAttach, propertyReplay)
    }

    @Suppress("UNCHECKED_CAST") // The record's node was created by an element of this element's class.
    override fun refresh(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
        mode: WriteMode,
        replay: WriterReplay?,
        propertyReplay: PropertyReplay?,
    ): Boolean {
        val element = element
        node.holder?.declaration?.markLayoutWrite(node)
        (element as ParentLayoutNodeElement<ParentLayoutNode>).update(node)
        checkDeclaration(node, element)
        return node.shouldAutoInvalidate
    }

    companion object {
        /**
         * Creates the node for [element] and marks it attached in the modifier of [holder], without its `onAttach`.
         *
         * @param element the declaration the new record holds.
         * @param holder the holder the node attaches to.
         * @param key the key of the record, or `null` for a positional record.
         * @param declaringNode the node declaring the record, or `null` for the outer modifier.
         */
        fun mark(
            element: ParentLayoutNodeElement<*>,
            holder: SwingNodeHolder<*>,
            key: Any? = null,
            declaringNode: SwingModifier.Node? = null,
        ): ParentLayoutNodeRecord {
            val node = element.create()
            checkDeclaration(node, element)
            return ParentLayoutNodeRecord(node, element, key, declaringNode).also { it.markAttachment(holder) }
        }

        /**
         * Refuses a [node] declaring another `parentProtocol` or `inheritable` than [element], the element that
         * created or updated it, and an [element] [both inheritable and additive][requireInheritableIsNotAdditive].
         */
        private fun checkDeclaration(
            node: ParentLayoutNode,
            element: ParentLayoutNodeElement<*>,
        ) {
            check(node.parentProtocol === element.parentProtocol && node.inheritable == element.inheritable) {
                "${node.javaClass.name} must declare the parentProtocol and inheritable its element " +
                    "${element.javaClass.name} declares."
            }
            element.requireInheritableIsNotAdditive()
        }
    }
}

/** Owns the ordered records of a modifier and the records declared by their nodes. */
internal class NodeRecords : AbstractList<NodeRecord<*, *>>() {
    /** Expanded declaration order, with each delegator immediately followed by its subtree. */
    private var records: List<NodeRecord<*, *>> = emptyList()

    // The sign bit is set while at least one walk holds the current backing list.
    private var positionalCountAndWalkFlag = 0

    /** The outer records handed to a declared-nodes listener, including positions awaiting reconciliation. */
    val positionalCount: Int get() = positionalCountAndWalkFlag and Int.MAX_VALUE

    private val NodeRecord<*, *>.isOuterPositional: Boolean get() = key == null && declaringNode == null

    /** The occupied positions, including departures still running their callbacks. */
    override val size: Int get() = records.size

    /**
     * Reads an occupied physical position, including a withdrawn committed record.
     *
     * @param index the physical position to read.
     */
    override fun get(index: Int): NodeRecord<*, *> = records[index]

    /**
     * Visits candidates from the starting snapshot in reverse order, skipping records removed before their turn.
     * [block] may edit the records during the walk.
     */
    inline fun visitTraversalCandidates(block: (NodeRecord<*, *>) -> Boolean): Boolean {
        val snapshot = records
        val alreadyWalking = positionalCountAndWalkFlag < 0
        positionalCountAndWalkFlag = positionalCountAndWalkFlag or Int.MIN_VALUE
        try {
            snapshot.fastForEachReversed { record ->
                if (record.nodeOrNull !is TraversableNode) return@fastForEachReversed
                if (snapshot !== records && !records.fastAny { it === record }) return@fastForEachReversed
                if (!block(record)) return false
            }
        } finally {
            if (!alreadyWalking && snapshot === records) {
                positionalCountAndWalkFlag = positionalCount
            }
        }
        return true
    }

    inline fun visitRecordsBefore(
        end: Int,
        block: (NodeRecord<*, *>) -> Boolean,
    ): Boolean {
        for (index in end - 1 downTo 0) {
            if (!block(records[index])) return false
        }
        return true
    }

    /**
     * The standing records of [nodeType] that [declaringNode] declares, copied so that a caller can remove them
     * while it visits them.
     *
     * @param nodeType the family of the records.
     * @param declaringNode the node declaring the records.
     */
    fun standing(
        nodeType: ModifierNodeType<*>?,
        declaringNode: SwingModifier.Node?,
    ): List<NodeRecord<*, *>> {
        records.fastForEachIndexed { index, record ->
            if (record.isStandingFor(nodeType, declaringNode)) {
                val standing = arrayListOf(record)
                records.fastForEachIn(index + 1 until records.size) { next ->
                    if (next.isStandingFor(nodeType, declaringNode)) standing.add(next)
                }
                return standing
            }
        }
        return emptyList()
    }

    /**
     * Finds a standing keyed record, or the positional one at [index] when [key] is null, among the records of
     * [nodeType].
     *
     * @param nodeType the family the record belongs to.
     * @param declaringNode the node declaring the record, or `null` for the outer modifier.
     * @param key the key of the record, or `null` for a positional record.
     * @param index which positional record to find; ignored when [key] is not null.
     */
    fun <R : NodeRecord<*, *>> get(
        nodeType: ModifierNodeType<R>,
        declaringNode: SwingModifier.Node?,
        key: Any?,
        index: Int = 0,
    ): R? {
        var position = 0
        records.fastForEach { record ->
            if (record.isStandingFor(nodeType, declaringNode) && record.key == key && !record.repeated) {
                if (key != null || position++ == index) return nodeType.typed(record)
            }
        }
        return null
    }

    /** Withdraws a slot before running its detach callbacks. */
    fun withdraw(record: NodeRecord<*, *>) {
        record.isStanding = false
    }

    /** Drops a released record from its physical position. */
    fun remove(record: NodeRecord<*, *>) {
        records.fastForEachIndexed { index, standing ->
            if (standing === record) {
                removeAt(index)
                return
            }
        }
    }

    /**
     * Drops detached records of one declaring node and family after their lifecycle completes.
     *
     * @param nodeType the family of the records dropped.
     * @param declaringNode the node declaring the records, or `null` for the outer modifier.
     */
    fun clear(
        nodeType: ModifierNodeType<*>,
        declaringNode: SwingModifier.Node?,
    ) {
        val dropped = records.fastFilter { it.nodeType === nodeType && it.declaringNode === declaringNode }
        dropped.fastForEachReversed { record ->
            if (record.isStanding && record.node.delegatingNode != null) {
                clear(ComponentNodeType, record.node)
                clear(ParentLayoutNodeType, record.node)
            }
            withdraw(record)
            remove(record)
            record.clear()
        }
    }

    /** Drops all records after modifier teardown. */
    fun clear() {
        records.fastForEach { record ->
            record.isStanding = false
            record.clear()
        }
        records = emptyList()
        positionalCountAndWalkFlag = 0
    }

    private fun removeAt(index: Int) {
        val current = records
        check(current is ArrayList)
        val editable =
            if (positionalCountAndWalkFlag < 0) {
                positionalCountAndWalkFlag = positionalCount
                ArrayList(current).also { records = it }
            } else {
                current
            }
        if (editable.removeAt(index).isOuterPositional) positionalCountAndWalkFlag--
    }

    /** Replaces the standing declarations in expanded chain order. */
    fun commit(ordered: List<NodeRecord<*, *>?>) {
        if (records.matchStandingOrder(ordered)) return
        val committed = ArrayList<NodeRecord<*, *>>(1)
        positionalCountAndWalkFlag = 0
        ordered.fastForEach { record ->
            if (record != null) {
                record.isStanding = true
                if (record.isOuterPositional) positionalCountAndWalkFlag++
                committed.add(record)
            }
        }
        records = committed
    }

    private companion object {
        private fun List<NodeRecord<*, *>>.matchStandingOrder(ordered: List<NodeRecord<*, *>?>): Boolean {
            var next = 0
            val changed = ordered.fastAny { it != null && (!it.isStanding || getOrNull(next++) !== it) }
            return !changed && next == size
        }
    }
}

/**
 * The one callback every observed local read shares, so the observer keeps a single scope map for them. It
 * runs only while the node is attached, so the node's modifier state is still there.
 */
private val OnLocalReadChanged: (SwingModifier.ComponentNode<*>) -> Unit = { node ->
    val holder = node.holder
    val owner = holder?.owner
    if (holder != null && owner != null) {
        node.needsLocalRefresh = true
        owner.updateBatch.observedChanges.refreshComponent(holder)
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
    private var flags = 0

    /** Whether a node on this component is running a lifecycle callback. */
    internal var inNodeLifecycleCallback: Boolean
        get() = flags and IN_NODE_LIFECYCLE_CALLBACK != 0
        set(value) {
            flags = if (value) flags or IN_NODE_LIFECYCLE_CALLBACK else flags and IN_NODE_LIFECYCLE_CALLBACK.inv()
        }

    /** Drain provider changes only after the departing node has been unregistered. */
    internal var detaching: Boolean
        get() = flags and DETACHING != 0
        set(value) {
            flags = if (value) flags or DETACHING else flags and DETACHING.inv()
        }

    /** Descendants resolve providers when they attach, so initial attachment skips provider sweeps. */
    internal var attachingFresh: Boolean
        get() = flags and ATTACHING_FRESH != 0
        set(value) {
            flags = if (value) flags or ATTACHING_FRESH else flags and ATTACHING_FRESH.inv()
        }

    /** The implicit declarations on this component, including any with a node winding down. */
    internal var implicitElements: ImplicitElementKeys? = null

    internal fun replaceImplicitElements(
        next: ImplicitElementKeys?,
        providers: ImplicitProviders? = null,
    ) {
        val previous = implicitElements
        if (previous == null && next == null) return
        ImplicitProviders.transferHolder(previous?.countedIn, providers)
        previous?.countedIn = null
        next?.countedIn = providers
        implicitElements = next
    }

    internal var hasDemand: Boolean
        get() = flags and HAS_DEMAND != 0
        set(value) {
            flags = if (value) flags or HAS_DEMAND else flags and HAS_DEMAND.inv()
        }

    /** Delegate settlement and demand reconciliation must wait for the active modifier write to finish. */
    internal var applyingChain: Boolean
        get() = flags and APPLYING_CHAIN != 0
        set(value) {
            flags = if (value) flags or APPLYING_CHAIN else flags and APPLYING_CHAIN.inv()
        }

    /** The shared store, allocated by the first node installation and absent while this modifier has no records. */
    internal var records: NodeRecords? = null
        private set

    internal fun commitRecords(ordered: List<NodeRecord<*, *>?>) {
        val store = records ?: NodeRecords().also { records = it }
        store.commit(ordered)
    }

    /** Whether a declaration has been applied: a state created only to hold a style has not. */
    private var hasApplied: Boolean
        get() = flags and HAS_APPLIED != 0
        set(value) {
            flags = if (value) flags or HAS_APPLIED else flags and HAS_APPLIED.inv()
        }

    /** Whether a declaration applied or a failed one awaits its retry; a state holding only a style has neither. */
    internal val hasApplication: Boolean get() = hasApplied || !finished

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
     * the diff applied it. [org.jetbrains.compose.swing.node.SwingComponentNode.modifier] reads it through
     * [declared].
     *
     * Reuse decides what reaches the component, not what is held: a slot that reuses its element writes
     * nothing, but it still takes the new instance, releasing everything the replaced one captured.
     *
     * An [UnfinishedPass] from the start of a pass or a slot refresh until it returns. If one is left behind
     * because a write threw, it equals no declaration, so the next declaration is diffed and every slot is
     * written again.
     */
    @Suppress("RememberedSwingModifier")
    // The node owns its applied chain: each finished pass replaces it, and it dies with the node.
    private var applied: SwingModifier = SwingModifier

    /** Whether the last application completed without leaving an unfinished write. */
    internal val finished: Boolean get() = applied !is UnfinishedPass

    /** The outer declaration available for settling delegate and demand changes. */
    internal val settlingModifier: SwingModifier?
        get() {
            val held = applied
            return if (held is UnfinishedPass) held.settlingModifier else held
        }

    internal val declared: SwingModifier get() = settlingModifier ?: SwingModifier

    /** Whether the listener last received nodes. An unfinished pass retains the last handoff. */
    internal var handedNodes: Boolean
        get() = (applied as? UnfinishedPass)?.handedNodes ?: hasPositionalRecords
        set(value) {
            val held = applied as? UnfinishedPass ?: return
            applied = UnfinishedPass.of(value, held.settlingModifier)
        }

    /** Whether the modifier holds nodes that a declared-nodes listener can receive. */
    private val hasPositionalRecords: Boolean
        get() {
            if ((records?.positionalCount ?: 0) != 0) return true
            return records?.fastAny { it.isStanding && it.isAttached && it.key == null } == true
        }

    /**
     * Passes the previous declaration to [write], or null if a write was unfinished.
     * Adopts a non-null result and restores the entry value for a null result.
     * Returns whether nodes were handed before the write. A throw leaves the write unfinished.
     */
    internal inline fun writeModifier(write: (before: SwingModifier?) -> SwingModifier?): Boolean {
        val held = beginWrite()
        val marker = unfinishedPass
        val modifier = write(if (held === marker) null else held)
        endWrite(held, modifier)
        return marker.handedNodes
    }

    /**
     * Marks the write unfinished unless one already is.
     * Returns the declaration held before, or the marker if a write was unfinished.
     */
    internal fun beginWrite(forOuterDeclaration: Boolean = false): SwingModifier {
        val held = applied
        if (held !is UnfinishedPass) {
            applied = if (hasPositionalRecords) UnfinishedPass.Handed else UnfinishedPass.NoneHanded
        } else if (forOuterDeclaration && held.settlingModifier != null) {
            applied = UnfinishedPass.of(held.handedNodes, null)
        }
        return held
    }

    /** The marker [beginWrite] left in effect; replacing it keeps the write unfinished. */
    internal var unfinishedPass: UnfinishedPass
        get() = applied as UnfinishedPass
        set(value) {
            applied = value
        }

    /** Adopts [modifier] or, for null, puts [held] back. */
    internal fun endWrite(
        held: SwingModifier,
        modifier: SwingModifier?,
    ) {
        if (modifier == null) {
            applied = held
        } else {
            applied = modifier
            hasApplied = true
        }
    }

    private var propertyCaptures: PropertyCaptures? = null

    /**
     * What each property this modifier writes held before it did; see [PropertyCaptures]. Built by the
     * first node that asks, so a modifier declaring no property holds none.
     */
    internal fun captures(): PropertyCaptures = propertyCaptures ?: PropertyCaptures().also { propertyCaptures = it }

    internal val capturedProperties: PropertyCaptures? get() = propertyCaptures

    private var propertyRewrites: PropertyRewrites? = null

    internal val existingRewrites: PropertyRewrites? get() = propertyRewrites

    /**
     * The order this modifier's `rewriteOn` declarations were written in; see [PropertyRewrites]. Built by the first
     * node that asks, so a modifier declaring no `rewriteOn` holds none.
     */
    internal fun rewrites(): PropertyRewrites = propertyRewrites ?: PropertyRewrites().also { propertyRewrites = it }

    /**
     * The keys the modifier applied last tied its application to, `null` where it declared none - which
     * is what tells a modifier declaring no key apart from one declaring `null`.
     *
     * The next pass has to compare its own keys against these, and the modifier itself is what carries
     * them, so this is the list [applied] declares. It is written before the diff and [applied] after
     * it: a teardown that throws partway leaves the keys that reached it installed, and the pass that
     * follows tears down again rather than diffing onto records the last one abandoned. See
     * [org.jetbrains.compose.swing.modifier.key].
     */
    private var declaredKeys: List<Any?>? = null

    /** The outer modifier's standing records in reverse declaration order. */
    internal fun standingInUnwindOrder(): List<NodeRecord<*, *>> {
        val unwinding = ArrayList<NodeRecord<*, *>>()
        records?.fastForEachReversed { record ->
            if (record.isStandingFor(null, null)) unwinding.add(record)
        }
        return unwinding
    }

    /**
     * Runs the `update` of the record holding [node] again, against [node]'s component, and hands the holder's
     * [DeclaredNodesListener] its nodes where the rewritten node automatically invalidates its consumer.
     *
     * @param node the node whose record is updated again.
     * @param overwritten the property names the node's element holds or overwrites, or `null` to write every
     *   later declaration again. Given names, only the later declarations holding one of them, or one that a
     *   declaration so written holds, are written again; a style writes again only its own entries that do.
     * @param updateSource whether to update [node] before replaying the later declarations.
     * @param previousHandoff whether the listener held nodes before a standalone change removed them.
     */
    internal fun refreshLocalConsumer(
        node: SwingModifier.ComponentNode<*>,
        overwritten: Set<String>? = null,
        updateSource: Boolean = true,
        previousHandoff: Boolean? = null,
    ) {
        val holder = checkNotNull(node.holder) { "Node is not attached" }
        val diagnostics = holder.owner?.diagnostics
        var needsDeclaredNodes = false
        val handed =
            writeModifier {
                holder.declaration.duringLayoutPass {
                    val footprint = overwritten?.let(::PropertyFootprint)
                    val scope = RewriteScope(footprint, updateSource)
                    rewritePropertySlotsFrom(
                        node.component,
                        diagnostics,
                        { needsDeclaredNodes = true },
                        scope,
                    ) { record ->
                        record.node === node
                    }
                }
                null
            }
        runEveryStep(
            {
                holder.settleDelegateDeclarations()
                if (needsDeclaredNodes) {
                    holder.notifyDeclaredNodes(chainChanged = true, handedNodes = previousHandoff ?: handed)
                }
            },
            { holder.drainProviderChanges() },
        )
    }

    /**
     * Updates the first property record selected by [from] and every later property record in declared order.
     * Later declarations take precedence over earlier writes, as in [RecordReconciliation]. Returns whether
     * [from] selected a record.
     *
     * @param target the component the records write to.
     * @param diagnostics where a failing write is reported, or `null` for none.
     * @param onInvalidates called for each record whose update automatically invalidates its consumer.
     * @param scope which later records are updated, and in which order.
     * @param from selects the first record to update.
     */
    internal fun rewritePropertySlotsFrom(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
        onInvalidates: () -> Unit = {},
        scope: RewriteScope = RewriteScope.All,
        from: (ComponentNodeRecord<*, *>) -> Boolean,
    ): Boolean =
        rewriteRecordsFrom(records, { record, mode, replay ->
            if (record.refreshOrReplay(target, diagnostics, mode, replay)) onInvalidates()
        }, from, scope)

    private companion object {
        private const val IN_NODE_LIFECYCLE_CALLBACK = 1 shl 0
        private const val ATTACHING_FRESH = 1 shl 1
        private const val HAS_DEMAND = 1 shl 2
        private const val HAS_APPLIED = 1 shl 5
        private const val DETACHING = 1 shl 6
        private const val APPLYING_CHAIN = 1 shl 7
    }
}

/**
 * What [SwingModifierState.applied] holds while the slots are being written: equal to no declaration, carrying
 * whether the nodes last handed to a [DeclaredNodesListener] were any.
 */
internal class UnfinishedPass private constructor(
    val handedNodes: Boolean,
    val settlingModifier: SwingModifier? = null,
) : SwingModifier {
    override fun <R> foldIn(
        initial: R,
        operation: (R, SwingModifier.Element) -> R,
    ): R = initial

    /** This pass carrying [modifier] as the outer declaration available for settling. */
    fun declaring(modifier: SwingModifier): UnfinishedPass = of(handedNodes, modifier)

    companion object {
        val Handed = UnfinishedPass(handedNodes = true)
        val NoneHanded = UnfinishedPass(handedNodes = false)

        fun of(
            handedNodes: Boolean,
            settlingModifier: SwingModifier?,
        ): UnfinishedPass =
            when {
                settlingModifier != null -> UnfinishedPass(handedNodes, settlingModifier)
                handedNodes -> Handed
                else -> NoneHanded
            }
    }
}

/**
 * Stores [map] - the whole set of [CompositionLocal][androidx.compose.runtime.CompositionLocal]s in
 * scope where this node was declared - on the node, so a capability that reads one of them does not need
 * a [SwingNode][org.jetbrains.compose.swing.node.SwingNode]/[MenuNode][org.jetbrains.compose.swing.node.MenuNode]
 * parameter of its own.
 *
 * Called before [applyModifier] in the same update block, so a node attached by that modifier reads the
 * current map. A map replacing the one a [CompositionLocalConsumerModifierNode] read holds this node for the end of
 * the batch, where the modifier refreshes after every node's update block and modifier diff.
 */
@PublishedApi
internal fun SwingNodeUpdater<out Component>.applyCompositionLocalMap(map: CompositionLocalMap): Unit =
    updater.set(map) {
        compositionLocalMap = it
        if (observesLocals()) requireOwner().updateBatch.holdForLocalsRefresh(this)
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
    updater.set(modifier) { applyDeclaredModifier(it) }
}

/**
 * @param modifier the modifier to diff onto this node's chain.
 * @param reask whether every held node whose demand read its ancestors is updated, even for an equal element.
 * @param declarationOnly whether the outer modifier has already applied.
 * @param notifyNodes false when the enclosing reattachment publishes the node list.
 * @param demandProbe an answer already taken during the linear check.
 */
internal fun SwingNodeHolder<*>.applyModifierDiff(
    modifier: SwingModifier,
    reask: Boolean = false,
    declarationOnly: Boolean = false,
    notifyNodes: Boolean = true,
    demandProbe: DemandProbe? = null,
) {
    val previous = modifierState
    val state = previous ?: SwingModifierState().also { modifierState = it }
    if (previous == null && !reask && !declarationOnly) {
        ModifierChainApplication.applyFirstModifierDiff(this, state, modifier, notifyNodes)
    } else {
        ModifierChainApplication(this, state).apply(modifier, reask, declarationOnly, notifyNodes, demandProbe)
    }
}

private inline fun SwingNodeHolder<*>.runModifierApplication(
    state: SwingModifierState,
    fresh: Boolean,
    notifyNodes: Boolean,
    crossinline chainChanged: () -> Boolean,
    crossinline settle: () -> Unit,
) {
    val batch = owner?.updateBatch
    val outerState = batch?.diffingState
    val handedNodes = state.handedNodes
    batch?.diffingState = state
    state.applyingChain = true
    var completed = false
    runEveryStep(
        {
            val failure = collectFailure(null, settle)
            if (failure != null) state.failReconciliation(failure)
            completed = true
        },
        {
            state.applyingChain = false
            batch?.diffingState = outerState
            owner?.demandOrder?.update(this)
            if (completed || !fresh) {
                if (notifyNodes) notifyDeclaredNodes(chainChanged(), handedNodes)
            } else {
                state.beginWrite()
                state.handedNodes = handedNodes
            }
        },
    )
}

private fun SwingModifierState.failReconciliation(cause: Throwable): Nothing {
    val records = this.records
    records?.fastForEach { record ->
        val declarations = record.nodeOrNull?.delegatingNode?.declarations
        declarations?.discard()
    }
    var failure: Throwable? = cause
    val orphans = records?.fastFilter { it.pendingAttach }.orEmpty()
    orphans.fastForEachReversed { record ->
        failure = collectFailure(failure) { records?.removeOrphan(record) }
    }
    throw checkNotNull(failure)
}

private class ModifierChainApplication(
    private val holder: SwingNodeHolder<*>,
    private val state: SwingModifierState,
    private val fresh: Boolean = !state.hasApplication,
    private var pending: DelegatingNode<*>? = null,
) {
    var chainChanged = false
        private set
    private var heldDeferredWriters: Lazy<MutableSet<NodeRecord<*, *>>>? = null
    private val partitions = lazy(LazyThreadSafetyMode.NONE, ::DelegatePartitions)
    private var expanded: ExpandedChain? = null
    private var occurrences: IntArray? = null

    private fun deferredWriters(): Lazy<MutableSet<NodeRecord<*, *>>> =
        heldDeferredWriters ?: lazy<MutableSet<NodeRecord<*, *>>>(LazyThreadSafetyMode.NONE) {
            HashSet()
        }.also { heldDeferredWriters = it }

    fun rewriteAfter(delegator: DelegatingNode<*>) {
        var after = false
        var delegatorWrites = false
        val redeclared = identitySet<SwingModifier.Node>()
        state.records?.fastForEach { record ->
            if (after && record.isStanding) {
                val declaring = record.declaringNode
                if (declaring == null || declaring !in redeclared) {
                    deferredWriters().value.add(record)
                } else {
                    redeclared.add(record.node)
                    if (delegatorWrites) deferredWriters().value.add(record)
                }
            }
            if (record.node === delegator) {
                after = true
                delegatorWrites = record is ComponentNodeRecord<*, *> && record.element.writesComponentProperties
                redeclared.add(delegator)
            }
        }
    }

    fun apply(
        modifier: SwingModifier,
        reask: Boolean,
        declarationOnly: Boolean,
        notifyNodes: Boolean = true,
        demandProbe: DemandProbe? = null,
    ) {
        holder.runModifierApplication(state, fresh, notifyNodes, { chainChanged }) {
            val partition = holder.partitionModifier(modifier, state, reask, demandProbe)
            applyPass(modifier, partition, declarationOnly)
            settlePending(modifier, partition)
        }
        if (state.hasIdleRetiring()) holder.recheckDemand()
    }

    fun settlePending(
        modifier: SwingModifier,
        partition: ModifierPartition,
    ) {
        if (pending == null) return
        val seen = identitySet<DelegatingNode<*>>()
        while (true) {
            val delegator = pending ?: break
            check(seen.add(delegator)) { "${delegator.javaClass.name} declares a different list on every pass." }
            applyPass(modifier, partition, declarationOnly = true, reask = false)
        }
    }

    private fun applyPass(
        modifier: SwingModifier,
        partition: ModifierPartition,
        declarationOnly: Boolean,
        reask: Boolean = partition.reask,
    ) {
        val held = state.beginWrite(forOuterDeclaration = !declarationOnly)
        // A refused delegate leaves the accepted outer records available for the next diff.
        val rewriteEqual = held is UnfinishedPass && held.settlingModifier == null && !declarationOnly
        val mode = if (rewriteEqual) WriteMode.RewriteEqual else WriteMode.ReuseEqual
        var completed = false
        try {
            reconcilePass(partition, reask, mode)
            completed = true
        } finally {
            if (completed) {
                // Keep the outer rewrite owed until the composition declares its modifier again.
                state.endWrite(held, modifier.takeUnless { declarationOnly && held is UnfinishedPass })
            } else if (reask) {
                state.endWrite(held, null)
            } else if (declarationOnly) {
                state.unfinishedPass = state.unfinishedPass.declaring(modifier)
            }
        }
    }

    private fun reconcilePass(
        partition: ModifierPartition,
        reask: Boolean,
        mode: WriteMode,
    ) {
        preparePass(partition, mode)
        val chain = expanded
        state.duringFreshAttachment(fresh) {
            if (chain == null) {
                reconcileEmptyStore(partition, mode)
            } else {
                reconcileStandingRecords(chain, mode, reask)
            }
        }
        state.hasDemand = chain?.hasDemand ?: partition.hasDemand
        if (state.hasDemand) holder.owner?.enableDemandOrder()
        expanded = null
        occurrences = null
    }

    private fun preparePass(
        partition: ModifierPartition,
        mode: WriteMode,
    ) {
        val keysChanged = state.takeKeys(partition.keys)
        if (keysChanged) {
            chainChanged = state.unwindComponentNodes(holder.owner?.diagnostics) || chainChanged
        }
        val deferred = heldDeferredWriters?.takeIf { it.isInitialized() }?.value
        holder.prepareReconciliation(state, partition, expand = {
            ExpandedChain(holder, state, partition, !keysChanged && !mode.rewritesEqual, deferred, partitions)
        }) { chain, ordinals ->
            expanded = chain
            occurrences = ordinals
        }
    }

    private fun reconcileStandingRecords(
        chain: ExpandedChain,
        mode: WriteMode,
        reask: Boolean = chain.outer.reask,
    ) {
        val resume = chain.resume
        if (resume == null) {
            holder.reconcileModifierChain(chain, mode, reask, deferredWriters()) { recordApplied(it) }
        } else {
            holder.declaration.duringLayoutPass {
                val rejection = checkTargets(holder.component, resume.partition.reconciliationElements) { it }
                if (rejection != null) {
                    holder.declaration.markLayoutDirty()
                    chain.discard(rejection)
                    throw rejection
                }
                recordApplied(resume.apply(holder, deferredWriters()))
            }
        }
    }

    private fun recordApplied(changed: Boolean) {
        chainChanged = changed || chainChanged
        pending = state.pendingDelegator()
    }

    private fun reconcileEmptyStore(
        incoming: ModifierPartition,
        mode: WriteMode,
    ) {
        with(InitialComponentRecords) {
            holder.reconcile(state, incoming, occurrences, mode) { changed, delegator ->
                chainChanged = changed || chainChanged
                pending = delegator
            }
        }
    }

    companion object {
        fun applyFirstModifierDiff(
            holder: SwingNodeHolder<*>,
            state: SwingModifierState,
            modifier: SwingModifier,
            notifyNodes: Boolean,
        ): Unit =
            with(holder) {
                var chainChanged = false
                var continuation: ModifierChainApplication? = null
                runModifierApplication(
                    state,
                    fresh = true,
                    notifyNodes = notifyNodes,
                    chainChanged = { chainChanged || continuation?.chainChanged == true },
                ) {
                    val held = state.beginWrite(forOuterDeclaration = true)
                    val incoming = partitionModifier(modifier, state, reask = false)
                    chainChanged = unwindOnKeyChange(state, incoming)
                    prepareReconciliation(state, incoming, expand = {
                        ExpandedChain(this, state, incoming)
                    }) { expanded, occurrences ->
                        var initialPending: DelegatingNode<*>? = null
                        state.duringFreshAttachment {
                            when {
                                expanded != null -> {
                                    val application = ModifierChainApplication(this, state, fresh = true)
                                    continuation = application
                                    application.reconcileStandingRecords(expanded, WriteMode.ReuseEqual)
                                }

                                else -> {
                                    with(InitialComponentRecords) {
                                        reconcile(
                                            state,
                                            incoming,
                                            occurrences,
                                            WriteMode.ReuseEqual,
                                        ) { changed, pending ->
                                            chainChanged = changed || chainChanged
                                            initialPending = pending
                                        }
                                    }
                                }
                            }
                        }
                        state.hasDemand = expanded?.hasDemand ?: incoming.hasDemand
                        state.endWrite(held, modifier)
                        val pending = initialPending
                        if (pending != null) {
                            continuation = ModifierChainApplication(this, state, fresh = true, pending = pending)
                        }
                        continuation?.settlePending(modifier, incoming)
                    }
                }
                if (state.hasDemand) owner?.enableDemandOrder()
                if (state.hasIdleRetiring()) recheckDemand()
            }

        private inline fun SwingNodeHolder<*>.prepareReconciliation(
            state: SwingModifierState,
            incoming: ModifierPartition,
            expand: () -> ExpandedChain,
            prepared: (ExpandedChain?, IntArray?) -> Unit,
        ) {
            if (canReconcileEmptyStore(state, incoming) && !incoming.hasParentDeclarations) {
                prepared(null, claimOccurrences(incoming.reconciliationElements))
            } else {
                prepared(expand(), null)
            }
        }

        private fun SwingNodeHolder<*>.canReconcileEmptyStore(
            state: SwingModifierState,
            incoming: ModifierPartition,
        ): Boolean {
            val own = declaration.own
            return state.records.isNullOrEmpty() &&
                state.implicitElements == null &&
                incoming.implicit == null &&
                incoming.rejection == null &&
                declaredSlot == null &&
                own.orderedElements.isEmpty() &&
                own.parentProtocol == null &&
                own.parentData == null &&
                declaration.modifierLayoutPass == null
        }

        private fun SwingNodeHolder<*>.unwindOnKeyChange(
            state: SwingModifierState,
            incoming: ModifierPartition,
        ): Boolean {
            if (!state.takeKeys(incoming.keys)) return false
            return state.unwindComponentNodes(owner?.diagnostics)
        }

        /**
         * Every component node runs [SwingModifier.Node.onDetach] before any is marked detached.
         * Parent-layout records stay.
         *
         * Each record releases its property captures on detach. The next attachment captures the values
         * the component holds at that point.
         */
        private fun SwingModifierState.unwindComponentNodes(diagnostics: SwingCompositionDiagnostics?): Boolean {
            val unwinding = standingInUnwindOrder().fastFilter { it.nodeType === ComponentNodeType }
            val removed = unwinding.fastAny { it.key == null || it.node.holdsDeclaredNodes }
            try {
                unwinding.detachAll(diagnostics)
            } finally {
                unwinding.fastForEach { record ->
                    records?.clear(ComponentNodeType, record.node)
                    records?.clear(ParentLayoutNodeType, record.node)
                }
                records?.clear(ComponentNodeType, null)
            }
            return removed
        }

        private inline fun SwingNodeHolder<*>.reconcileModifierChain(
            incoming: ExpandedChain,
            mode: WriteMode,
            reask: Boolean,
            deferredWriters: Lazy<MutableSet<NodeRecord<*, *>>>,
            onApplied: (Boolean) -> Unit,
        ) {
            val outerLayout = declaration.modifierLayoutPass
            val state = checkNotNull(modifierState)
            val pass = RecordReconciliation(state.records, incoming)
            val providersReordered = pass.traversableProvidersReordered()
            var completed = false
            try {
                declaration.duringLayoutPass {
                    declaration.modifierLayoutPass = null
                    val layout = incoming.resolved()
                    val marked = pass.prepareIncoming(this, layout)
                    stageModifierLayout(incoming.entries.fastFilter { it.element.isParentPlacementElement }, layout)
                    declaredSlot = layout.slot?.declared()
                    incoming.accept()
                    val implicit = incoming.recordDemand(marked.records)
                    state.replaceImplicitElements(implicit, implicit?.let { owner?.implicitProviders })
                    if (reask) {
                        marked.records.fastForEachIndexed { index, record ->
                            if (record is ComponentNodeRecord<*, *> && record.askedByScope &&
                                incoming.entries[index].element !is UnneededElement
                            ) {
                                record.needsUpdate = true
                            }
                        }
                    }
                    pass.apply(this, mode, marked, deferredWriters, reask)
                    completed = true
                    onApplied(pass.declaredOrderChanged || pass.changes.needsDeclaredNodes)
                }
            } finally {
                declaration.modifierLayoutPass = outerLayout
                if (!completed) {
                    incoming.discard(incoming.rejection)
                    if (pass.departedNodes) onApplied(true)
                }
            }
            if (providersReordered) scheduleProviderSweep()
        }

        private fun SwingNodeHolder<*>.stageModifierLayout(
            ordered: List<ChainEntry>,
            layout: ResolvedParentDeclarations,
        ) {
            if (awaitingAttachment && declaration.own.orderedElements.isEmpty()) {
                if (ordered.isNotEmpty()) {
                    declaration.modifierLayoutPass = InitialModifierLayoutPass(declaration, layout, ordered)
                }
            } else if (!declaration.own.matches(ordered, layout)) {
                declaration.modifierLayoutPass = RetainedModifierLayoutPass(declaration, layout, ordered)
            }
        }
    }
}

private object InitialComponentRecords {
    inline fun SwingNodeHolder<*>.reconcile(
        state: SwingModifierState,
        incoming: ModifierPartition,
        occurrences: IntArray?,
        mode: WriteMode,
        crossinline onApplied: (Boolean, DelegatingNode<*>?) -> Unit,
    ) {
        if (incoming.reconciliationElements.isEmpty() && declaration.hasEmptyModifierLayout) {
            onApplied(false, null)
            return
        }
        declaration.duringLayoutPass {
            val records = mark(incoming)
            if (records == null) {
                onApplied(false, null)
                return@duringLayoutPass
            }
            MarkedChain.commitInitial(this, state, records)
            val hasDelegators = records.fastAny { it?.node?.delegatingNode != null }
            val replay = if (hasDelegators) WriterReplay().also { it.include(mode.rewritesEqual) } else null
            val changed = attach(state, records, occurrences, incoming.reask, replay)
            onApplied(changed, if (hasDelegators) state.pendingDelegator() else null)
        }
    }

    private fun SwingNodeHolder<*>.mark(incoming: ModifierPartition): List<ComponentNodeRecord<*, *>?>? {
        val elements = incoming.reconciliationElements
        val first =
            run {
                elements.fastForEachIndexed { index, entry ->
                    if (entry !is UnneededElement) return@run index
                }
                elements.size
            }
        val records = if (first < elements.size) ArrayList<ComponentNodeRecord<*, *>?>(elements.size) else null
        var prepared = false
        try {
            elements.fastForEach { entry ->
                val element = (entry as? UnneededElement)?.element ?: entry
                checkedTarget(element as SwingModifier.NodeElement<*, *>, component)
            }
            if (records != null) {
                repeat(first) { records.add(null) }
                elements.fastForEachIn(first until elements.size) { entry ->
                    if (entry is UnneededElement) {
                        records.add(null)
                    } else {
                        val element = entry as SwingModifier.NodeElement<*, *>
                        val record =
                            ComponentNodeRecord.mark(
                                element,
                                this,
                                element.recordKey,
                                repeated = element.recordRepeated,
                            )
                        records.add(record)
                        incoming.recordDemand(records.lastIndex, record)
                        if (incoming.reask && record.askedByScope) record.needsUpdate = true
                    }
                }
            }
            prepared = true
        } finally {
            if (!prepared) {
                try {
                    records?.fastForEachReversed { it?.node?.detach() }
                } finally {
                    declaration.markLayoutDirty()
                }
            }
        }
        return records
    }

    private fun SwingNodeHolder<*>.attach(
        state: SwingModifierState,
        records: List<ComponentNodeRecord<*, *>?>,
        occurrences: IntArray?,
        reask: Boolean,
        replay: WriterReplay?,
    ): Boolean {
        var changed = false
        records.fastForEachIndexed { index, record ->
            if (record == null || !record.isStanding) return@fastForEachIndexed
            val invalidates = record.runAttachLifecycle(state, owner?.diagnostics, replay)
            changed = (record.key == null || record.updateChanges(this, invalidates).needsDeclaredNodes) || changed
            val rewritesLater = replay != null && record.writesProperties
            record.occurrence = occurrences?.get(index) ?: 0
            if (replay != null) {
                if (record.settleDeclarations(this, replay)) return changed
                replay.include(reask && record.askedByScope && record.writesProperties)
                replay.include(rewritesLater)
            }
        }
        return changed
    }
}

internal fun SwingModifierState.pendingDelegator(): DelegatingNode<*>? =
    records
        ?.fastFirstOrNull {
            it.isStanding && it.isAttached && it.node.delegatingNode
                ?.declarations
                ?.hasPending == true
        }?.node
        ?.delegatingNode

internal fun SwingNodeHolder<*>.settleDelegateDeclarations(
    rewriteAfterPending: Boolean = false,
    demandProbe: DemandProbe? = null,
) {
    val state = modifierState ?: return
    val modifier = state.settlingModifier
    if (modifier == null || state.applyingChain) return
    val pending = state.pendingDelegator()
    if (pending != null || state.records?.fastAny { it.isStanding && it.needsUpdate } == true) {
        val application = ModifierChainApplication(this, state, pending = pending)
        if (rewriteAfterPending && pending != null) application.rewriteAfter(pending)
        application.apply(modifier, reask = false, declarationOnly = true, demandProbe = demandProbe)
    }
}

internal fun SwingNodeHolder<*>.partitionModifier(
    modifier: SwingModifier,
    state: SwingModifierState,
    reask: Boolean,
    demandProbe: DemandProbe? = null,
): ModifierPartition {
    val capacity = state.records?.size ?: if (modifier is SwingModifier.Element) 1 else 0
    val incoming = ModifierPartition(capacity, holder = this, reask = reask, demandProbe = demandProbe)
    incoming.throwIfIncomplete(
        collectFailure(null) {
            Snapshot.withoutReadObservation {
                modifier.foldIn(incoming) { partition, element -> partition.takeAfterRejection(element) }
                incoming.takeImplicit(state.implicitElements)
            }
        },
    )
    return incoming
}

private fun ModifierPartition.takeAfterRejection(element: SwingModifier.Element): ModifierPartition {
    val previous = rejection
    if (previous == null) take(element) else collectFailure(previous) { take(element) }
    return this
}

/** Nodes marked attached together, before any of their attachment callbacks run. */
internal class MarkedChain private constructor(
    marked: List<NodeRecord<*, *>?>?,
    size: Int,
    private val added: List<NodeRecord<*, *>>?,
) {
    val hasRecords: Boolean = marked != null
    val records: List<NodeRecord<*, *>?> = marked ?: Collections.nCopies(size, null)

    /** Detaches nodes whose lifecycle never ran, without calling their onDetach. */
    fun detachOrphaned(store: NodeRecords?) {
        if (added != null) detachOrphaned(added, store)
    }

    companion object {
        private val Empty = MarkedChain(null, 0, null)

        fun detachOrphaned(
            added: List<NodeRecord<*, *>?>,
            store: NodeRecords?,
        ) {
            var failure: Throwable? = null
            added.fastForEachReversed { record ->
                if (record == null) return@fastForEachReversed
                failure =
                    collectFailure(failure) {
                        if (store == null) {
                            if (record.isAttached && record.pendingAttach) record.node.detach()
                        } else {
                            store.removeOrphan(record)
                        }
                    }
            }
            failure?.let { throw it }
        }

        /** Commits [records] to [state], detaching them again and failing the layout when that throws. */
        fun commitInitial(
            holder: SwingNodeHolder<*>,
            state: SwingModifierState,
            records: List<NodeRecord<*, *>?>,
        ) {
            val failure = collectFailure(null) { state.commitRecords(records) }
            if (failure != null) {
                collectFailure(failure) { detachOrphaned(records, state.records) }
                holder.declaration.markLayoutDirty()
                throw failure
            }
        }

        /** Checks the whole chain before creating and marking any new node. */
        fun mark(
            holder: SwingNodeHolder<*>,
            entries: List<ChainEntry>,
        ): MarkedChain {
            val first =
                run {
                    entries.fastForEachIndexed { index, entry ->
                        if (entry.matched != null || entry.element.hasModifierNode) return@run index
                    }
                    entries.size
                }
            if (first == entries.size) return if (entries.isEmpty()) Empty else MarkedChain(null, entries.size, null)
            val marked = ArrayList<NodeRecord<*, *>?>(entries.size)
            val added = ArrayList<NodeRecord<*, *>>()
            repeat(first) { marked.add(null) }
            var completed = false
            try {
                entries.fastForEachIn(first until entries.size) { entry ->
                    val retained = entry.matched
                    val attaching = retained?.isAttached != true
                    val record =
                        when {
                            retained != null -> retained.also { if (attaching) it.markAttachment(holder) }
                            entry.element.hasModifierNode -> NodeRecord.mark(entry.element, holder, entry.owner)
                            else -> null
                        }
                    if (record != null && attaching) added.add(record)
                    marked.add(record)
                }
                completed = true
            } finally {
                if (!completed) added.fastForEachReversed { it.node.detach() }
            }
            return MarkedChain(marked, entries.size, added.takeIf { it.isNotEmpty() })
        }
    }
}

private val SwingModifier.Element.hasModifierNode: Boolean
    get() = this is SwingModifier.NodeElement<*, *> || (this is ParentLayoutNodeElement<*> && !isLayoutOnlyElement)

/**
 * Detaches every node of the modifier, both the component nodes and the layout nodes its parent interprets,
 * and restores every modified property to the value captured before the modifier touched it. Invoked by
 * [SwingNodeHolder] on release, reuse and deactivate, so a node's modifier state never carries over to
 * content it no longer drives.
 *
 * The whole chain comes apart in phases: on reuse and deactivation ([reset] set) every node runs
 * [SwingModifier.Node.onReset], then every node runs [SwingModifier.Node.onDetach], and only then is any node
 * marked detached. If the measuring parent still holds the component, its declaration retains the last parent
 * data and drops the detached nodes. The parent is revalidated on reset when that declaration changes.
 * If parking removes the component, Swing ends its layout declaration before reset and detach.
 * Each step is attempted even when an earlier one throws. The first failure reaches the caller with
 * later failures suppressed once the holder carries no modifier state.
 *
 * @param reset whether the holder is being reused or deactivated rather than released.
 */
internal fun SwingNodeHolder<*>.resetModifierState(reset: Boolean = false) {
    val state = modifierState
    val diagnostics = owner?.diagnostics
    val handedNodes = state?.handedNodes == true
    val unwinding = state?.standingInUnwindOrder().orEmpty()
    try {
        declaration.duringLayoutPass(withdrawLayout = !reset) {
            runEveryStep(
                { if (reset) unwinding.fastForEachReversed { it.reset() } },
                { unwinding.detachAll(diagnostics) },
            )
        }
    } finally {
        state?.records?.clear()
        notifyDeclaredNodes(chainChanged = true, handedNodes)
        state?.replaceImplicitElements(null)
        modifierState = null
        owner?.demandOrder?.update(this)
    }
}

/**
 * Cheap to throw: a cancellation reaching every coroutine a detached node's [SwingModifier.Node.coroutineScope]
 * ran costs no stack trace, matching AndroidX's `PlatformOptimizedCancellationException`.
 */
internal class ModifierNodeDetachedCancellationException : CancellationException("The modifier node was detached") {
    override fun fillInStackTrace(): Throwable = this
}
