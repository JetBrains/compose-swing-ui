// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.psi

import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.parents

internal fun KtAnnotated.hasComposableAnnotation(): Boolean = annotationEntries.any { it.isComposableAnnotation() }

/**
 * Whether [this] is `@Composable`, written by its own name or, unqualified, by an alias the file imports it
 * under. A class declared under the alias's name shadows the import inside the class that declares it, or
 * that declares the companion that does. A top-level class does not: the import wins over it.
 */
internal fun KtAnnotationEntry.isComposableAnnotation(): Boolean {
    val name = shortName?.asString() ?: return false
    return name == "Composable" ||
        (
            typeReference?.text == name &&
                containingKtFile.importDirectives.any {
                    it.aliasName == name && it.importPath?.fqName?.asString() == "androidx.compose.runtime.Composable"
                } &&
                !declaresClassNamed(name)
        )
}

private fun KtAnnotationEntry.declaresClassNamed(name: String): Boolean =
    parents
        .filterIsInstance<KtClassOrObject>()
        .flatMap { owner -> owner.declarations + owner.companionObjects.flatMap { it.declarations } }
        .any { it is KtClassOrObject && it.name == name }
