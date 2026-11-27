// Copyright 2026 Nacho Lopez
// SPDX-License-Identifier: Apache-2.0

// Adapted from compose-rules.

package org.jetbrains.compose.swing.rules.runtime

import org.jetbrains.compose.swing.rules.psi.isResolvedCallToAnyOf
import org.jetbrains.compose.swing.rules.psi.resolvedCallFqName
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.psi.KtCallExpression

internal fun KtCallExpression.isComposableCall(): Boolean = runCatching {
    analyze(this) {
        val call = this@isComposableCall.resolveToCall()?.successfulFunctionCallOrNull() ?: return@analyze false
        call.symbol.hasComposableAnnotation() ||
            calleeExpression?.expressionType?.hasComposableAnnotation() == true
    }
}.getOrDefault(false)

internal fun KtCallExpression.isReadOnlyComposableCall(): Boolean = runCatching {
    analyze(this) {
        val call = this@isReadOnlyComposableCall.resolveToCall()?.successfulFunctionCallOrNull() ?: return@analyze false
        call.symbol.hasReadOnlyComposableAnnotation()
    }
}.getOrDefault(false)

internal fun KtCallExpression.isRememberUpdatedStateCall(): Boolean =
    isResolvedCallToAnyOf(setOf(ComposeFqNames.RememberUpdatedState))

internal fun KtCallExpression.memoizingComposableName(): String? {
    val name = resolvedCallFqName() ?: return null
    return when (name) {
        ComposeFqNames.Remember, ComposeFqNames.RememberSaveable, ComposeFqNames.Retain -> name.shortName().asString()
        else -> null
    }
}
