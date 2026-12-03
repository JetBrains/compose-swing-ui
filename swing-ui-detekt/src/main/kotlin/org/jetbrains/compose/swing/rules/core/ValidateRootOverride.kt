// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.runtime.composeRuntimeResolves
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtVisitorVoid

/**
 * Reports an override of `java.awt.Container.isValidateRoot`, in any class or object, in a module where
 * `androidx.compose.runtime.Composable` resolves.
 *
 * `Container.isValidateRoot` promises that a change inside a validate root does not affect the layout of its parent.
 * `JScrollPane`, `JRootPane` and `JTextField` are validate roots because they absorb the change themselves. An override
 * that turns a validate root off lets revalidation reach the next validate root above it, often the window's root pane,
 * so a change inside can lay out all of those ancestors. An override that turns one on stops revalidation before it
 * reaches the host whose size depends on it, so a size change no longer reaches the parent through layout, and code
 * then has to carry it by hand, through a callback or a flag. The fix lets layout carry the size: the parent sizes its
 * child, and a container that must follow its content asks for it during its own validation.
 *
 * The rule runs in every source set of such a module. It resolves the overridden declarations, so it runs only under
 * the type-resolving tasks. An override that does not resolve is never reported.
 */
internal object ValidateRootOverride : ComposeSwingRule {
    override val id: String = "ValidateRootOverride"
    override val description: String = "Let layout carry a size change instead of overriding `isValidateRoot`"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitNamedFunction(function: KtNamedFunction) {
                val name = function.nameIdentifier ?: return
                val candidate =
                    function.name == IS_VALIDATE_ROOT.callableName.asString() &&
                        function.hasModifier(KtTokens.OVERRIDE_KEYWORD) && function.composeRuntimeResolves()
                if (candidate && analyze(function) { overridesContainer(function) }) reporter.report(name, MESSAGE)
            }
        }

    private fun KaSession.overridesContainer(function: KtNamedFunction): Boolean =
        function.symbol.allOverriddenSymbols.any { it.callableId == IS_VALIDATE_ROOT }
}

private val IS_VALIDATE_ROOT: CallableId =
    CallableId(ClassId.fromString("java/awt/Container"), Name.identifier("isValidateRoot"))

private const val MESSAGE: String =
    "This override changes where revalidation stops. Turned off, a change inside the container can lay out " +
        "its ancestors up to the next validate root; turned on, a size change inside no longer reaches the parent " +
        "through layout. Remove it and let layout carry the size: the parent sizes its child, and a container " +
        "that follows its content asks for it during its own validation."
