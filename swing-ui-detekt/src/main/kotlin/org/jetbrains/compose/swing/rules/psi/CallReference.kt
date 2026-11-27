// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.psi

import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * What the rules know about a call's target: its [fqName] when one is found, the same-file function the call names
 * ([localFunction]), and whether a local, imported or same-file declaration took the name before the fallback lookup
 * ([shadowed]).
 */
internal data class CallReference(
    val fqName: String?,
    val localFunction: KtNamedFunction? = null,
    val shadowed: Boolean = false,
) {
    val isUnresolved: Boolean
        get() = fqName == null && !shadowed
}

internal val KtCallExpression.calleeName: String?
    get() = calleeExpression?.text?.removeSurrounding("`")

private fun KtFile.functionAt(
    fqName: String,
    local: KtNamedFunction? = null,
): KtNamedFunction? =
    local?.takeIf { it.fqName?.asString() == fqName }
        ?: declarations.filterIsInstance<KtNamedFunction>().singleOrNull { it.fqName?.asString() == fqName }

private fun KtCallExpression.visibleDeclarations(name: String): List<KtNamedDeclaration> {
    for (scope in parents) {
        val candidates =
            when (scope) {
                is KtBlockExpression -> scope.statements.filter { it.textOffset < textOffset }
                is KtClassBody -> scope.declarations
                is KtFunction -> scope.valueParameters + scope
                else -> continue
            }
        val matching = candidates.filterIsInstance<KtNamedDeclaration>().filter { it.name == name }
        if (matching.isNotEmpty()) return matching
    }
    return emptyList()
}

private fun KtFile.knownCallable(
    name: String,
    knownCallables: Set<String>,
): String? {
    val samePackage = "${packageFqName.asString()}.$name"
    if (samePackage in knownCallables) return samePackage
    val starImports =
        importDirectives
            .filter { it.isAllUnder }
            .mapNotNull { it.importedFqName?.asString() }
            .map { "$it.$name" }
            .distinct()
            .filter { it in knownCallables }
    return starImports.singleOrNull() ?: "kotlin.$name".takeIf { it in ScopeFunctions }
}

internal fun KtCallExpression.reference(
    resolvedFqName: String?,
    knownCallables: Set<String>,
): CallReference {
    val name = calleeName ?: return CallReference(resolvedFqName)
    val file = containingKtFile
    val receiver = (parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == this }?.receiverExpression
    val local = if (receiver == null) visibleDeclarations(name) else emptyList()
    val function = local.singleOrNull() as? KtNamedFunction

    return when {
        resolvedFqName != null -> {
            CallReference(resolvedFqName, file.functionAt(resolvedFqName, function))
        }

        receiver != null -> {
            val qualifiedName = "${receiver.text}.$name"
            CallReference(qualifiedName, file.functionAt(qualifiedName))
        }

        local.isNotEmpty() -> {
            CallReference(function?.fqName?.asString(), function, shadowed = true)
        }

        else -> {
            file.topLevelReference(name, knownCallables)
        }
    }
}

private fun KtFile.topLevelReference(
    name: String,
    knownCallables: Set<String>,
): CallReference {
    val imports =
        importDirectives
            .filter { !it.isAllUnder && it.importedName() == name }
            .mapNotNull { it.importedFqName?.asString() }
            .distinct()
    if (imports.isNotEmpty()) {
        val imported = imports.singleOrNull()
        return CallReference(imported, imported?.let { functionAt(it) }, shadowed = true)
    }

    val candidates = declarations.filter { it.name == name }
    val function = candidates.singleOrNull() as? KtNamedFunction
    return if (candidates.isNotEmpty()) {
        CallReference(function?.fqName?.asString(), function, shadowed = true)
    } else {
        CallReference(knownCallable(name, knownCallables))
    }
}

internal val ScopeFunctions = setOf("kotlin.also", "kotlin.apply", "kotlin.let", "kotlin.run", "kotlin.with")
