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
import org.jetbrains.compose.swing.node.ImplicitDeclaration
import org.jetbrains.compose.swing.node.ImplicitElementKey
import org.jetbrains.compose.swing.node.SwingCompositionOwner
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.node.SwingNodeUpdater
import org.jetbrains.compose.swing.node.checkParentElementsAccepted
import org.jetbrains.compose.swing.node.forEachStyle
import org.jetbrains.compose.swing.node.implicitDeclarations
import org.jetbrains.compose.swing.node.invalidateDemandBelow
import org.jetbrains.compose.swing.node.observeReads
import org.jetbrains.compose.swing.node.observesLocals
import org.jetbrains.compose.swing.node.parentReads
import org.jetbrains.compose.swing.node.requireOwner
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.style.StyleElement
import org.jetbrains.compose.swing.style.StyleNode
import org.jetbrains.compose.swing.util.fastFirstOrNull
import org.jetbrains.compose.swing.util.fastForEach
import org.jetbrains.compose.swing.util.fastForEachIn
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

        /**
         * Whether a composition-local map replacing the one this node's component was declared under refreshes this
         * node; see [CompositionLocalConsumerModifierNode].
         */
        internal open val refreshesOnLocalMap: Boolean get() = this is CompositionLocalConsumerModifierNode

        /** Whether this node or a record it holds is refreshed by such a map. */
        internal open val holdsLocalConsumers: Boolean get() = refreshesOnLocalMap

        /**
         * A scope that runs for as long as this node is attached, on the composition's own coroutine
         * context and frame clock. Created on first access and cancelled once [onDetach] returns.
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
         * A throw from [onDetach] during that detach is suppressed on it, not reported.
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
         * Visits the attached nodes in declaration order, including this node and the layout nodes the component's
         * style declares. Visits nothing while this node is detached.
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
         * [onAttach]; the record invokes it after the new nodes are attached.
         */
        internal fun attach(holder: SwingNodeHolder<*>) {
            check(!isAttached) { "A modifier node may not be attached to multiple components simultaneously" }
            // Fails for a holder no composition has attached, so an attached node always reaches its owner.
            holder.requireOwner()
            this.holder = holder
        }

        internal fun reset() {
            check(isAttached) { "reset() called on a node that is not attached" }
            runReportingUncaught { onReset() }
        }

        internal fun markPropertyChange() {
            if (this is PropertyModifierNode) holder?.modifierState?.propertySlots()?.invalidate()
        }

        /** Marks the node detached once [runDetachLifecycle] has run, cancelling [coroutineScope]. */
        internal fun detach() {
            check(isAttached) { "Cannot detach a node that is not attached" }
            val scope = demandState?.scope ?: resources as? NodeCoroutineScope
            try {
                scope?.cancel(ModifierNodeDetachedCancellationException())
            } finally {
                holder?.owner?.let { owner ->
                    owner.cancelAfterValidation(this)
                    owner.snapshotObserver.clear(this)
                }
                markPropertyChange()
                val hadImplicitKeys = implicitKeys.isNotEmpty()
                resources = null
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
     * [equals] and [hashCode] state each element's equality. An equal element in the same position keeps its
     * node. An unequal element of the same class and [key][NodeElement.key] updates the node. From the first
     * incompatible position, the remaining elements create new nodes.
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
         * Identifies the target of an element at a modifier position. Defaults to the element's runtime class.
         * Override when [create] captures a target that [update] cannot change.
         */
        public open val key: Any get() = javaClass

        /**
         * Whether this kind accepts distinct declarations with the same [key] in one modifier or one style.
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
         * Whether this declaration needs a node. Core asks during modifier updates, without observing snapshot reads.
         * Equal elements must give the same answer when their providers are unchanged. Include every other input
         * in equality and declare a new element when an input changes.
         *
         * A node whose declaration stops needing it detaches at once, as it does when the declaration is removed.
         * Core has already checked the component against [targetType] when it asks.
         */
        public open fun needsNode(): Boolean = true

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

    private var departedElement: E? = null

    /** The declaration of a standing record, or the one a removed record held when it was cleared. */
    val declaration: E get() = checkNotNull(retainedElement ?: departedElement)

    /** Releases the removed record's node; its declaration stays readable through [declaration]. */
    fun clear() {
        departedElement = retainedElement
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
    /** The node declaring this record, or null for the outer modifier. */
    val declaringNode: SwingModifier.Node?,
) : RetainedNodeRecord<N, E>(node, element) {
    /** The key of the keyed record, or null for a positional record. */
    val key: Any? get() = if (this is ParentLayoutNodeRecord && declaringNode != null) element.key else null

    /** Whether this record is standing: it has not been withdrawn from its store. */
    var isStanding: Boolean = true
        private set

    /** Marks this record withdrawn from its store. */
    fun withdraw() {
        isStanding = false
    }

    /** Marks this record standing, and its position committed where it is keyed. */
    fun commit() {
        isStanding = true
    }

    /** The existing node family used for matching and lifecycle ordering. */
    abstract val nodeType: ModifierNodeType<*>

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
     * @param replacing the record this one replaces, which is put back if `onAttach` throws, or `null` for none.
     */
    open fun runAttachLifecycle(
        state: SwingModifierState,
        diagnostics: SwingCompositionDiagnostics?,
        replacing: NodeRecord<*, *>? = null,
    ): Boolean {
        state.insert(this, replacing)
        // Re-throws every exception after withdrawing the record and detaching the node; catching Throwable ensures
        // errors during attach are unwound rather than leaving a half-attached node in the chain.
        try {
            check(node.isAttached) { "attach(holder) must run before attachment callbacks" }
            node.onAttach()
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            if (replacing != null) checkNotNull(state.records).insert(replacing, this)
            state.records?.withdraw(this)
            // The caller gets the attach failure, so a throw from the rollback is suppressed on it, not reported.
            collectFailure(failure) { detach(diagnostics) }
            clear()
            throw failure
        }
        return refresh(checkNotNull(node.holder).component, null).also { node.markPropertyChange() }
    }

    /**
     * Runs the node's detach callback through [runDetach], which decides what becomes of a throw from it.
     *
     * @param diagnostics where a failing callback is reported, or `null` for none.
     * @param runDetach [SwingModifier.Node.runDetachLifecycle] or its reporting counterpart.
     */
    open fun runDetachLifecycleWith(
        diagnostics: SwingCompositionDiagnostics?,
        runDetach: (SwingModifier.Node) -> Unit,
    ): Unit = runDetach(node)

    /**
     * Runs the node's detach callback through [runDetach] and marks the node detached, even when the first fails. The
     * first failure propagates, with the later one suppressed on it.
     *
     * @param diagnostics where a failing callback is reported, or `null` for none.
     * @param runDetach [SwingModifier.Node.runDetachLifecycle] or its reporting counterpart.
     */
    open fun detachWith(
        diagnostics: SwingCompositionDiagnostics?,
        runDetach: (SwingModifier.Node) -> Unit,
    ): Unit = runEveryStep({ runDetachLifecycleWith(diagnostics, runDetach) }, node::detach)

    /**
     * Updates the record to [element] and attaches its node to [holder], without running its `onAttach`.
     *
     * @param element the declaration the record holds from now on.
     * @param holder the holder whose component the node targets.
     */
    open fun prepareReattach(
        element: SwingModifier.Element,
        holder: SwingNodeHolder<*>,
    ) {
        this.element = this.element.javaClass.cast(element)
        node.attach(holder)
    }

    /**
     * Updates the record to [element] and writes it against [target] whatever the record already carries.
     * Only call when [canUpdate] holds.
     *
     * @param element the declaration the record holds from now on.
     * @param target the component the declaration is written against.
     * @param diagnostics where a failing write is reported, or `null` for none.
     */
    fun updateTo(
        element: SwingModifier.Element,
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
    ): Boolean {
        this.element = this.element.javaClass.cast(element)
        return refresh(target, diagnostics).also { node.markPropertyChange() }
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

    /**
     * Pushes the retained declaration onto the node.
     *
     * @param target the component the declaration is written against.
     * @param diagnostics where a failing write is reported, or `null` for none.
     */
    abstract fun refresh(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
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

        /** Creates a record and marks its node attached before attachment callbacks. */
        fun mark(
            element: SwingModifier.Element,
            holder: SwingNodeHolder<*>,
            declaringNode: SwingModifier.Node?,
        ): NodeRecord<*, *> =
            when (element) {
                is SwingModifier.NodeElement<*, *> -> {
                    ComponentNodeRecord.mark(element, holder, declaringNode)
                }

                else -> {
                    val layout = element as ParentLayoutNodeElement<*>
                    ParentLayoutNodeRecord.mark(layout, holder, declaringNode)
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
    /** The declaring node, or null for the outer modifier. */
    declaringNode: SwingModifier.Node? = null,
) : NodeRecord<N, SwingModifier.NodeElement<T, N>>(node, element, declaringNode = declaringNode),
    ModifierInfo {
    override val component: Component get() = node.component

    override val modifier: SwingModifier.NodeElement<*, *> get() = element

    /** The family used by the shared store for this record. */
    override val nodeType: ModifierNodeType<*> get() = ComponentNodeType

    override fun updateChanges(
        holder: SwingNodeHolder<*>,
        invalidates: Boolean,
    ): ModifierChanges = if (invalidates) ModifierChanges.ListenerNeedsUpdatedNodes else ModifierChanges.None

    override fun runAttachLifecycle(
        state: SwingModifierState,
        diagnostics: SwingCompositionDiagnostics?,
        replacing: NodeRecord<*, *>?,
    ): Boolean {
        var invalidates = false
        lifecycleDiagnostics(diagnostics).watchWrite(this) {
            invalidates = super.runAttachLifecycle(state, diagnostics, replacing)
        }
        return invalidates
    }

    /** Runs the node's [SwingModifier.Node.onDetach], while the target is still injected. */
    override fun runDetachLifecycleWith(
        diagnostics: SwingCompositionDiagnostics?,
        runDetach: (SwingModifier.Node) -> Unit,
    ): Unit = lifecycleDiagnostics(diagnostics).watchRestore(this) { runDetach(node) }

    private fun lifecycleDiagnostics(diagnostics: SwingCompositionDiagnostics?): SwingCompositionDiagnostics? =
        if (node is PropertyModifierNode || node is StyleNode) null else diagnostics

    /** Checks the component of [holder] with [checkedTarget] before attaching, as the first attach does. */
    override fun prepareReattach(
        element: SwingModifier.Element,
        holder: SwingNodeHolder<*>,
    ) {
        checkedTarget(element as SwingModifier.NodeElement<*, *>, holder.component)
        super.prepareReattach(element, holder)
    }

    // Only a component element is paired with a component record.
    override fun reuse(incoming: SwingModifier.Element): Boolean {
        val declaration = incoming as? ImplicitDeclaration
        val next = declaration?.key?.element ?: incoming
        val reusable =
            canUpdate(this, next) &&
                element.reuse(node, next as SwingModifier.NodeElement<*, *>)
        if (reusable) element = element.javaClass.cast(next)
        return reusable
    }

    /**
     * Re-narrows the target and pushes the element this record currently holds onto the node.
     *
     * @param target the component the declaration is written against.
     * @param diagnostics where a failing write is reported, or `null` for none.
     */
    override fun refresh(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
    ): Boolean {
        val element = element
        val node = node
        var invalidates = false
        lifecycleDiagnostics(diagnostics).watchWrite(this) {
            // Re-checks the target type: the component is stable, but re-narrowing keeps the error path
            // identical to first apply.
            checkedTarget(element, target)
            if (node is CompositionLocalConsumerModifierNode && node !is PropertyModifierNode) {
                node.observeReads(OnLocalReadChanged) { invalidates = element.updateAndInvalidate(node) }
            } else {
                invalidates = element.updateAndInvalidate(node)
            }
        }
        return invalidates
    }

    companion object {
        /**
         * Checks the component of [holder] with [checkedTarget], creates a node for [element] and marks it
         * attached in the modifier of [holder], without running its `onAttach`.
         *
         * Typing [N] here keeps `create()`/`update()` together with no cast: the returned record holds the
         * concrete node, so a later recomposition pushes fresh data without re-narrowing the node's type.
         *
         * @param element the declaration the new record holds.
         * @param holder the holder whose component the node targets.
         * @param declaringNode the node declaring the record, or `null` for the outer modifier.
         */
        fun <T : Component, N : SwingModifier.ComponentNode<T>> mark(
            element: SwingModifier.NodeElement<T, N>,
            holder: SwingNodeHolder<*>,
            declaringNode: SwingModifier.Node? = null,
        ): ComponentNodeRecord<T, N> {
            checkedTarget(element, holder.component)
            val node = element.create()
            node.attach(holder)
            return ComponentNodeRecord(node, element, declaringNode)
        }
    }
}

/** The record of a [ParentLayoutNodeElement], whose node the parent's layout manager reads. */
internal class ParentLayoutNodeRecord(
    node: ParentLayoutNode,
    element: ParentLayoutNodeElement<*>,
    /** The declaring node, or null for the outer modifier. */
    declaringNode: SwingModifier.Node? = null,
) : NodeRecord<ParentLayoutNode, ParentLayoutNodeElement<*>>(node, element, declaringNode) {
    /** The family used by the shared store for this record. */
    override val nodeType: ModifierNodeType<*> get() = ParentLayoutNodeType

    override fun updateChanges(
        holder: SwingNodeHolder<*>,
        invalidates: Boolean,
    ): ModifierChanges =
        (if (invalidates) ModifierChanges.ListenerNeedsUpdatedNodes else ModifierChanges.None) +
            (if (holder.declaration.parentReads(node)) ModifierChanges.ParentLayoutUpdated else ModifierChanges.None)

    override fun reuse(incoming: SwingModifier.Element): Boolean {
        if (!canUpdate(this, incoming) || element != incoming) return false
        element = element.javaClass.cast(incoming)
        return true
    }

    /**
     * Detaches the node, then [withdraws][org.jetbrains.compose.swing.node.ParentDeclaration.withdrawLayoutNodes] it
     * from what the measuring parent of its component last received, even when the detach fails.
     */
    override fun detachWith(
        diagnostics: SwingCompositionDiagnostics?,
        runDetach: (SwingModifier.Node) -> Unit,
    ) {
        val declaration = node.holder?.declaration
        runEveryStep(
            { super.detachWith(diagnostics, runDetach) },
            { declaration?.withdrawLayoutNodes()?.revalidate() },
        )
    }

    @Suppress("UNCHECKED_CAST") // The record's node was created by an element of this element's class.
    override fun refresh(
        target: Component,
        diagnostics: SwingCompositionDiagnostics?,
    ): Boolean {
        val element = element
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
         * @param declaringNode the node declaring the record, or `null` for the outer modifier.
         */
        fun mark(
            element: ParentLayoutNodeElement<*>,
            holder: SwingNodeHolder<*>,
            declaringNode: SwingModifier.Node? = null,
        ): ParentLayoutNodeRecord {
            val node = element.create()
            checkDeclaration(node, element)
            node.attach(holder)
            return ParentLayoutNodeRecord(node, element, declaringNode)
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

    /** The occupied positions, including empty committed positions. */
    override val size: Int get() = records.size

    /**
     * How many positional records of the outer modifier the store holds. A positional record is never committed,
     * so it leaves the store when it is withdrawn and every one held is standing.
     */
    val positionalCount: Int
        get() {
            var count = 0
            records.fastForEach { if (it.isOuterPositional) count++ }
            return count
        }

    /** Maps declarations to records when the standing records alone cannot match the next modifier. */
    var positions: ModifierPositions? = null
        private set

    /** A single dormant style after property records whose indices follow directly from their order. */
    var trailingDormantStyle: StyleElement<*, *>? = null
        private set

    fun setPositions(
        positions: ModifierPositions?,
        trailingDormantStyle: StyleElement<*, *>? = null,
    ) {
        this.positions = positions
        this.trailingDormantStyle = trailingDormantStyle
    }

    fun compactDemandPositions(
        elements: List<SwingModifier.Element>,
        recordsByPosition: Array<NodeRecord<*, *>?>,
    ) {
        val trailingStyle = elements.lastOrNull() as? StyleElement<*, *>
        if (trailingStyle != null && elements.size >= 2 && recordsByPosition.last() == null) {
            elements.fastForEachIn(0 until elements.lastIndex) { element ->
                if (element !is PropertyElement<*>) return
            }
            setPositions(null, trailingStyle)
        }
    }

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
     * Copies the standing outer records so lifecycle callbacks can change the store during traversal.
     */
    fun standingOuter(): List<NodeRecord<*, *>> = standing(null, null)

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
     * Publishes a record before attachment, keeping a replaced or committed position.
     *
     * @param record the record to publish.
     * @param from the record whose position [record] takes, or `null` for none.
     */
    fun insert(
        record: NodeRecord<*, *>,
        from: NodeRecord<*, *>? = null,
    ) {
        if (!record.isStanding) record.commit()
        val index =
            records.indexOfFirst { standing ->
                val sameKey = record.key != null && record.key == standing.key
                val sameDeclaringNode =
                    record.nodeType === standing.nodeType && record.declaringNode === standing.declaringNode
                standing === record || standing === from || (sameKey && sameDeclaringNode)
            }
        if (index >= 0) {
            val standing = records[index]
            if (standing === record) return
            records[index] = record
            return
        }
        records.add(record)
    }

    private val NodeRecord<*, *>.isOuterPositional: Boolean get() = key == null && declaringNode == null

    /**
     * Withdraws a failed attachment without running its rollback callbacks.
     *
     * @param record the record to withdraw.
     */
    fun withdraw(record: NodeRecord<*, *>) {
        record.withdraw()
        val index = records.indexOfFirst { it === record }
        if (index >= 0) removeAt(index)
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
        val dropped = records.filter { it.nodeType === nodeType && it.declaringNode === declaringNode }
        dropped.asReversed().fastForEach { record ->
            removeAt(records.indexOfFirst { it === record })
            record.clear()
        }
    }

    /** Drops all records after modifier teardown. */
    fun clear() {
        records.clear()
        setPositions(null)
    }

    /** The physical order of declarations within this record store. */
    val order = DeclarationOrder()

    /** Ordering within this record store. */
    inner class DeclarationOrder {
        /**
         * Commits [ordered] among the records of one declaring node.
         *
         * @param declaringNode the node declaring the records, or `null` for the outer modifier.
         * @param nodeType the family of the child records ordered, or `null` for outer records.
         * @param ordered the records in their new order.
         */
        fun replace(
            declaringNode: SwingModifier.Node?,
            nodeType: ModifierNodeType<*>?,
            ordered: List<NodeRecord<*, *>>,
        ): Boolean {
            var moved = false
            var position = 0
            val surplus = ArrayList<Int>(0)
            records.fastForEachIndexed { index, record ->
                if (record.isOrderedFor(declaringNode, nodeType)) {
                    if (position >= ordered.size) {
                        surplus.add(index)
                    } else {
                        val next = ordered[position++]
                        if (record !== next) moved = true
                        records[index] = next
                    }
                }
            }
            surplus.asReversed().fastForEach { removeAt(it) }
            return moved
        }

        private fun NodeRecord<*, *>.isOrderedFor(
            declaringNode: SwingModifier.Node?,
            nodeType: ModifierNodeType<*>?,
        ): Boolean =
            this.declaringNode === declaringNode &&
                if (nodeType == null) key == null else this.nodeType === nodeType
    }

    /** Removes one occupied position without retaining its references. */
    private fun removeAt(index: Int) {
        records.removeAt(index)
        if (records.isEmpty()) setPositions(null)
    }
}

/**
 * The one callback every observed local read shares, so the observer keeps a single scope map for them. It
 * runs only while the node is attached, so the node's modifier state is still there.
 */
private val OnLocalReadChanged: (SwingModifier.ComponentNode<*>) -> Unit = { node ->
    node.holder?.modifierState?.refreshLocalConsumer(node)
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

    /** The linked style declarations, kept separately from their descriptor entries. */
    internal var firstStyle: StyleNode? = null

    /** The shared store, allocated by the first node installation and absent while this modifier has no records. */
    internal var records: NodeRecords? = null
        private set

    /** How many positional records the modifier holds. */
    internal val positionalCount: Int get() = records?.positionalCount ?: 0

    /**
     * Publishes a node without allocating storage for an empty modifier.
     *
     * @param record the record to publish.
     * @param replacing the record [record] replaces, or `null` for none.
     */
    internal fun insert(
        record: NodeRecord<*, *>,
        replacing: NodeRecord<*, *>? = null,
    ) {
        val records = records ?: NodeRecords().also { records = it }
        records.insert(record, replacing)
    }

    /**
     * Records the declaration whose application completed.
     *
     * @param modifier the declaration that was applied.
     */
    internal fun adopt(modifier: SwingModifier) {
        applied = modifier
        hasApplied = true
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
     * An [UnfinishedPass] from the start of a pass or a refresh of a consumer node until it returns. If one is left
     * behind because a write threw, it equals no declaration, so the next declaration is diffed. A style resolution
     * leaves it alone: the records it writes are marked by their owner, see [RecordWrites].
     */
    @Suppress("RememberedSwingModifier")
    // A demand update can replay the last successful declaration after a write fails.
    private var applied: SwingModifier = SwingModifier

    /** The last declaration an application completed, which a demand update replays when the last write failed. */
    internal val settledModifier: SwingModifier get() = (applied as? UnfinishedPass)?.settled ?: applied

    /** Whether the last application completed without leaving an unfinished write. */
    internal val finished: Boolean get() = applied !is UnfinishedPass

    /** The marks of the writes of the records, each kept by the owner of the records it marks. */
    internal val recordWrites = RecordWrites()

    /** [applied], or [SwingModifier] where the last write threw. */
    internal val declared: SwingModifier get() = if (applied is UnfinishedPass) SwingModifier else applied

    /**
     * Marks the records as holding no declaration until [applied] is written again, and returns what [applied] held.
     * A write that throws leaves the mark in place.
     */
    internal fun startWrite(): SwingModifier {
        val held = applied
        if (held !is UnfinishedPass) {
            applied = if (held === SwingModifier) UnfinishedPass.Empty else UnfinishedPass(held)
        }
        return held
    }

    private var properties: StyleableProperties? = null

    /** The state of the property update pass: whether one runs, and what it owes the declared-nodes listener. */
    internal val propertyUpdates = PropertyUpdates()

    /**
     * Runs [block], resolves the property slots against [holder]'s component, runs [afterResolve], and ends with
     * [PropertyUpdates.notifyDeclaredNodes]. The first failure of [block] or of the resolution propagates, with the
     * later one suppressed on it, and [afterResolve] runs only after both succeeded.
     *
     * An update that starts while another of this state is running is nested: it runs [block] and then [afterResolve]
     * at once, and leaves resolving and notifying to the update running, which does both once its own block ends, so
     * what the nested update changed is published with the outer one's.
     *
     * @param holder the component whose property slots are resolved.
     * @param changed whether the update changed the declared nodes without marking them, read once it has ended.
     * @param afterResolve runs once [block] and the resolution have succeeded.
     * @param block the update itself.
     */
    internal inline fun updateProperties(
        holder: SwingNodeHolder<*>,
        noinline changed: () -> Boolean = { false },
        crossinline afterResolve: () -> Unit = {},
        crossinline block: () -> Unit,
    ) {
        if (!propertyUpdates.begin()) {
            block()
            afterResolve()
            return
        }
        // Outside an apply batch and a snapshot delivery, the update is itself the delivery the owner flushes after, so
        // a request made inside it waits for its end.
        val owner = holder.owner
        if (owner != null && !owner.snapshotObserver.isDelivering && !owner.updateBatch.isRunning) {
            owner.deliverSnapshotChanges { runPropertyUpdate(holder, changed, afterResolve, block) }
        } else {
            runPropertyUpdate(holder, changed, afterResolve, block)
        }
    }

    internal fun propertySlots(): StyleableProperties = properties ?: StyleableProperties().also { properties = it }

    internal fun invalidatePropertyOrder() {
        properties?.invalidate()
    }

    internal fun resolveProperties(holder: SwingNodeHolder<*>) {
        properties?.resolve(this, holder)
    }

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

    /** The outer modifier records in reverse declaration order. */
    internal fun standingInUnwindOrder(): List<NodeRecord<*, *>> = records?.standingOuter()?.asReversed().orEmpty()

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
        val unwinding = records?.standing(ComponentNodeType, null)?.asReversed().orEmpty()
        try {
            unwinding.detachAll(diagnostics)
        } finally {
            unwinding.fastForEach { record ->
                records?.clear(ComponentNodeType, record.node)
                records?.clear(ParentLayoutNodeType, record.node)
            }
            records?.clear(ComponentNodeType, null)
        }
        return unwinding.isNotEmpty()
    }

    /** Updates a consumer after a local or style input it observed changes. */
    internal fun refreshLocalConsumer(node: SwingModifier.ComponentNode<*>) {
        val holder = node.holder ?: return
        val records = records ?: return
        val diagnostics = holder.owner?.diagnostics
        var changed = false
        var held: SwingModifier? = null
        updateProperties(holder, { changed }, afterResolve = { held?.let(::adopt) }) {
            if (node is StyleNode) {
                records.standing(ComponentNodeType, null).fastForEach { record ->
                    if (!record.isStanding || !record.isAttached) return@fastForEach
                    val style = record.node as? StyleNode
                    if (style?.isStale == true && refreshRecord(record, holder.component, diagnostics)) {
                        changed = true
                    }
                }
            } else {
                if (finished) held = startWrite()
                val record = records.fastFirstOrNull { it.isStanding && it.node === node }
                changed = record?.let { refreshRecord(it, holder.component, diagnostics) } == true
            }
        }
    }
}

/**
 * The property update pass of one [SwingModifierState]: whether one runs, whether it changed the declared nodes, and
 * whether the [DeclaredNodesListener] was last handed any.
 */
internal class PropertyUpdates {
    /** Whether the last notification handed the listener any nodes. */
    var handedNodes: Boolean = false

    /** Whether an update pass is running. */
    var running: Boolean = false
        private set
    private var declaredNodesChanged: Boolean = false
    private var notifying: Boolean = false

    /** Marks that the declared nodes changed, so the update pass in progress notifies the listener. */
    fun markDeclaredNodesChanged() {
        declaredNodesChanged = true
    }

    /** Starts an update pass, or returns `false` if one is already running. */
    fun begin(): Boolean {
        if (running) return false
        running = true
        return true
    }

    /** Ends the update pass started by [begin]. */
    fun end() {
        running = false
    }

    /** Returns whether the declared nodes changed since the last call, and clears the mark. */
    fun takeDeclaredNodesChanged(): Boolean {
        val changed = declaredNodesChanged
        declaredNodesChanged = false
        return changed
    }

    /**
     * Ends an update pass that changed the declared nodes: hands the component's [DeclaredNodesListener] the declared
     * nodes, then reports the end of the modifier update to the composition diagnostics. A notification that starts
     * while another is running - a listener updating this state - leaves the report to the outermost, which makes it
     * once.
     *
     * @param holder the component whose declared nodes are handed over.
     */
    fun notifyDeclaredNodes(holder: SwingNodeHolder<*>) {
        val wasNotifying = notifying
        notifying = true
        try {
            holder.notifyDeclaredNodes()
        } finally {
            notifying = wasNotifying
            reportUpdate(holder, wasNotifying)
        }
    }

    /** Ends an update pass that left the declared nodes alone, reporting the end of the modifier update only. */
    fun reportWithoutNodes(holder: SwingNodeHolder<*>) {
        reportUpdate(holder, notifying)
    }

    private fun reportUpdate(
        holder: SwingNodeHolder<*>,
        nested: Boolean,
    ) {
        if (nested) return
        holder.owner?.diagnostics?.let { diagnostics ->
            runReportingUncaught { diagnostics.afterModifierUpdate(holder.component) }
        }
    }
}

/** Marks a modifier update that has started and has yet to complete, retaining the declaration [settled] before it. */
internal class UnfinishedPass(
    val settled: SwingModifier,
) : SwingModifier {
    override fun <R> foldIn(
        initial: R,
        operation: (R, SwingModifier.Element) -> R,
    ): R = initial

    companion object {
        val Empty = UnfinishedPass(SwingModifier)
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
 * the batch, where [refreshLocalConsumers][org.jetbrains.compose.swing.node.refreshLocalConsumers] runs after every
 * node's update block and modifier diff, so the modifier writes last.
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
    updater.set(modifier) { if (!usedUp) applyModifierDiff(it) }
}

/** The pass [SwingModifierState.updateProperties] runs: [block], then the resolution, then [afterResolve]. */
internal inline fun SwingModifierState.runPropertyUpdate(
    holder: SwingNodeHolder<*>,
    noinline changed: () -> Boolean,
    crossinline afterResolve: () -> Unit,
    crossinline block: () -> Unit,
) {
    try {
        val failure = collectFailure(null, block)
        collectFailure(failure) { resolveProperties(holder) }?.let { throw it }
        afterResolve()
    } finally {
        propertyUpdates.end()
        if (propertyUpdates.takeDeclaredNodesChanged() || changed()) {
            propertyUpdates.notifyDeclaredNodes(holder)
        } else {
            propertyUpdates.reportWithoutNodes(holder)
        }
    }
}

/**
 * Applies [modifier] and publishes changes to the holder's declared nodes and parent layout.
 */
internal fun SwingNodeHolder<*>.applyModifierDiff(modifier: SwingModifier) {
    val state = modifierState ?: SwingModifierState().also { modifierState = it }
    val incoming = partitionModifier(modifier, state)
    if (state.demandInvalidated) {
        state.demandInvalidated = false
        state.forEachStyle(this) { it.restyle(replay = false) }
    }
    val multipleStyles = state.firstStyle?.nextStyle != null || incoming.hasMultipleStyles
    val previousStyleLayout = if (multipleStyles) declaration.parentLayoutElements else null
    val batch = owner?.updateBatch
    val previousState = batch?.diffingState
    batch?.diffingState = state
    var changes = ModifierChanges.None
    var reset = false
    var layoutChanges = ModifierChanges.ParentLayoutNodesAddedOrRemoved + ModifierChanges.ParentLayoutUpdated
    state.updateProperties(
        this,
        changed = { reset || changes.needsDeclaredNodes },
        afterResolve = { if (!state.finished) state.adopt(modifier) },
    ) {
        state.startWrite()
        try {
            val failure =
                collectFailure(null) {
                    if (state.takeKeys(incoming.keys)) {
                        state.records?.setPositions(null)
                        reset = state.unwindComponentNodes(owner?.diagnostics)
                        state.resolveProperties(this)
                    }
                    changes = updateModifierNodes(incoming.positional)
                    layoutChanges = changes.parentLayoutChanges
                }
            collectFailure(failure) {
                declaration.applyComponentLayout(incoming.resolved(), incoming.parentLayoutElements, layoutChanges)
            }?.let { throw it }
        } finally {
            batch?.diffingState = previousState
        }
        if (previousStyleLayout != null && previousStyleLayout != declaration.parentLayoutElements) {
            declaration.reapply()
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
    val incoming = ModifierPartition(state.positionalCount)
    modifier.foldIn(incoming) { partition, element ->
        partition.take(element)
        partition
    }
    incoming.inherit(implicitDeclarations(incoming.positional), state.records?.positions)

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
    val diagnostics = owner?.diagnostics
    val handedNodes = state.propertyUpdates.handedNodes
    val unwinding = state.standingInUnwindOrder()
    try {
        state.updateProperties(this, changed = { handedNodes }) {
            try {
                runEveryStep(
                    { if (reset) unwinding.fastForEach { it.node.reset() } },
                    { unwinding.detachAll(diagnostics) },
                    { declaration.withdrawLayoutNodes()?.let { if (reset) it.revalidate() } },
                )
            } finally {
                state.records?.clear()
            }
        }
    } finally {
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
