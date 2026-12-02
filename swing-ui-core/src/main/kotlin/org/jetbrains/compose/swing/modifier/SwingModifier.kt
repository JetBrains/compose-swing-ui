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
import org.jetbrains.compose.swing.modifier.layout.checkOnePlacement
import org.jetbrains.compose.swing.node.CompositionLocalConsumerModifierNode
import org.jetbrains.compose.swing.node.LocalReadMode
import org.jetbrains.compose.swing.node.ModifierLayoutPass
import org.jetbrains.compose.swing.node.SwingCompositionOwner
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.SwingNodeUpdater
import org.jetbrains.compose.swing.node.TraversableNode
import org.jetbrains.compose.swing.node.checkParentElementsAccepted
import org.jetbrains.compose.swing.node.finishStyleReconciliation
import org.jetbrains.compose.swing.node.forEachStyle
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.node.observesLocals
import org.jetbrains.compose.swing.node.requireOwner
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.style.StyleElement
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.style.UnstyledComponent
import org.jetbrains.compose.swing.style.requireKindTarget
import org.jetbrains.compose.swing.style.rewriteSlotsFrom
import org.jetbrains.compose.swing.util.fastAny
import org.jetbrains.compose.swing.util.fastFilter
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIndexed
import org.jetbrains.compose.swing.util.fastForEachReversed
import java.awt.Component
import java.beans.PropertyChangeEvent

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
     * A chain attaches and detaches whole: while any node of the chain runs [onAttach] or [onDetach], every
     * node of the chain is attached, so a node may measure or paint its component whatever its place in the
     * chain. The chain is the component's whole modifier, with the nodes of both families; a `key` change
     * detaches and attaches again only the [ComponentNode]s.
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

        /** Whether the node needs the fallback refresh when its composition-local map is replaced. */
        internal val refreshesOnLocalMap: Boolean
            get() = this is CompositionLocalConsumerModifierNode && localReadMode != LocalReadMode.ObservedOnly

        /** Whether this node or a record it holds is refreshed by such a map. */
        internal open val holdsLocalConsumers: Boolean get() = refreshesOnLocalMap

        /** Whether this node holds attached layout nodes, which detach with it and which a listener was handed. */
        internal open val holdsLayoutNodes: Boolean get() = false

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
         * Visits the attached [additive][NodeElement.additive] [ComponentNode]s and [ParentLayoutNode]s in
         * declaration order. During [onAttach], [onDetach] or [onReset], this also includes nodes entering or
         * leaving the chain. Layout nodes declared by a style take its position in that order.
         * Visits nothing while this node is detached.
         *
         * @param block called with each node, in declaration order.
         */
        public fun visitDeclaredNodes(block: (Node) -> Unit) {
            holder?.visitDeclaredNodes(includeLifecycleNodes = true, block = block)
        }

        private inline fun duringLifecycleCallback(callback: () -> Unit) {
            val state = holder?.modifierState ?: return callback()
            val previous = state.inNodeLifecycleCallback
            state.inNodeLifecycleCallback = true
            try {
                callback()
            } finally {
                state.inNodeLifecycleCallback = previous
            }
        }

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
                owner.traversalKeys.add(traverseKey)
            }
        }

        internal open fun runAttachLifecycle() {
            check(isAttached) { "attach(holder) must run before runAttachLifecycle()" }
            duringLifecycleCallback { onAttach() }
        }

        /**
         * Runs [onDetach], reporting a throw to the uncaught-exception handler unless
         * [reportCallbackFailure] is false.
         */
        internal fun runDetachLifecycle(reportCallbackFailure: Boolean = true) {
            check(isAttached) { "The modifier node is detached multiple times" }
            duringLifecycleCallback {
                if (reportCallbackFailure) runReportingUncaught { onDetach() } else onDetach()
            }
        }

        internal fun reset() {
            check(isAttached) { "reset() called on a node that is not attached" }
            duringLifecycleCallback { runReportingUncaught { onReset() } }
        }

        /** Marks the node detached once [runDetachLifecycle] has run, cancelling [coroutineScope]. */
        internal fun detach() {
            check(isAttached) { "Cannot detach a node that is not attached" }
            if (this is ParentLayoutNode) holder?.declaration?.markLayoutDirty()
            try {
                scope?.cancel(ModifierNodeDetachedCancellationException())
            } finally {
                holder?.let { attachedHolder ->
                    attachedHolder.owner?.let { owner ->
                        owner.cancelAfterValidation(this)
                        owner.snapshotObserver.clear(this)
                        if (this is TraversableNode) owner.traversalKeys.remove(traverseKey)
                    }
                }
                scope = null
                localReadMode = LocalReadMode.Unread
                needsLocalRefresh = false
                holder = null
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
     * and release follow reverse declaration order. During lifecycle callbacks, [visitDeclaredNodes] also sees
     * attached additive and layout nodes entering or leaving the modifier.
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

        /**
         * The diagnostics a record of this node runs under, given those the composition has. A node that owns records,
         * layout records included, returns none: each property record is watched on its own, and the node attaches and
         * detaches its layout records itself, so its record runs without the diagnostics the chain passes.
         */
        internal open fun diagnosticsFor(given: SwingCompositionDiagnostics?): SwingCompositionDiagnostics? = given

        internal var propertyDeclarations: StyleableProperties? = null

        /**
         * Declares the properties this node writes, in order, replacing its previous list.
         *
         * Each property follows the rules of `property(...)` at this node's position in the modifier.
         * Replay within the list starts at the first changed, moved, added, or removed entry, or at an earlier
         * writer holding a released property. A callback replacement replays later modifier records whose
         * declarations overlap the properties written or released during the replacement.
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
            DeclaredPropertyUpdate.withTable(table) { update ->
                val inPass = state.isDiffing(holder) || update.isUpdating
                val callbacks = if (inPass) null else CallbackPropertyWrites(state, this)
                update.declare(component, properties, callbacks)
            }
        }

        /**
         * Returns the value of the nearest earlier bean-property declaration of [descriptor]'s name,
         * or the original bean value.
         * During [NodeElement.update], the lookup follows the incoming modifier order.
         *
         * For a custom direct writer, reads [NodeElement.declaredValues] by property name. Returns null when
         * the value is null or the nearest writer supplies no value for the name, as with a companion property.
         * Call on the Event Dispatch Thread while attached.
         *
         * @param descriptor the handle for the property to read.
         */
        protected fun <V> propertyValueBelow(descriptor: ComponentPropertyDescriptor<*, V>): V? {
            checkEventDispatchThread()
            return PropertyLookup(this, descriptor).read()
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
     * [heldProperties] or its node has a nonempty [ComponentNode.declareProperties] list before or after the change.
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
        other is CombinedSwingModifier && outer == other.outer && inner == other.inner

    override fun hashCode(): Int = outer.hashCode() + 31 * inner.hashCode()
}

/** Retains a modifier slot's node and declaration until permanent removal. */
internal open class RetainedNodeRecord<N : SwingModifier.Node, E : SwingModifier.Element>(
    /** The retained node, cleared after permanent removal. */
    private var retainedNode: N?,
    /** The retained declaration, cleared after permanent removal. */
    private var retainedElement: E?,
) {
    /** Whether the retained node still occupies an attached lifecycle window. */
    val isAttached: Boolean get() = retainedNode?.isAttached == true

    /** The node retained by a standing record. */
    val node: N get() = checkNotNull(retainedNode)

    /** The declaration retained by a standing record. */
    var element: E
        get() = checkNotNull(retainedElement)
        protected set(value) {
            retainedElement = value
        }

    /** Releases the removed record's node and declaration. */
    fun clear() {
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
) : RetainedNodeRecord<N, E>(node, element) {
    /** Whether reconciliation committed this record's position. */
    var isCommitted: Boolean = false
        private set

    /** Whether this record is standing: it has not been withdrawn from its store. */
    var isStanding: Boolean = false
        private set

    fun publish() {
        isStanding = true
    }

    /** Marks this record withdrawn from its store. */
    fun withdraw() {
        isStanding = false
    }

    /** Marks this record standing and its position committed. */
    fun commit() {
        isStanding = true
        isCommitted = true
    }

    /** The existing node family used for matching and lifecycle ordering. */
    abstract val nodeType: ModifierNodeType<*>

    /** Properties this record releases when it leaves its declaring node. */
    open val heldProperties: Set<String> get() = emptySet()

    /** Whether this record writes component properties. */
    open val writesProperties: Boolean get() = false

    /** Whether the last write threw and the declaration must be retried. */
    var needsUpdate: Boolean = false
        private set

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

    /**
     * Inserts this record into [state], runs the node's [SwingModifier.Node.onAttach], then pushes the element onto
     * it: the first install. The record is installed while `onAttach` runs, so
     * [SwingModifier.Node.visitDeclaredNodes] finds the node from there; [state] takes it out again if `onAttach`
     * throws, and the node itself - marked attached before this ran - is detached with it: its `onDetach` runs, its
     * `coroutineScope` cancels, and its observed reads clear, so it is not left attached with no record holding it.
     * A node whose `onAttach` succeeded and whose first `update` then throws stays installed instead, for the next
     * pass to hand the same node its declaration again. Returns whether that `update` automatically invalidates its
     * consumer.
     *
     * @param state owns the record and withdraws it if the node's `onAttach` throws.
     * @param diagnostics where a failing callback is reported, or `null` for none.
     */
    open fun runAttachLifecycle(
        state: SwingModifierState,
        diagnostics: SwingCompositionDiagnostics?,
    ): Boolean {
        state.insert(this)
        // Re-throws every exception after withdrawing the record and detaching the node; catching Throwable ensures
        // errors during attach are unwound rather than leaving a half-attached node in the chain.
        try {
            node.runAttachLifecycle()
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            state.records?.withdraw(this)
            // The caller gets the attach failure, so a throw from the rollback is suppressed on it, not reported.
            collectFailure(failure) { detach(diagnostics, reportCallbackFailure = false) }
            clear()
            throw failure
        }
        return updateTo(element, checkNotNull(node.holder).component, null, WriteMode.ReuseEqual)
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
    ): Unit = node.runDetachLifecycle(reportCallbackFailure)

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
     * Updates the record to [element] and writes it against [target] whatever the record already carries.
     * Only call when [canUpdate] holds. [mode] controls reuse and rewriting; see [refresh].
     *
     * @param element the declaration the record holds from now on.
     * @param target the component the declaration is written against.
     * @param diagnostics where a failing write is reported, or `null` for none.
     * @param mode whether equal declarations may be reused or must be written again.
     * @param footprint the property names written so far in event replay, or `null` for an unfiltered write.
     */
    fun updateTo(
        element: SwingModifier.Element,
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
        mode: WriteMode,
        footprint: PropertyFootprint? = null,
    ): Boolean {
        this.element = this.element.javaClass.cast(element)
        needsUpdate = true
        val invalidates = refresh(target, diagnostics, mode, footprint)
        needsUpdate = false
        return invalidates
    }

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
     * @param footprint the property names written so far in event replay, or `null` for an unfiltered write.
     */
    abstract fun refresh(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
        mode: WriteMode,
        footprint: PropertyFootprint? = null,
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
                    ComponentNodeRecord.mark(
                        element,
                        holder,
                        if (element.additive) null else element.key,
                        declaringNode,
                    )
                }

                else -> {
                    ParentLayoutNodeRecord.mark(element as ParentLayoutNodeElement<*>, holder)
                }
            }
    }
}

/** Whether this record is standing for [declaringNode] and, unless [nodeType] is null, in that family. */
internal fun NodeRecord<*, *>.isStandingFor(
    nodeType: ModifierNodeType<*>?,
    declaringNode: SwingModifier.Node?,
): Boolean = isStanding && this.declaringNode === declaringNode && (nodeType == null || this.nodeType === nodeType)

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
) : NodeRecord<N, SwingModifier.NodeElement<T, N>>(node, element, key, declaringNode),
    ModifierInfo {
    override val component: Component get() = node.component

    override val modifier: SwingModifier.NodeElement<*, *> get() = element

    /** The family used by the shared store for this record. */
    override val nodeType: ModifierNodeType<*> get() = ComponentNodeType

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
        get() = element.writesComponentProperties || node.propertyDeclarations?.hasEntries == true

    override fun updateChanges(
        holder: SwingNodeHolder<*>,
        invalidates: Boolean,
    ): ModifierChanges =
        if (invalidates && (key == null || node is StyleNode)) {
            ModifierChanges.ListenerNeedsUpdatedNodes
        } else {
            ModifierChanges.None
        }

    override fun runAttachLifecycle(
        state: SwingModifierState,
        diagnostics: SwingCompositionDiagnostics?,
    ): Boolean {
        var invalidates = false
        val rewriteOn = element.rewriteOn
        if (element.overwrites.isNotEmpty() || rewriteOn.isNotEmpty()) {
            node.declared =
                DeclaredOverwrites(node, state, element.overwrites, rewriteOn, element.heldProperties)
        }
        // A record's install is one write however the node splits it: some capture an original in onAttach and
        // write the declaration in update, others write in onAttach and have nothing to add.
        node.diagnosticsFor(diagnostics).watchWrite(this) {
            invalidates = super.runAttachLifecycle(state, diagnostics)
        }
        return invalidates
    }

    /** Runs the node's [SwingModifier.Node.onDetach], while the target is still injected. */
    override fun runDetachLifecycle(
        diagnostics: SwingCompositionDiagnostics?,
        reportCallbackFailure: Boolean,
    ): Unit =
        // A node restores its captured original through component.
        node.diagnosticsFor(diagnostics).watchRestore(this) {
            val declaration = node.declared
            node.declared = null
            runEveryStep(
                {
                    if (declaration == null) {
                        node.runDetachLifecycle(reportCallbackFailure)
                    } else {
                        declaration.detach(reportCallbackFailure)
                    }
                },
                {
                    if (node !is StyleNode) {
                        val properties = node.propertyDeclarations
                        node.propertyDeclarations = null
                        if (reportCallbackFailure) {
                            runReportingUncaught { properties?.detach() }
                        } else {
                            properties?.detach()
                        }
                    }
                },
            )
        }

    /**
     * Binds a kept node to [element] before its attach lifecycle and update run in the new composition.
     *
     * @param element the element the node is bound to.
     * @param holder the holder whose component the node targets.
     * @param diagnostics where a failing callback is reported, or `null` for none.
     * @param state owns the record and withdraws it if the node's `onAttach` throws.
     */
    fun reattach(
        element: SwingModifier.NodeElement<*, *>,
        holder: SwingNodeHolder<*>,
        diagnostics: SwingCompositionDiagnostics?,
        state: SwingModifierState,
    ): Boolean {
        this.element = this.element.javaClass.cast(element)
        checkedTarget(this.element, holder.component)
        node.attach(holder)
        return runAttachLifecycle(state, diagnostics)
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
     * @param footprint the property names written so far in event replay, or `null` for an unfiltered write.
     */
    override fun refresh(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
        mode: WriteMode,
        footprint: PropertyFootprint?,
    ): Boolean {
        node.needsLocalRefresh = false
        val element = element
        val node = node
        var invalidates = false
        node.diagnosticsFor(diagnostics).watchWrite(this) {
            // Re-checks the target type: the component is stable, but re-narrowing keeps the error path
            // identical to first apply.
            checkedTarget(element, target)
            node.holder?.declaration?.flushLayout()
            if (node is CompositionLocalConsumerModifierNode) {
                node.observeReads(OnLocalReadChanged) { invalidates = update(element, node, mode, footprint) }
            } else {
                invalidates = update(element, node, mode, footprint)
            }
        }
        return invalidates
    }

    private fun update(
        element: SwingModifier.NodeElement<T, N>,
        node: N,
        mode: WriteMode,
        footprint: PropertyFootprint?,
    ): Boolean {
        val table = node.propertyDeclarations
        return if (table == null || node is StyleNode) {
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
         */
        fun <T : Component, N : SwingModifier.ComponentNode<T>> mark(
            element: SwingModifier.NodeElement<T, N>,
            holder: SwingNodeHolder<*>,
            key: Any? = null,
            declaringNode: SwingModifier.Node? = null,
        ): ComponentNodeRecord<T, N> {
            val node = element.create()
            node.attach(holder)
            return ComponentNodeRecord(node, element, key, declaringNode)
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
    ): Boolean {
        node.holder?.declaration?.markLayoutDirty()
        return super.runAttachLifecycle(state, diagnostics)
    }

    @Suppress("UNCHECKED_CAST") // The record's node was created by an element of this element's class.
    override fun refresh(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
        mode: WriteMode,
        footprint: PropertyFootprint?,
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
            node.attach(holder)
            return ParentLayoutNodeRecord(node, element, key, declaringNode)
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
    /** Committed positions followed by additions from an unfinished reconciliation. */
    private val records = ArrayList<NodeRecord<*, *>>(1)

    /** The outer records handed to a declared-nodes listener, including positions awaiting reconciliation. */
    var positionalCount: Int = 0
        private set

    private val NodeRecord<*, *>.isOuterPositional: Boolean get() = key == null && declaringNode == null

    /** The occupied positions, including empty committed positions. */
    override val size: Int get() = records.size

    /**
     * Reads an occupied physical position, including a withdrawn committed record.
     *
     * @param index the physical position to read.
     */
    override fun get(index: Int): NodeRecord<*, *> = records[index]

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
        val standing = ArrayList<NodeRecord<*, *>>()
        fastForEach { if (it.isStandingFor(nodeType, declaringNode)) standing.add(it) }
        return standing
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
            if (record.isStandingFor(nodeType, declaringNode) && record.key == key) {
                if (key != null || position++ == index) return nodeType.typed(record)
            }
        }
        return null
    }

    /**
     * Publishes a record before attachment, keeping its committed position.
     *
     * @param record the record to publish.
     */
    fun insert(record: NodeRecord<*, *>) {
        record.publish()
        records.fastForEachIndexed { index, standing ->
            val sameKey =
                record.key != null && record.key == standing.key &&
                    record.nodeType === standing.nodeType && record.declaringNode === standing.declaringNode
            if (standing === record || sameKey) {
                if (standing.isCommitted) record.commit()
                if (standing.isOuterPositional) positionalCount--
                if (record.isOuterPositional) positionalCount++
                records[index] = record
                return
            }
        }
        if (record.isOuterPositional) positionalCount++
        records.add(record)
    }

    /**
     * Withdraws a failed attachment without running its rollback callbacks.
     *
     * @param record the record to withdraw.
     */
    fun withdraw(record: NodeRecord<*, *>) {
        record.withdraw()
        if (!record.isCommitted) remove(record)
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
            record.clear()
            remove(record)
        }
    }

    /** Drops all records after modifier teardown. */
    fun clear() {
        records.clear()
        positionalCount = 0
    }

    private fun removeAt(index: Int) {
        if (records[index].isOuterPositional) positionalCount--
        records.removeAt(index)
    }

    /** The physical order of declarations within this record store. */
    val order = DeclarationOrder()

    /** Ordering within this record store. */
    inner class DeclarationOrder {
        /** Commits the outer chain or one style's component records in declaration order. */
        fun commit(
            declaringNode: SwingModifier.Node?,
            ordered: List<NodeRecord<*, *>?>,
        ) {
            val nodeType = if (declaringNode == null) null else ComponentNodeType
            var position = 0
            var surplus = 0
            records.fastForEachIndexed { index, record ->
                if (record.declaringNode !== declaringNode || (nodeType != null && record.nodeType !== nodeType)) {
                    return@fastForEachIndexed
                }
                while (position < ordered.size && ordered[position]?.isStanding != true) position++
                if (position == ordered.size) {
                    surplus++
                } else {
                    val next = checkNotNull(ordered[position++])
                    if (record.isOuterPositional) positionalCount--
                    if (next.isOuterPositional) positionalCount++
                    records[index] = next
                    next.commit()
                }
            }
            if (surplus != 0) prune(declaringNode, nodeType, surplus)
        }

        private fun prune(
            declaringNode: SwingModifier.Node?,
            nodeType: ModifierNodeType<*>?,
            surplus: Int,
        ) {
            var remaining = surplus
            for (index in records.lastIndex downTo 0) {
                val record = records[index]
                if (record.declaringNode === declaringNode && (nodeType == null || record.nodeType === nodeType)) {
                    removeAt(index)
                    if (--remaining == 0) return
                }
            }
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
    internal var ancestorsChanged: Boolean = false

    /** Whether a node on this component is running a lifecycle callback. */
    internal var inNodeLifecycleCallback: Boolean = false

    /** The linked style declarations, kept separately from their descriptor entries. */
    internal var firstStyle: StyleNode? = null

    /** The shared store, allocated by the first node installation and absent while this modifier has no records. */
    internal var records: NodeRecords? = null
        private set

    /**
     * Publishes a node without allocating storage for an empty modifier.
     *
     * @param record the record to publish.
     */
    internal fun insert(record: NodeRecord<*, *>) {
        val records = records ?: NodeRecords().also { records = it }
        records.insert(record)
    }

    /** Whether a declaration has been applied: a state created only to hold a style has not. */
    private var hasApplied = false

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

    /** [applied], or [SwingModifier] where the last write threw. */
    internal val declared: SwingModifier get() = if (applied is UnfinishedPass) SwingModifier else applied

    /** Whether the listener last received nodes. An unfinished pass retains the last handoff. */
    internal var handedNodes: Boolean
        get() = (applied as? UnfinishedPass)?.handedNodes ?: hasPositionalRecords
        set(value) {
            if (!finished) applied = if (value) UnfinishedPass.Handed else UnfinishedPass.NoneHanded
        }

    /** Whether the modifier declares positional records or its style has attached layout nodes. */
    private val hasPositionalRecords: Boolean
        get() {
            if ((records?.positionalCount ?: 0) != 0) return true
            var holds = false
            forEachStyle { if (it.holdsLayoutNodes) holds = true }
            return holds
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
    internal fun beginWrite(): SwingModifier {
        val held = applied
        if (held !is UnfinishedPass) {
            applied = if (hasPositionalRecords) UnfinishedPass.Handed else UnfinishedPass.NoneHanded
        }
        return held
    }

    /** The marker [beginWrite] left in effect. */
    internal val unfinishedPass: UnfinishedPass get() = applied as UnfinishedPass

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
     * Takes every component record apart and drops it, in [standingInUnwindOrder]: every node runs
     * [SwingModifier.Node.onDetach], and only then is any node marked detached. The parent-layout records stay.
     *
     * What the modifier captured is left in place. Every capture of it is taken by a record and released when that
     * record detaches, so a modifier with no records left holds no captured value, and a record attaching afterwards
     * captures the value the component holds then.
     *
     * @param diagnostics where a failing callback is reported, or `null` for none.
     */
    internal fun unwindComponentNodes(diagnostics: SwingCompositionDiagnostics?): Boolean {
        val unwinding = standingInUnwindOrder().fastFilter { it.nodeType === ComponentNodeType }
        val removed = unwinding.fastAny { it.key == null }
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

    /**
     * Runs the `update` of the record holding [node] again, against [node]'s component, and hands the holder's
     * [DeclaredNodesListener] its nodes where the rewritten node automatically invalidates its consumer.
     *
     * @param node the node whose record is updated again.
     * @param overwritten the property names the node's element holds or overwrites, or `null` to write every
     *   later declaration again. Given names, only the later declarations holding one of them, or one that a
     *   declaration so written holds, are written again; a style writes again only its own entries that do.
     * @param updateSource whether to update [node] before replaying the later declarations.
     */
    internal fun refreshLocalConsumer(
        node: SwingModifier.ComponentNode<*>,
        overwritten: Set<String>? = null,
        updateSource: Boolean = true,
    ) {
        val holder = checkNotNull(node.holder) { "Node is not attached" }
        val diagnostics = holder.owner?.diagnostics
        var needsDeclaredNodes = false
        val handed =
            writeModifier {
                holder.declaration.duringLayoutPass {
                    val footprint = overwritten?.let(::PropertyFootprint)
                    val batch = holder.owner?.updateBatch
                    val ordered = if (batch?.diffingState === this) batch.diffingRecords else null
                    val scope = RewriteScope(footprint, ordered, updateSource)
                    val rewritten =
                        rewritePropertySlotsFrom(
                            node.component,
                            diagnostics,
                            { needsDeclaredNodes = true },
                            scope,
                        ) { record ->
                            record.node === node
                        }
                    if (!rewritten) {
                        // A style's element declarations belong to that style, so only its own records can match.
                        forEachStyle(holder) { style ->
                            style.rewriteSlotsFrom(
                                onInvalidates = { needsDeclaredNodes = true },
                                footprint = footprint,
                                updateSource = updateSource,
                            ) { record -> record.node === node }
                        }
                    }
                }
                null
            }
        if (needsDeclaredNodes) {
            holder.notifyDeclaredNodes(chainChanged = true, handedNodes = handed)
        }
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
        rewriteRecordsFrom(records, null, { record, mode, footprint ->
            if (record.refreshOrReplay(target, diagnostics, mode, footprint)) onInvalidates()
        }, from, scope)
}

/**
 * What [SwingModifierState.applied] holds while the slots are being written: equal to no declaration, carrying
 * whether the nodes last handed to a [DeclaredNodesListener] were any.
 */
internal class UnfinishedPass private constructor(
    val handedNodes: Boolean,
) : SwingModifier {
    override fun <R> foldIn(
        initial: R,
        operation: (R, SwingModifier.Element) -> R,
    ): R = initial

    companion object {
        val Handed = UnfinishedPass(handedNodes = true)
        val NoneHanded = UnfinishedPass(handedNodes = false)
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
 */
internal fun SwingNodeHolder<*>.applyModifierDiff(modifier: SwingModifier) {
    val state = modifierState ?: SwingModifierState().also { modifierState = it }
    var chainChanged = false
    val handedNodes =
        state.writeModifier { before ->
            val mode = if (before == null) WriteMode.RewriteEqual else WriteMode.ReuseEqual
            val incoming = partitionModifier(modifier, state)
            chainChanged = reconcileModifierChain(state, incoming, mode)
            modifier
        }
    notifyDeclaredNodes(chainChanged, handedNodes)
}

/** Unwinds every component node where the incoming keys differ, answering whether the declared chain changed. */
private fun SwingNodeHolder<*>.unwindOnKeyChange(
    state: SwingModifierState,
    incoming: ModifierPartition,
): Boolean {
    if (!state.takeKeys(incoming.keys)) return false
    var heldStyleLayout = false
    state.forEachStyle(this) { if (it.holdsLayoutNodes) heldStyleLayout = true }
    return state.unwindComponentNodes(owner?.diagnostics) || heldStyleLayout
}

private fun SwingNodeHolder<*>.reconcileModifierChain(
    state: SwingModifierState,
    incoming: ModifierPartition,
    mode: WriteMode,
): Boolean {
    val reconcilesStyles = state.firstStyle != null || incoming.styleCount != 0
    // A holder with no owner has no batch to publish the declaration on; a visit mid-pass walks its stored chain.
    val batch = owner?.updateBatch
    val outerState = batch?.diffingState
    val outerRecords = batch?.diffingRecords
    val outerLayout = declaration.modifierLayoutPass
    batch?.diffingState = state
    batch?.diffingRecords = null
    var chainChanged = false
    var reconciled: RecordReconciliation? = null
    var completed = false
    runEveryStep(
        {
            declaration.duringLayoutPass {
                declaration.modifierLayoutPass = null
                chainChanged = unwindOnKeyChange(state, incoming)
                val pass = RecordReconciliation(state.records, null, incoming.reconciliationElements)
                reconciled = pass
                val layout = incoming.resolved()
                val ordered = incoming.inDeclarationOrder(layout)
                batch?.diffingRecords = pass.previousOrder
                val departed = pass.detachDeparted(this)
                val marked = pass.prepare(this)
                runEveryStep(
                    {
                        if (!declaration.own.matches(ordered, layout)) {
                            declaration.modifierLayoutPass =
                                ModifierLayoutPass(declaration, layout, ordered, pass.layoutRecords())
                        }
                        declaredSlot = incoming.slot?.declared()
                        batch?.diffingRecords = marked.records
                        val changes = pass.apply(this, mode, marked, departed)
                        chainChanged = chainChanged || pass.declaredOrderChanged || changes.needsDeclaredNodes
                    },
                    { pass.commit(state.records) },
                    { marked.detachOrphaned() },
                )
            }
            completed = true
        },
        {
            declaration.modifierLayoutPass = outerLayout
            if (reconcilesStyles) state.finishStyleReconciliation()
            batch?.diffingState = outerState
            batch?.diffingRecords = outerRecords
            if (!completed && (chainChanged || reconciled?.departed?.needsDeclaredNodes == true)) {
                notifyDeclaredNodes(chainChanged = true, state.handedNodes)
            }
        },
    )

    return chainChanged
}

/**
 * Folds [modifier] into a partition sized for the records of [state] and checks its placement.
 */
private fun SwingNodeHolder<*>.partitionModifier(
    modifier: SwingModifier,
    state: SwingModifierState,
): ModifierPartition {
    // Walk the modifier once, routing each entry to whatever reads it. The partition is the fold's
    // accumulator, so the walk carries its destinations rather than capturing them. It is sized for the records
    // installed, which a modifier changing its values rather than its shape declares again.
    val installed = state.records?.size ?: 0
    val incoming = ModifierPartition(installed, holder = this)
    modifier.foldIn(incoming) { partition, element ->
        partition.take(element)
        partition
    }
    // A component that declares no style takes the unstyled declaration, so a style provided for AllComponents
    // reaches it too.
    if (incoming.styleCount == 0) incoming.take(UnstyledComponent)

    // A placement says where the node is attached rather than what its component looks like, so the walk
    // routes it here rather than into a slot, which is what keeps it away from the element diff it has no
    // node for. The walk has resolved parent declarations, folded their parent data, and retained the
    // non-data declarations a measuring parent interprets. A modifier declaring a slot with any parent
    // declaration is refused here.
    val slot = incoming.slot
    val parentDeclarations = incoming.parentDeclarations
    checkOnePlacement(slot, parentDeclarations)
    checkDeclaredPlacement(slot, parentDeclarations)
    declaration.checkParentElementsAccepted(parentDeclarations)
    return incoming
}

/** Nodes marked attached together, before any of their attachment callbacks run. */
internal class MarkedChain private constructor(
    val records: List<NodeRecord<*, *>?>,
    private val added: List<NodeRecord<*, *>>,
) {
    /** Detaches nodes whose lifecycle never ran, without calling their onDetach. */
    fun detachOrphaned() {
        var failure: Throwable? = null
        added.fastForEachReversed { record ->
            if (record.isAttached && !record.isStanding) {
                failure = collectFailure(failure) { record.node.detach() }
            }
        }
        failure?.let { throw it }
    }

    companion object {
        /** Checks the whole chain before creating and marking any new node. */
        fun mark(
            holder: SwingNodeHolder<*>,
            elements: List<SwingModifier.Element>,
            matched: List<NodeRecord<*, *>?>,
            declaringNode: SwingModifier.Node?,
        ): MarkedChain {
            elements.fastForEach { element ->
                if (element is StyleElement<*, *>) requireKindTarget(element.kind, holder.component)
                if (element is SwingModifier.NodeElement<*, *>) checkedTarget(element, holder.component)
            }
            val needsNodes =
                elements.indices.any { index ->
                    matched[index] == null && elements[index].hasModifierNode
                }
            if (!needsNodes) return MarkedChain(matched, emptyList())
            val marked = ArrayList<NodeRecord<*, *>?>(elements.size)
            val added = ArrayList<NodeRecord<*, *>>()
            var completed = false
            try {
                elements.fastForEachIndexed { index, element ->
                    val record =
                        matched[index] ?: if (element.hasModifierNode) {
                            NodeRecord.mark(element, holder, declaringNode).also { added.add(it) }
                        } else {
                            null
                        }
                    marked.add(record)
                }
                completed = true
            } finally {
                if (!completed) added.fastForEachReversed { it.node.detach() }
            }
            return MarkedChain(marked, added)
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
                { if (reset) unwinding.fastForEachReversed { it.node.reset() } },
                { unwinding.detachAll(diagnostics) },
            )
        }
    } finally {
        state?.records?.clear()
        notifyDeclaredNodes(chainChanged = true, handedNodes)
        modifierState = null
    }
}

/**
 * Cheap to throw: a cancellation reaching every coroutine a detached node's [SwingModifier.Node.coroutineScope]
 * ran costs no stack trace, matching AndroidX's `PlatformOptimizedCancellationException`.
 */
internal class ModifierNodeDetachedCancellationException : CancellationException("The modifier node was detached") {
    override fun fillInStackTrace(): Throwable = this
}
