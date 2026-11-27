// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.node

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList

/** The lambda literal whose receiver or parameter [symbol] is, or null when it is neither. */
internal fun scopeLiteral(symbol: KaSymbol): KtFunctionLiteral? {
    val owner = (symbol as? KaReceiverParameterSymbol)?.owningCallableSymbol?.psi
    return when (val declaration = owner ?: symbol.psi) {
        is KtFunctionLiteral -> declaration
        is KtParameter -> PsiTreeUtil.getParentOfType(declaration, KtFunctionLiteral::class.java)
        else -> null
    }
}

/** The object that the standard library scope function running [literal] works on, or null when it is not one. */
internal fun KaSession.scopeSubject(literal: KtFunctionLiteral): KtExpression? {
    val call = (literal.parent as? KtLambdaExpression)?.let { argumentCall(it) }
    val scope = call?.let { stdlibScopeCall(it) }
    return when {
        call == null || scope == null -> {
            null
        }

        scope.symbol.callableId
            ?.callableName
            ?.asString() == "with" -> {
            scope.valueArgumentMapping.entries
                .firstOrNull { it.value.name.asString() == "receiver" }
                ?.key
        }

        else -> {
            (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === call }?.receiverExpression
        }
    }
}

/** The call that [lambda] is an argument of, or null when it is not one. */
private fun argumentCall(lambda: KtLambdaExpression): KtCallExpression? {
    var parent = lambda.parent
    while (parent is KtLabeledExpression || parent is KtAnnotatedExpression) parent = parent.parent
    val owner = (parent as? KtValueArgument)?.parent
    return (if (owner is KtValueArgumentList) owner.parent else owner) as? KtCallExpression
}

/**
 * Whether [element] runs when [factory] does: it lies in the lambda body or in lambdas of inline functions only, and
 * in no local function or class.
 */
internal fun KaSession.runsInline(
    element: PsiElement,
    factory: KtLambdaExpression,
): Boolean {
    var current: PsiElement? = element.parent
    while (current != null && current !== factory) {
        val inline =
            when (current) {
                is KtNamedFunction, is KtClassOrObject -> false
                is KtLambdaExpression -> isInlineArgument(current)
                else -> true
            }
        if (!inline) return false
        current = current.parent
    }
    return current === factory
}

private fun KaSession.isInlineArgument(lambda: KtLambdaExpression): Boolean {
    val resolved = argumentCall(lambda)?.resolveToCall()?.successfulFunctionCallOrNull() ?: return false
    val parameter =
        resolved.valueArgumentMapping.entries
            .firstOrNull { PsiTreeUtil.isAncestor(it.key, lambda, false) }
            ?.value
    return (resolved.symbol as? KaNamedFunctionSymbol)?.isInline == true &&
        parameter?.symbol?.let { !it.isNoinline && !it.isCrossinline } == true
}
