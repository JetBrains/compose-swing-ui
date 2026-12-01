// Copyright 2023 Nacho Lopez
// SPDX-License-Identifier: Apache-2.0
// Adapted to the library's host-neutral rule API.

// Keeps the upstream compose-rules shape so later upstream fixes port as a minimal diff.
@file:Suppress("CyclomaticComplexMethod")

package org.jetbrains.compose.swing.rules.core.modifier

import com.intellij.psi.PsiElement
import io.nlopez.compose.core.util.composableLambdaTypes
import io.nlopez.compose.core.util.isComposableLambda
import io.nlopez.compose.core.util.isLambda
import io.nlopez.compose.core.util.lambdaTypes
import io.nlopez.compose.core.util.runIf
import org.jetbrains.compose.swing.rules.ComposeRulesConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.SwingContentEmission
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtVisitorVoid

/** Checks parameter order while preserving a composable's trailing lambda. */
internal object ParameterOrder : ComposeSwingRule {
    override val id = "ComposableParamOrder"
    override val description = "Parameters in Composable functions should be ordered correctly"
    override val severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault = true
    override val requiresAnalysisApi = false

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid {
        val composeConfig = ComposeRulesConfig(config)
        val customModifierTypes = config.customModifierTypes()
        val emission = SwingContentEmission(config)
        return object : KtVisitorVoid() {
            override fun visitElement(element: PsiElement) {
                if (element is KtFunction && element.isComposable()) {
                    reportParameterOrder(element, reporter, composeConfig, customModifierTypes, emission)
                }
            }
        }
    }

    private fun reportParameterOrder(
        function: KtFunction,
        reporter: ComposeSwingRuleReporter,
        config: ComposeRulesConfig,
        customModifierTypes: Set<String>,
        emission: SwingContentEmission,
    ) {
        val currentOrder = function.valueParameters
        val file = function.containingKtFile
        val lambdaTypes = file.lambdaTypes(config)
        val hasTrailingFunction = currentOrder.lastOrNull()?.typeReference?.isLambda(lambdaTypes) == true
        val trailingLambda = if (hasTrailingFunction) listOf(currentOrder.last()) else emptyList()
        val (withDefaults, withoutDefaults) =
            currentOrder.runIf(hasTrailingFunction) { dropLast(1) }.partition { it.hasDefaultValue() }
        val sortedWithDefaults = withDefaults.sortedBy { it.modifierOrder(customModifierTypes) }
        val properOrder = withoutDefaults + sortedWithDefaults + trailingLambda
        if (currentOrder == properOrder) return

        val last = properOrder.last()
        val lastType = last.typeReference
        val wouldMakeCallbackTrailing =
            !hasTrailingFunction && last.hasDefaultValue() && lastType?.isLambda(lambdaTypes) == true &&
                !lastType.isComposableLambda(lambdaTypes, file.composableLambdaTypes(config))
        // The author ended with a required parameter so the optional callback does not become trailing.
        val keepsCallbackNontrailing =
            wouldMakeCallbackTrailing && !currentOrder.last().hasDefaultValue() && withDefaults == sortedWithDefaults
        val message =
            when {
                keepsCallbackNontrailing -> {
                    // Keeping an optional callback nontrailing does not change where required parameters belong.
                    if (withoutDefaults != currentOrder.take(withoutDefaults.size)) {
                        requiredParametersFirstMessage(withoutDefaults)
                    } else {
                        return
                    }
                }

                wouldMakeCallbackTrailing && withDefaults.first() != sortedWithDefaults.first() &&
                    emission.count(function) > 0 -> {
                    ELEMENT_PARAMETER_ORDER_MESSAGE
                }

                else -> {
                    parameterOrderMessage(properOrder)
                }
            }
        reporter.report(function.nameIdentifier ?: function, message)
    }
}

private fun KtParameter.modifierOrder(customModifierTypes: Set<String>): Int =
    when {
        !typeReference.declaresModifier(customModifierTypes) -> 2
        name == "modifier" -> 0
        else -> 1
    }

private fun parameterOrderMessage(properOrder: List<KtParameter>): String =
    "The parameters of this composable are out of order. Consistent ordering makes composable calls easier to read. " +
        "Put required parameters first, followed by defaulted modifiers and other defaulted parameters. " +
        "Keep any trailing lambda last. Use this order: ${properOrder.joinToString { it.name.orEmpty() }}."

private fun requiredParametersFirstMessage(required: List<KtParameter>): String =
    "Required parameters should come before optional parameters so callers can pass them by position. " +
        "Start with ${required.joinToString { "`${it.name}`" }}."

private const val ELEMENT_PARAMETER_ORDER_MESSAGE =
    "The parameters of this element are out of order. Put required parameters first. Make the defaulted modifier " +
        "the first optional parameter so callers can pass it by position. Reserve trailing lambdas for content. " +
        "If callers must handle the event, make its callback required and place it before the modifier."
