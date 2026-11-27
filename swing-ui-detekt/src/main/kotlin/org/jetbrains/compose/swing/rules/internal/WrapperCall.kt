// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.internal

import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtReturnExpression

/** The one call that makes up a function's body, with the receiver it is made on, if any. */
internal data class WrapperCall(
    val receiver: KtExpression?,
    val call: KtCallExpression,
)

internal fun KtNamedFunction.singleWrapperCall(): WrapperCall? =
    bodyExpression
        ?.singleStatementOrExpression()
        ?.let { expression -> (expression as? KtReturnExpression)?.returnedExpression ?: expression }
        ?.asWrapperCall()

private fun KtExpression.singleStatementOrExpression(): KtExpression? {
    val block = this as? KtBlockExpression ?: return this
    return block.statements.singleOrNull()
}

private fun KtExpression.asWrapperCall(): WrapperCall? =
    when (this) {
        is KtCallExpression -> {
            WrapperCall(receiver = null, call = this)
        }

        is KtDotQualifiedExpression -> {
            (selectorExpression as? KtCallExpression)?.let { call ->
                WrapperCall(receiver = receiverExpression, call = call)
            }
        }

        else -> {
            null
        }
    }

internal fun WrapperCall.isPureParameterPassthrough(parameterNames: Set<String>): Boolean {
    val receiverIsPassthrough = receiver?.isParameterPassthroughExpression(parameterNames) ?: true
    val argumentsArePassthrough =
        call.valueArguments.all { argument ->
            argument.getArgumentExpression()?.isParameterPassthroughExpression(parameterNames) == true
        }
    return receiverIsPassthrough &&
        argumentsArePassthrough &&
        parameterReferenceCounts()
            .values
            .all { count -> count <= 1 }
}

internal fun WrapperCall.parameterReferenceCounts(): Map<String, Int> =
    buildMap {
        receiver?.recordParameterReferences(this)
        call.valueArguments.forEach { argument ->
            argument.getArgumentExpression()?.recordParameterReferences(this)
        }
    }
