// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.node

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSmartCastedReceiverValue
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtThisExpression

/**
 * Whether a call with these receivers is made on the updater [receiver], as a member such as `reconcile` or an
 * extension such as `reconcileWithChildren`.
 */
internal fun KaSession.isOnUpdater(
    dispatchReceiver: KaReceiverValue?,
    extensionReceiver: KaReceiverValue?,
    receiver: KaSymbol,
): Boolean = isReceiver(dispatchReceiver, receiver) || isReceiver(extensionReceiver, receiver)

/**
 * Whether [value] is [receiver], as an implicit receiver or an explicit `this`, with or without a smart cast.
 */
internal fun KaSession.isReceiver(
    value: KaReceiverValue?,
    receiver: KaSymbol,
): Boolean =
    when (value) {
        is KaSmartCastedReceiverValue -> {
            isReceiver(value.original, receiver)
        }

        is KaImplicitReceiverValue -> {
            value.symbol == receiver
        }

        is KaExplicitReceiverValue -> {
            (KtPsiUtil.safeDeparenthesize(value.expression) as? KtThisExpression)
                ?.let { referencedSymbol(it.instanceReference) } == receiver
        }

        else -> {
            false
        }
    }
