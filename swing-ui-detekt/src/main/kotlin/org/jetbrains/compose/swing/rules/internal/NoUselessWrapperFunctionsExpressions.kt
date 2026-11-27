// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.internal

import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

internal fun KtExpression.recordParameterReferences(parameterCounts: MutableMap<String, Int>) {
    when (this) {
        is KtNameReferenceExpression -> {
            getReferencedName().takeIf { name -> name.isNotEmpty() }?.let { parameterName ->
                parameterCounts[parameterName] = parameterCounts.getOrDefault(parameterName, 0) + 1
            }
        }

        is KtDotQualifiedExpression -> {
            receiverExpression.recordParameterReferences(parameterCounts)
        }
    }
}
