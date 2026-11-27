// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.internal

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * Reports a function whose whole body is one call that only passes its parameters on.
 *
 * The call may be a plain call, a constructor call, or a call on a parameter or on a parameter's
 * member chain. Reordering, renaming or defaulting the parameters still counts as passing them on.
 * A private top-level function called with values derived from a parameter, such as
 * `render(item.name.asString())`, is reported as well.
 *
 * The rule skips these cases.
 *
 * - An `override` or `actual` function.
 * - An `operator` function because its call syntax is part of its API.
 * - A call that resolves to the function itself.
 * - A function with any annotation other than an opt-in marker.
 * - An `open`, `abstract` or interface member.
 * - An overload that forwards to a sibling of the same name.
 * - A same-type copy function whose parameters default to the receiver's own properties.
 * - A function that drops a parameter.
 * - A body with more than one statement.
 * - A call whose arguments transform, combine or reuse the parameters.
 * - A call that does not resolve to exactly one callable.
 * - A call to a declaration the wrapper's callers cannot reach.
 *
 * One private-target rule defines unreachable: the declaration the call reaches is `private`, is
 * declared inside a `private` class or object, or is reached through one (an explicit receiver such as
 * the `private` property or object of an implicit `invoke`, the SAM constructor of a `private` fun
 * interface, the constructor of a `private` class). The one exception is a `private` wrapper that
 * forwards to a `private` top-level function, which its callers can call directly. A `protected` member is
 * unreachable as well.
 *
 * A parameter counts as used only when a reference in the call resolves to that parameter, including as
 * the receiver of an implicit `invoke`. A private top-level function counts only when the call resolves
 * to it. A wrapper visible to a wider audience than its target (an `internal` target, or an opt-in
 * marker the wrapper does not carry) is not reported.
 */
internal object NoUselessWrapperFunctions : ComposeSwingRule {
    override val id: String = "NoUselessWrapperFunctions"
    override val description: String = "Functions should not wrap a call without adding behavior."
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = false
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitNamedFunction(function: KtNamedFunction) {
                val wrapperCall = function.singleWrapperCall()
                val parameterNames = function.valueParameters.mapNotNull { parameter -> parameter.name }.toSet()
                if (wrapperCall != null && function.hasUselessWrapper(wrapperCall, parameterNames)) {
                    reporter.report(function.nameIdentifier ?: function, message(function.name.orEmpty()))
                }
            }
        }

    private fun KtNamedFunction.hasUselessWrapper(
        wrapperCall: WrapperCall,
        parameterNames: Set<String>,
    ): Boolean =
        !hasModifier(KtTokens.OVERRIDE_KEYWORD) &&
            !hasModifier(KtTokens.OPERATOR_KEYWORD) &&
            // An `actual` declaration is required by its `expect` contract and cannot be inlined away.
            !hasModifier(KtTokens.ACTUAL_KEYWORD) &&
            !isAnnotatedEntryPoint() &&
            !isOverridableDispatchPoint() &&
            !wrapperCall.isOverloadForwarder(this) &&
            !wrapperCall.isCopyOfReceiver(this) &&
            wrapperCall.addsNoBehavior(this, parameterNames) &&
            wrapperCall.forwardsToReachableDeclaration(this)

    // A function that carries an annotation is part of an external contract, such as a framework/lifecycle
    // hook (e.g. `@AfterTest`), a generated-code entry point (`@GeneratedRuntimeApi`), a JVM-interop
    // marker, etc. Such a method is required to exist by that contract and cannot be inlined away, so
    // its forwarding body is not a removable wrapper.
    // An opt-in marker only narrows who may call the function, which the audience check already weighs.
    private fun KtNamedFunction.isAnnotatedEntryPoint(): Boolean =
        annotationEntries.any { entry -> !entry.isOptInMarker() }

    // An interface member or an open/abstract member is a polymorphic dispatch point whose forwarding
    // body is the overridable default, not a useless wrapper.
    private fun KtNamedFunction.isOverridableDispatchPoint(): Boolean =
        hasModifier(KtTokens.OPEN_KEYWORD) ||
            hasModifier(KtTokens.ABSTRACT_KEYWORD) ||
            (containingClassOrObject as? KtClass)?.isInterface() == true

    private fun WrapperCall.addsNoBehavior(
        function: KtNamedFunction,
        parameterNames: Set<String>,
    ): Boolean =
        isPureParameterPassthrough(parameterNames) ||
            isPrivateDelegateWithParameterDerivedArguments(function, parameterNames)
}

private fun message(name: String): String =
    "Function '$name' only passes its parameters on to another call. " +
        "Readers must open it to find that it does nothing of its own. " +
        "Call the target directly and remove the function."
