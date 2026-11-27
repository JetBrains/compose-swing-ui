// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.internal

import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtTypeReference

internal fun WrapperCall.isOverloadForwarder(function: KtNamedFunction): Boolean =
    receiver == null &&
        (call.calleeExpression as? KtNameReferenceExpression)
            ?.getReferencedName() == function.name &&
        (function.hasSameFileOverload() || resolvesToTopLevelOverloadInAnotherFile(function))

private fun KtNamedFunction.hasSameFileOverload(): Boolean =
    siblingFunctions().any { sibling -> sibling != this && sibling.belongsToSameCallableFamily(this) }

// The same-file siblings miss an overload of the same package declared in another file.
private fun WrapperCall.resolvesToTopLevelOverloadInAnotherFile(function: KtNamedFunction): Boolean =
    function.parent is KtFile &&
        analyze(call) {
            val target =
                call
                    .resolveToCall()
                    ?.singleFunctionCallOrNull()
                    ?.symbol
                    ?.psi as? KtNamedFunction
            target != null &&
                target != function &&
                target.belongsToSameCallableFamily(function)
        }

private fun KtNamedFunction.belongsToSameCallableFamily(function: KtNamedFunction): Boolean =
    name == function.name &&
        parameterSignature() != function.parameterSignature() &&
        hasSameCallableOwner(function)

private fun KtNamedFunction.hasSameCallableOwner(function: KtNamedFunction): Boolean {
    val owner = parent
    val functionOwner = function.parent
    return when {
        owner is KtClassBody || functionOwner is KtClassBody -> {
            owner == functionOwner
        }

        owner is KtFile && functionOwner is KtFile -> {
            containingKtFile.packageFqName == function.containingKtFile.packageFqName
        }

        else -> {
            false
        }
    }
}

private fun KtNamedFunction.siblingFunctions(): Sequence<KtNamedFunction> =
    when (val owner = parent) {
        is KtFile -> {
            owner.declarations.asSequence().filterIsInstance<KtNamedFunction>()
        }

        is KtClassBody -> {
            owner.declarations.asSequence().filterIsInstance<KtNamedFunction>()
        }

        else -> {
            emptySequence()
        }
    }

private fun KtNamedFunction.parameterSignature(): List<String> =
    listOf(receiverTypeReference?.normalizedSignatureText().orEmpty()) +
        valueParameters.map { parameter -> parameter.typeReference?.normalizedSignatureText().orEmpty() }

private fun KtTypeReference.normalizedSignatureText(): String = text.filterNot(Char::isWhitespace)
