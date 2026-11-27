// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.internal

import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction

internal fun WrapperCall.isPrivateDelegateWithParameterDerivedArguments(
    function: KtNamedFunction,
    parameterNames: Set<String>,
): Boolean =
    call.resolvesToPrivateTopLevelFunctionInSameFile(function.containingKtFile) &&
        receiver == null &&
        call.valueArguments.all { argument ->
            argument.getArgumentExpression()?.isParameterDerivedExpression(parameterNames) == true
        } &&
        parameterReferenceCounts()
            .values
            .all { count -> count <= 1 }

private fun KtCallExpression.resolvesToPrivateTopLevelFunctionInSameFile(file: KtFile): Boolean =
    analyze(this) {
        val target = resolveToCall()?.singleFunctionCallOrNull()?.symbol as? KaNamedFunctionSymbol
        target != null &&
            target.location == KaSymbolLocation.TOP_LEVEL &&
            target.visibility == KaSymbolVisibility.PRIVATE &&
            (target.psi as? KtNamedFunction)?.containingKtFile == file
    }

internal fun KtExpression.isParameterPassthroughExpression(parameterNames: Set<String>): Boolean =
    when (this) {
        is KtNameReferenceExpression -> {
            getReferencedName() in parameterNames
        }

        is KtDotQualifiedExpression -> {
            receiverExpression.isParameterPassthroughExpression(parameterNames) &&
                (selectorExpression?.isVisibleMemberAccess() == true)
        }

        else -> {
            false
        }
    }

private fun KtExpression.isParameterDerivedExpression(parameterNames: Set<String>): Boolean =
    when (this) {
        is KtNameReferenceExpression -> {
            getReferencedName() in parameterNames
        }

        is KtDotQualifiedExpression -> {
            receiverExpression.isParameterDerivedExpression(parameterNames) &&
                (selectorExpression?.isVisibleDerivedMemberAccess() == true)
        }

        else -> {
            false
        }
    }

// A selector is a name or a call, never a qualified expression: `a.b.c` nests to the left.
private fun KtExpression.isVisibleMemberAccess(): Boolean =
    this is KtNameReferenceExpression && !resolvesToPrivateDeclaration()

private fun KtExpression.isVisibleDerivedMemberAccess(): Boolean =
    when (this) {
        is KtNameReferenceExpression -> {
            !resolvesToPrivateDeclaration()
        }

        is KtCallExpression -> {
            valueArguments.isEmpty() &&
                (calleeExpression as? KtNameReferenceExpression)?.resolvesToPrivateDeclaration() == false
        }

        else -> {
            false
        }
    }
