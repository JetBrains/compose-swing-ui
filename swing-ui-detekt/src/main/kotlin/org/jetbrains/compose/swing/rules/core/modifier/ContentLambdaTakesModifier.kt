// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.modifier

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.hasComposableAnnotation
import org.jetbrains.compose.swing.rules.core.isInOverrideOrActualSignature
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.parents
import org.jetbrains.kotlin.psi.psiUtil.unwrapNullability

/**
 * Reports a parameter whose type is a `@Composable` function type that takes a `SwingModifier`, such as
 * `content: @Composable (SwingModifier) -> Unit`.
 *
 * A modifier the component builds and hands to caller code is shared between nodes: the caller decides which component
 * receives it, how many, and in which pass, so the component cannot promise one chain for one node, and a listener in
 * the chain attaches to each node it reaches. Give the lambda a scope receiver whose members build the chain where the
 * content applies it, like `BoxScope.matchParentSize()`.
 *
 * A function type counts when it returns `Unit` and its context parameters, receiver or value parameters include a
 * type that, with type aliases expanded, is `SwingModifier`, nullable or not, and it is composable when it carries
 * `androidx.compose.runtime.Composable`, written out, named through a type alias, or written as a function
 * class such as `Function2` with type arguments. A `SwingModifier` nested in a type argument, such as a
 * `List`, does not count, and neither does a function type that returns a value, such as a modifier factory.
 * Each such type is reported once, at the parameter's type; a function type nested in
 * a parameter type, in a type argument or in another function type, is checked at its own position.
 *
 * Only a parameter of a function or a constructor is checked, with a `val` constructor parameter at any
 * visibility. A local, a property, a return type and a type alias declaration are left alone, and a type
 * alias is reported at its uses, also when its expansion nests such a type in a type argument or another function
 * type. A type argument written at the use of an alias is reported at its own position, so the alias use itself
 * is reported only for what the alias adds: a use that writes type arguments is not searched through its
 * expansion. An `override` or `actual` is skipped, since the declaration it answers for
 * is reported instead.
 *
 * The rule resolves types, so it requires the Analysis API. A type that does not resolve is never reported. It
 * is reported as information, since a site that hands the modifier to exactly one node is correct and the rule
 * cannot tell it from a shared one.
 */
internal object ContentLambdaTakesModifier : ComposeSwingRule {
    override val id: String = "ContentLambdaTakesModifier"
    override val description: String = "A content lambda should not take a `SwingModifier`"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Info
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitTypeReference(typeReference: KtTypeReference) {
                val element = typeReference.typeElement?.unwrapNullability()
                val written = element is KtFunctionType || element is KtUserType
                if (!written || !typeReference.isParameterType() ||
                    typeReference.isInOverrideOrActualSignature()
                ) {
                    return
                }
                val writtenArguments = (element as? KtUserType)?.typeArguments?.size ?: 0
                val reported =
                    analyze(typeReference) {
                        val type = typeReference.type
                        if (type.abbreviation != null && writtenArguments == 0) {
                            argumentTakesModifier(type)
                        } else {
                            takesModifier(type)
                        }
                    }
                if (reported) {
                    reporter.report(typeReference, CONTENT_LAMBDA_TAKES_MODIFIER_MESSAGE)
                }
            }

            private fun KaSession.argumentTakesModifier(type: KaType): Boolean {
                val expanded = type.fullyExpandedType
                return takesModifier(type) ||
                    (
                        expanded is KaClassType &&
                            expanded.typeArguments.any { argument ->
                                argument.type?.let { argumentTakesModifier(it) } == true
                            }
                    )
            }

            private fun KaSession.takesModifier(type: KaType): Boolean {
                val expanded = type.fullyExpandedType
                val composableUnit =
                    expanded is KaFunctionType && expanded.hasComposableAnnotation() && expanded.returnType.isUnitType
                if (expanded !is KaFunctionType || !composableUnit) return false
                val parameters =
                    buildList {
                        addAll(expanded.contextParameterTypes())
                        expanded.receiverType?.let(::add)
                        addAll(expanded.parameterTypes)
                    }
                return parameters.any { isChain(it) }
            }
        }
}

/** Whether this type sits in a parameter of a function or constructor, however deep, and not in an alias. */
private fun KtTypeReference.isParameterType(): Boolean {
    val outermost = parents.filterIsInstance<KtTypeReference>().lastOrNull() ?: this
    val owner = (outermost.parent as? KtParameter)?.parent?.parent
    return parents.none { it is KtTypeAlias } && (owner is KtNamedFunction || owner is KtConstructor<*>)
}

private const val CONTENT_LAMBDA_TAKES_MODIFIER_MESSAGE =
    "This content lambda is given a modifier to apply. A modifier handed to caller code can end up on " +
        "several components, and a listener in it then attaches to each. Give the lambda a scope receiver " +
        "and define custom modifier extensions in that scope so callers can apply them to the intended child."
