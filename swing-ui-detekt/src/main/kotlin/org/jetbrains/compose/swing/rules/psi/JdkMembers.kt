// Copyright 2026 JetBrains s.r.o.
// SPDX-License-Identifier: Apache-2.0

package org.jetbrains.compose.swing.rules.psi

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin

/** Whether [symbol], or a callable it overrides, is declared by a `java.awt` or `javax.swing` class of the JDK. */
internal fun KaSession.isJdkMember(symbol: KaCallableSymbol?): Boolean =
    symbol != null && (listOf(symbol) + symbol.allOverriddenSymbols).any { it.isJdkUiDeclaration() }

/** Whether this callable is declared by a `java.awt` or `javax.swing` class that comes from a Java library. */
internal fun KaCallableSymbol.isJdkUiDeclaration(): Boolean {
    val pkg = callableId?.classId?.packageFqName?.asString()
    return origin == KaSymbolOrigin.JAVA_LIBRARY &&
        pkg != null && (pkg == "java.awt" || pkg == "javax.swing" || pkg.startsWith("javax.swing."))
}
