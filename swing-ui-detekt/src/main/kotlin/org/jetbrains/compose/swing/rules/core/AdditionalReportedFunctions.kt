// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression

/** Additional function declarations supplied by the host for one inspection. */
internal class AdditionalReportedFunctions(
    config: ComposeSwingRuleConfig,
) {
    private val declarations =
        config
            .valueOrDefault(
                "additionalReportedFunctions",
                emptyList(),
            ).filter(String::isNotBlank)
            .mapTo(mutableSetOf(), ::FqName)
    private val names = declarations.mapTo(mutableSetOf()) { it.shortName().asString() }

    /** Whether the call's spelling, including an import alias, warrants resolving its declaration. */
    fun mayMatch(expression: KtCallExpression): Boolean {
        val name = (expression.calleeExpression as? KtSimpleNameExpression)?.getReferencedName()
        if (names.isEmpty() || name == null) return false
        return name in names ||
            expression.containingKtFile.importDirectives.any {
                it.aliasName == name && it.importedFqName in declarations
            }
    }

    /** Returns the configured declaration that this function implements. */
    fun match(
        session: KaSession,
        symbol: KaFunctionSymbol,
    ): String? =
        with(session) {
            val named = symbol as? KaNamedFunctionSymbol ?: return null
            if (named.name.asString() !in names) return null

            fun configured(function: KaCallableSymbol): String? {
                val name = function.callableId?.asSingleFqName()
                return name?.takeIf { it in declarations }?.asString()
            }
            configured(named) ?: configured(named.fakeOverrideOriginal)
                ?: named.allOverriddenSymbols.firstNotNullOfOrNull(::configured)
        }
}
