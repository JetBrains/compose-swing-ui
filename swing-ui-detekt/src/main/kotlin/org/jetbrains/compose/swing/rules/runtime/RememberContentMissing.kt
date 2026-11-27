// Copyright 2023 Nacho Lopez
// SPDX-License-Identifier: Apache-2.0
package org.jetbrains.compose.swing.rules.runtime

import io.nlopez.compose.core.ComposeKtConfig
import io.nlopez.compose.core.ComposeKtVisitor
import io.nlopez.compose.core.Decision
import io.nlopez.compose.core.Emitter
import org.jetbrains.compose.swing.rules.psi.hasComposableAnnotation
import org.jetbrains.compose.swing.rules.psi.reference
import org.jetbrains.compose.swing.rules.psi.resolvedCallFqName
import org.jetbrains.compose.swing.rules.psi.resolvesImportedName
import org.jetbrains.compose.swing.rules.runtime.RememberInComposition.isUnrememberedCall
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.parents
import io.nlopez.compose.rules.RememberContentMissing as UpstreamRememberContentMissing

/** Reports movable content created while composing without preserving its identity. */
internal class RememberContentMissing : ComposeKtVisitor {
    override fun visitComposable(
        function: KtFunction,
        emitter: Emitter,
        config: ComposeKtConfig,
    ) {
        val filter =
            Emitter { element, message, canBeAutoCorrected ->
                if (element is KtCallExpression && element.isUnrememberedFactory(function)) {
                    emitter.report(element, message, canBeAutoCorrected)
                } else {
                    Decision.Ignore
                }
            }
        UpstreamRememberContentMissing().visitComposable(function, filter, config)
    }

    private fun KtCallExpression.isUnrememberedFactory(owner: KtFunction): Boolean {
        val resolved = resolvedCallFqName()
        if (resolved != null) return resolved.asString() in FactoryNames && isUnrememberedCall()
        val scope =
            parents.takeWhile { it != owner }.firstNotNullOfOrNull { ancestor ->
                when (ancestor) {
                    is KtNamedFunction -> false
                    is KtLambdaExpression -> ancestor.composableLambdaInSource()
                    else -> null
                }
            }
        return scope != false && mayTargetRuntimeFactory()
    }

    private fun KtCallExpression.mayTargetRuntimeFactory(): Boolean {
        val reference = reference(null, FactoryNames)
        if (reference.isUnresolved || reference.fqName in FactoryNames) return true
        val name = calleeExpression?.text
        val unqualified = (parent as? KtQualifiedExpression)?.selectorExpression != this
        val importsFactory = unqualified && FactoryNames.any { containingKtFile.resolvesImportedName(name, it) }
        val parameters = reference.localFunction?.valueParameters
        return importsFactory && parameters != null &&
            (
                parameters.count { !it.hasDefaultValue() && !it.isVarArg } > valueArguments.size ||
                    parameters.none { it.typeReference?.typeElement is KtFunctionType }
            )
    }

    private fun KtLambdaExpression.composableLambdaInSource(): Boolean? {
        val annotated = parent as? KtAnnotatedExpression
        if (annotated?.hasComposableAnnotation() == true) return true
        return when (val owner = (annotated ?: this).parent) {
            is KtProperty -> {
                val type = owner.typeReference
                if (type == null) false else type.declaredComposableFunction()
            }

            is KtValueArgument -> {
                owner.sourceParameter()?.typeReference?.declaredComposableFunction()
            }

            else -> {
                null
            }
        }
    }

    private fun KtValueArgument.sourceParameter(): KtParameter? {
        val call = (parent as? KtCallExpression) ?: parent.parent as? KtCallExpression ?: return null
        val name = getArgumentName()?.asName?.asString()
        val function = call.reference(null, emptySet()).localFunction
        return function?.takeUnless { it.hasModifier(KtTokens.INLINE_KEYWORD) }?.valueParameters?.let { parameters ->
            when {
                name != null -> parameters.singleOrNull { it.name == name }
                this is KtLambdaArgument -> parameters.lastOrNull()
                else -> parameters.getOrNull(call.valueArguments.indexOf(this))
            }
        }
    }

    private fun KtTypeReference.declaredComposableFunction(): Boolean? =
        if (typeElement is KtFunctionType) hasComposableAnnotation() else null

    private companion object {
        val FactoryNames =
            setOf(
                "androidx.compose.runtime.movableContentOf",
                "androidx.compose.runtime.movableContentWithReceiverOf",
            )
    }
}
