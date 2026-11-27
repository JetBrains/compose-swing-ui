// Copyright 2023-2026 Nacho Lopez, JetBrains s.r.o., and contributors.
// SPDX-License-Identifier: Apache-2.0
package org.jetbrains.compose.swing.rules.runtime

import io.nlopez.compose.core.ComposeKtConfig
import io.nlopez.compose.core.ComposeKtVisitor
import io.nlopez.compose.core.Emitter
import io.nlopez.compose.core.report
import io.nlopez.compose.core.util.findAllChildrenByClass
import io.nlopez.compose.core.util.isInternal
import io.nlopez.compose.core.util.isPrivate
import io.nlopez.compose.core.util.isProtected
import org.jetbrains.compose.swing.rules.core.modifier.isComposable
import org.jetbrains.compose.swing.rules.psi.resolvesImportedName
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.psiUtil.getReceiverExpression
import org.jetbrains.kotlin.psi.psiUtil.isPublic
import org.jetbrains.kotlin.psi.psiUtil.parents

/** The compose-rules check for defaults declarations that are less visible than the composables that use them. */
internal class DefaultsVisibility : ComposeKtVisitor {
    override fun visitClassOrObject(
        clazz: KtClassOrObject,
        emitter: Emitter,
        config: ComposeKtConfig,
    ) {
        val defaultsName = clazz.name.orEmpty()
        val composableName = defaultsName.removeSuffix("Defaults")
        if (composableName.isEmpty() || composableName == defaultsName) return

        val required =
            clazz.containingKtFile
                .findAllChildrenByClass<KtFunction>()
                .filter { it.isComposable() && it.name == composableName && it.referencesDefaults(clazz) }
                .maxOfOrNull { it.defaultsVisibility } ?: return
        val actual = clazz.defaultsVisibility
        if (actual < required) {
            emitter.report(clazz, defaultsVisibilityMessage(defaultsName, composableName, actual, required))
        }
    }
}

private fun KtFunction.referencesDefaults(defaults: KtClassOrObject): Boolean =
    valueParameters.mapNotNull { it.defaultValue }.any { expression ->
        expression.findAllChildrenByClass<KtNameReferenceExpression>().any {
            it.getReferencedName() == defaults.name && it.namesDefaults(defaults)
        }
    }

private fun KtNameReferenceExpression.namesDefaults(defaults: KtClassOrObject): Boolean {
    val name = getReferencedName()
    val path = getReceiverExpression()?.let { "${it.text}.$name" } ?: name
    val root = path.substringBefore('.')
    val members = path.removePrefix(root)
    val rootDeclaration = visibleDeclaration(root)
    if (rootDeclaration === defaults) return members.isEmpty()
    val className = defaults.fqName?.asString()
    return when {
        className == null -> {
            false
        }

        rootDeclaration != null -> {
            rootDeclaration is KtClassOrObject && rootDeclaration.fqName?.asString() + members == className
        }

        else -> {
            val importedRoot = className.removeSuffix(members)
            className == path ||
                (className.endsWith(members) && containingKtFile.resolvesImportedName(root, importedRoot))
        }
    }
}

private fun KtNameReferenceExpression.visibleDeclaration(root: String): KtDeclaration? =
    parents.firstNotNullOfOrNull { scope ->
        when (scope) {
            is KtFunction -> {
                scope.valueParameters.firstOrNull { it.name == root && it.textOffset < textOffset }
            }

            is KtBlockExpression -> {
                scope.statements.filterIsInstance<KtNamedDeclaration>().lastOrNull {
                    it.name == root && it.textOffset < textOffset
                }
            }

            is KtClassOrObject -> {
                scope.declarations.firstOrNull { it.name == root }
                    ?: scope.primaryConstructorParameters.firstOrNull { it.name == root }
                    ?: (scope as? KtClass)?.companionObjects?.firstNotNullOfOrNull { companion ->
                        companion.declarations.firstOrNull { it.name == root }
                    }
            }

            else -> {
                null
            }
        }
    }

// Internal visibility ranks above protected visibility when comparing declarations across overloads.
private enum class DefaultsAccess {
    Unknown,
    Private,
    Protected,
    Internal,
    Public,
}

private val KtModifierListOwner.defaultsVisibility: DefaultsAccess
    get() =
        when {
            isPublic -> DefaultsAccess.Public
            isInternal -> DefaultsAccess.Internal
            isProtected -> DefaultsAccess.Protected
            isPrivate -> DefaultsAccess.Private
            else -> DefaultsAccess.Unknown
        }

private fun defaultsVisibilityMessage(
    defaultsName: String,
    composableName: String,
    actual: DefaultsAccess,
    required: DefaultsAccess,
): String =
    "`$defaultsName` has ${actual.name.lowercase()} visibility. The most visible `$composableName` " +
        "composable that uses it is ${required.name.lowercase()}, so some callers cannot access its defaults. " +
        "Make `$defaultsName` ${required.name.lowercase()}."
