/*
 * Copyright 2022 The Android Open Source Project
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
 * Adapted from androidx.compose.ui.node.DelegatingNode. See META-INF/NOTICE.
 */

package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.core.checkEventDispatchThread
import org.jetbrains.compose.swing.core.collectFailure
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.detachReportingCallbackFailure
import org.jetbrains.compose.swing.modifier.detachWithLifecycle
import org.jetbrains.compose.swing.modifier.markDeclaredNodesChanged
import org.jetbrains.compose.swing.modifier.visitInPlace
import java.awt.Component

/**
 * A component node that owns other node instances. Delegates attach, detach and reset with it.
 *
 * Preinstalled delegates run [SwingModifier.Node.onAttach] before their delegator, the most recently added first,
 * and [SwingModifier.Node.onDetach] after it, in reverse of the order added. Nested delegates follow the same
 * order at every level. Delegates contribute immediately after their delegator in the
 * order added. A delegate added during attachment is visible to later nodes' attachment callbacks.
 */
public open class DelegatingNode<T : Component> : SwingModifier.ComponentNode<T>() {
    /** The most recently added delegate; each delegate's `child` is the one added before it. */
    internal var delegate: SwingModifier.Node? = null

    /** Makes [node] the most recently added delegate. */
    internal fun link(node: SwingModifier.Node) {
        node.child = delegate
        delegate = node
        node.parent = this
    }

    /** Runs [detach] on [node], then removes [node] from the delegates wherever it is, even when [detach] throws. */
    private inline fun release(
        node: SwingModifier.Node,
        detach: (SwingModifier.Node) -> Unit,
    ) {
        try {
            detach(node)
        } finally {
            if (node.parent === this) {
                var previous: SwingModifier.Node? = null
                var next = delegate
                while (next !== node) {
                    previous = next
                    next = checkNotNull(next) { "Could not find delegate: $node" }.child
                }
                if (previous == null) delegate = node.child else previous.child = node.child
                node.child = null
                node.parent = null
            }
        }
    }

    /**
     * Adds [node] and returns it. A delegate added before attachment attaches with this node.
     * On an attached node, call on the Event Dispatch Thread. The delegate attaches before this returns.
     * If its attachment callback throws, the delegate detaches and the failure propagates.
     *
     * @param node a node that can target the same component. Adding an existing delegate has no effect.
     * @throws IllegalStateException if the node belongs to another delegator or is attached on its own.
     */
    protected fun <N : SwingModifier.Node> delegate(node: N): N {
        if (isAttached) checkEventDispatchThread()
        if (node.parent !== this) {
            requireDelegable(node)
            link(node)
            holder?.let { attachedHolder ->
                val failure =
                    collectFailure(null) {
                        node.attach(attachedHolder)
                        node.runAttachLifecycle()
                    }
                if (failure != null) {
                    collectFailure(failure) { release(node, SwingModifier.Node::detachWithLifecycle) }
                    throw failure
                }
                node.markChanged()
                publishEdit()
            }
        }
        return node
    }

    /**
     * Stops delegating to [node]. If attached, it runs its detach callback and detaches before this returns.
     *
     * @param node a node returned by [delegate].
     * @throws IllegalStateException if [node] is not a delegate of this node.
     */
    protected fun undelegate(node: SwingModifier.Node) {
        if (isAttached) checkEventDispatchThread()
        check(node.parent === this) { "Could not find delegate: $node" }
        node.markChanged()
        try {
            release(node, SwingModifier.Node::detachReportingCallbackFailure)
        } finally {
            publishEdit()
        }
    }

    /** Visits the delegates in the order they were added. */
    internal fun forEachImmediateDelegate(block: (SwingModifier.Node) -> Unit) {
        fun visitOldestFirst(node: SwingModifier.Node) {
            node.child?.let(::visitOldestFirst)
            block(node)
        }
        delegate?.let(::visitOldestFirst)
    }

    override fun attach(holder: SwingNodeHolder<*>) {
        super.attach(holder)
        forEachDelegate { it.attach(holder) }
    }

    override fun detach() {
        var failure: Throwable? = null
        forEachDelegate { failure = collectFailure(failure) { it.detach() } }
        collectFailure(failure) { super.detach() }?.let { throw it }
    }

    override fun reset() {
        super.reset()
        forEachDelegate { it.reset() }
    }
}

/** Runs the attach callbacks of this node's delegates, the most recently added first, and then its own, once. */
internal fun SwingModifier.Node.runAttachLifecycle() {
    check(isAttached) { "attach(holder) must run before runAttachLifecycle()" }
    if (this is DelegatingNode<*>) forEachDelegate { it.runAttachLifecycle() }
    if (lifecycleStarted) return
    lifecycleStarted = true
    onAttach()
}

/**
 * Runs the detach callback of this node where [runAttachLifecycle] started it, and then those of its delegates, which
 * may remove one another meanwhile. A throw propagates, or is reported to the uncaught-exception handler where
 * [reportingCallbackFailure] is set.
 */
internal fun SwingModifier.Node.runDetachLifecycle(reportingCallbackFailure: Boolean) {
    check(isAttached) { "The modifier node is detached multiple times" }
    var failure =
        collectFailure(null) {
            if (lifecycleStarted) {
                lifecycleStarted = false
                if (reportingCallbackFailure) runReportingUncaught { onDetach() } else onDetach()
            }
        }
    if (this is DelegatingNode<*>) {
        forEachDelegate { failure = collectFailure(failure) { it.runDetachLifecycle(reportingCallbackFailure) } }
    }
    failure?.let { throw it }
}

/**
 * Visits the delegates present at the start, the most recently added first. A callback may remove the visited
 * delegate or any other one; removed delegates that were not yet visited are skipped, added ones are not visited.
 */
private inline fun DelegatingNode<*>.forEachDelegate(block: (SwingModifier.Node) -> Unit) {
    val visiting = ArrayList<SwingModifier.Node>()
    var node = delegate
    while (node != null) {
        visiting.add(node)
        node = node.child
    }
    for (visited in visiting) {
        if (visited.parent === this) block(visited)
    }
}

private fun DelegatingNode<*>.requireDelegable(node: SwingModifier.Node) {
    check(node.parent == null) { "Cannot delegate to an already delegated node" }
    check(!node.isAttached) { "Cannot delegate to an already attached node" }
    var ancestor: SwingModifier.Node? = this
    while (ancestor != null) {
        check(ancestor !== node) { "A node cannot delegate to itself or an ancestor" }
        ancestor = ancestor.parent
    }
}

/** Marks the property contributions of [this] and its delegates changed. */
private fun SwingModifier.Node.markChanged() {
    visitInPlace { it.markPropertyChange() }
}

/**
 * Hands the declared nodes over and resolves the properties of the component after a delegate was added or removed.
 * Inside a property update of the node's modifier that update publishes as it ends; outside one, an update here does.
 */
private fun DelegatingNode<*>.publishEdit() {
    val holder = holder ?: return
    val state = holder.modifierState ?: return
    if (holder.owner?.updateBatch?.markDeclaredNodesChanged(state) != true) {
        state.updateProperties(holder) { holder.markDeclaredNodesChanged() }
    }
}
