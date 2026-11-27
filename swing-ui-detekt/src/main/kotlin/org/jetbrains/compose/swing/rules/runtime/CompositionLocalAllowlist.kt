// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.runtime

import io.nlopez.compose.core.util.declaresCompositionLocal
import org.jetbrains.compose.swing.rules.ComposeRulesConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtVisitorVoid

/** Reports a composition local declaration whose name is absent from the allowlist. */
internal object CompositionLocalAllowlist : ComposeSwingRule {
    override val id = "CompositionLocalAllowlist"
    override val description = "Declare composition locals for dependencies shared across a subtree"
    override val severity = ComposeSwingRule.Severity.Info
    override val activeByDefault = true
    override val requiresAnalysisApi = false

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid {
        val allowed = ComposeRulesConfig(config).getSet("allowedCompositionLocals", emptySet())
        return object : KtVisitorVoid() {
            override fun visitProperty(property: KtProperty) {
                val name = property.nameIdentifier
                if (property.declaresCompositionLocal && name?.text !in allowed) {
                    reporter.report(name ?: property, COMPOSITION_LOCAL_NOT_IN_ALLOWLIST_MESSAGE)
                }
            }
        }
    }
}

private const val COMPOSITION_LOCAL_NOT_IN_ALLOWLIST_MESSAGE =
    "This composition local is missing from `allowedCompositionLocals`. Pass the value as a parameter if only a few " +
        "children need it. Add the name to the allowlist if any descendant may need the value and can rely on a " +
        "useful default or an enclosing provider."
