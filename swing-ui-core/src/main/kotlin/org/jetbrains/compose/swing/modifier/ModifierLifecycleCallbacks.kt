// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import org.jetbrains.compose.swing.node.runReportingUncaught

/** Runs a lifecycle callback with the component's whole attached modifier visible. */
internal inline fun SwingModifierState.runLifecycleCallback(callback: () -> Unit) {
    val previous = inNodeLifecycleCallback
    inNodeLifecycleCallback = true
    try {
        callback()
    } finally {
        inNodeLifecycleCallback = previous
    }
}

/**
 * Finish detaching [node] before draining provider changes from `onDetach` so descendants resolve against
 * the remaining providers.
 */
internal fun SwingModifierState.detachNode(
    node: SwingModifier.Node,
    reportCallbackFailure: Boolean,
) {
    val previous = detaching
    detaching = true
    try {
        runLifecycleCallback {
            if (reportCallbackFailure) runReportingUncaught { node.onDetach() } else node.onDetach()
        }
    } finally {
        detaching = previous
    }
}

/**
 * Use [fresh] only when descendants will resolve providers as they attach. Descendants that stay attached
 * need a provider sweep to see changes.
 */
internal inline fun <T> SwingModifierState.duringFreshAttachment(
    fresh: Boolean = true,
    attach: () -> T,
): T {
    if (!fresh) return attach()
    val previous = attachingFresh
    attachingFresh = true
    try {
        return attach()
    } finally {
        attachingFresh = previous
    }
}
