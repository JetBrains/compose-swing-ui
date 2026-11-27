// Copyright 2026 Nacho Lopez
// SPDX-License-Identifier: Apache-2.0

package org.jetbrains.compose.swing.rules.runtime

import com.intellij.psi.util.PsiTreeUtil
import io.nlopez.compose.core.util.findAllChildrenByClass
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.psi.isEagerScopeFunctionLambda
import org.jetbrains.compose.swing.rules.psi.isResolvedCallToAnyNamed
import org.jetbrains.compose.swing.rules.psi.isResolvedCallToAnyOf
import org.jetbrains.compose.swing.rules.psi.isResolvedReadOf
import org.jetbrains.compose.swing.rules.psi.isSameResolvedValueAs
import org.jetbrains.compose.swing.rules.psi.resolvedPropertyInitializer
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.sourcePsiSafe
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.parents

/** Runs [StaleRememberUpdatedStateInRememberCheck] as a [ComposeSwingRule]. */
internal object StaleRememberUpdatedStateInRemember : ComposeSwingRule {
    override val id: String = "StaleRememberUpdatedStateInRemember"
    override val description: String = "rememberUpdatedState values should not be read eagerly in remember initializers"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Error
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid = StaleRememberUpdatedStateInRememberCheck(reporter)
}

// Upstream compose-rules structure, kept so later releases replay onto the fork without restructuring.

/** Reports `rememberUpdatedState` values that a `remember` initializer reads eagerly and so captures stale. */
@Suppress("ReturnCount", "TooManyFunctions")
internal class StaleRememberUpdatedStateInRememberCheck(
    private val reporter: ComposeSwingRuleReporter,
) : KtVisitorVoid() {
    override fun visitCallExpression(expression: KtCallExpression) {
        val calculation = expression.calculationLambda()?.bodyExpression ?: return
        if (!expression.isInsideComposableScope()) return
        val cacheFunction = expression.memoizingComposableName() ?: return
        reportStaleReads(expression, calculation, cacheFunction)
    }

    private fun KtProperty.toRememberUpdatedStateProperty(): RememberUpdatedStateProperty? {
        if (!isInsideComposableScope()) return null
        val readKind =
            if (hasDelegate()) {
                RememberUpdatedStateReadKind.DelegatedValue
            } else {
                RememberUpdatedStateReadKind.StateValue
            }
        val rememberUpdatedStateCall = (delegateExpression ?: initializer)?.rememberUpdatedStateCall() ?: return null
        if (!rememberUpdatedStateCall.isRememberUpdatedStateCall()) return null

        return RememberUpdatedStateProperty(
            property = this,
            readKind = readKind,
            sourceExpressions = rememberUpdatedStateCall.argumentExpressions(),
        )
    }

    private fun reportStaleReads(
        call: KtCallExpression,
        calculation: KtExpression,
        cacheFunction: String,
    ) {
        val keyExpressions by lazy(LazyThreadSafetyMode.NONE) { call.keyExpressions() }
        calculation.accept(
            object : KtTreeVisitorVoid() {
                override fun visitLambdaExpression(lambdaExpression: KtLambdaExpression) {
                    if (lambdaExpression.isEagerScopeFunctionLambda()) {
                        super.visitLambdaExpression(lambdaExpression)
                    }
                }

                override fun visitNamedFunction(function: KtNamedFunction) {
                    // Local functions defer reads until invocation.
                }

                override fun visitPropertyAccessor(accessor: KtPropertyAccessor) {
                    // Property getters defer reads until invocation.
                }

                override fun visitSimpleNameExpression(expression: KtSimpleNameExpression) {
                    if (expression.isPropertyDeclarationName()) return
                    val property =
                        expression
                            .resolvedProperty()
                            ?.takeIf { it.name == expression.getReferencedName() && it.isInScopeBefore(call) }
                            ?.toRememberUpdatedStateProperty() ?: return
                    if (property.isStaleRead(expression) && keyExpressions?.let { property.isKeyedBy(it) } == false) {
                        reporter.report(expression, staleReadMessage(cacheFunction))
                    }
                }
            },
        )
    }

    private fun KtSimpleNameExpression.resolvedProperty(): KtProperty? =
        runCatching {
            analyze(this) {
                mainReference.resolveToSymbol()?.sourcePsiSafe<KtProperty>()
                    ?: (resolveToCall() as? KaVariableAccessCall)?.symbol?.sourcePsiSafe<KtProperty>()
            }
        }.getOrNull()

    private fun KtProperty.isInScopeBefore(call: KtCallExpression): Boolean {
        if (containingFile != call.containingFile || textRange.startOffset >= call.textRange.startOffset) return false
        val scope =
            parents.firstOrNull { it is KtNamedFunction || it is KtPropertyAccessor || it is KtLambdaExpression }
        return scope != null && PsiTreeUtil.isAncestor(scope, call, true) &&
            parents.filterIsInstance<KtCallExpression>().none {
                it.isInsideComposableScope() && it.memoizingComposableName() != null
            }
    }

    private fun KtCallExpression.calculationLambda(): KtLambdaExpression? =
        valueArguments
            .firstOrNull { argument -> argument.argumentName().isInitializerArgumentName() }
            ?.getArgumentExpression() as? KtLambdaExpression
            ?: lambdaArguments.lastOrNull()?.getLambdaExpression()
            ?: valueArguments.lastOrNull()?.getArgumentExpression() as? KtLambdaExpression

    private fun RememberUpdatedStateProperty.isKeyedBy(keyExpressions: List<KtExpression>): Boolean =
        keyExpressions.asSequence().flatMap { it.localValues() }.any { keyExpression ->
            when (readKind) {
                RememberUpdatedStateReadKind.DelegatedValue -> {
                    (keyExpression as? KtSimpleNameExpression)?.isResolvedReadOf(property) == true
                }

                RememberUpdatedStateReadKind.StateValue -> {
                    keyExpression.isStateValueReadOf(property)
                }
            } ||
                sourceExpressions.any { source -> source.localValues().any { keyExpression.isSameResolvedValueAs(it) } }
        }

    private fun KtExpression.localValues(): Sequence<KtExpression> =
        generateSequence(this) { value ->
            (value as? KtSimpleNameExpression)
                ?.resolvedPropertyInitializer()
                ?.takeIf { it.textOffset < value.textOffset }
        }

    private fun RememberUpdatedStateProperty.isStaleRead(expression: KtSimpleNameExpression): Boolean =
        when (readKind) {
            RememberUpdatedStateReadKind.DelegatedValue -> true
            RememberUpdatedStateReadKind.StateValue -> expression.isStateValueReceiver()
        }

    private fun KtCallExpression.keyExpressions(): List<KtExpression>? {
        val saveable = isResolvedCallToAnyOf(setOf(ComposeFqNames.RememberSaveable))
        return valueArguments.flatMap { argument ->
            val name = argument.argumentName()
            val expression = argument.getArgumentExpression() ?: return null
            val keyArgument = if (saveable) name == null || name == "inputs" else name != "calculation"
            if (expression is KtLambdaExpression || !keyArgument) {
                emptyList()
            } else if (argument.getSpreadElement() != null || name.isArrayContainerArgumentName()) {
                expression.knownArrayContents() ?: return null
            } else {
                listOf(expression)
            }
        }
    }

    private fun KtExpression.knownArrayContents(): List<KtExpression>? {
        val reference = this as? KtSimpleNameExpression ?: return arrayLiteralContents()
        val property = reference.resolvedProperty()?.takeIf { it.isLocal } ?: return null
        val block = property.parent as? KtBlockExpression ?: return null
        var contents = property.initializer?.arrayLiteralContents() ?: return null
        for (statement in block.statements.dropWhile { it != property }.drop(1)) {
            if (PsiTreeUtil.isAncestor(statement, reference, false)) {
                val earlierUse = statement.arrayReferences(property).any { it.textOffset < reference.textOffset }
                return contents.takeUnless { earlierUse }
            }
            contents = statement.updatedArrayContents(property, contents) ?: return null
        }
        return null
    }

    private fun KtExpression.arrayLiteralContents(): List<KtExpression>? {
        val constructor = ((this as? KtDotQualifiedExpression)?.selectorExpression ?: this) as? KtCallExpression
        if (constructor?.isResolvedCallToAnyNamed(setOf("kotlin.arrayOf", "kotlin.emptyArray")) != true) return null
        return constructor.valueArguments.flatMap { argument ->
            val value = argument.getArgumentExpression() ?: return null
            if (argument.getSpreadElement() == null) listOf(value) else value.knownArrayContents() ?: return null
        }
    }

    private fun KtExpression.arrayReferences(property: KtProperty): Sequence<KtSimpleNameExpression> =
        findAllChildrenByClass<KtSimpleNameExpression>().filter {
            it.getReferencedName() == property.name && it.isResolvedReadOf(property)
        }

    private fun KtExpression.updatedArrayContents(
        property: KtProperty,
        keys: List<KtExpression>,
    ): List<KtExpression>? {
        val references = arrayReferences(property).take(2).count()
        if (references == 0) return keys
        if (references > 1 && (this is KtBinaryExpression || this is KtDotQualifiedExpression)) return null
        return when (this) {
            is KtBinaryExpression -> {
                contentsAfterAssignment(property, keys)
            }

            is KtDotQualifiedExpression -> {
                contentsAfterSet(property, keys)
            }

            is KtCallExpression -> {
                if (!isResolvedCallToAnyNamed(setOf("kotlin.run"))) return null
                val body = lambdaArguments.singleOrNull()?.getLambdaExpression()?.bodyExpression ?: return null
                body.statements.fold(keys) { current, statement ->
                    statement.updatedArrayContents(property, current) ?: return null
                }
            }

            else -> {
                null
            }
        }
    }

    private fun KtBinaryExpression.contentsAfterAssignment(
        property: KtProperty,
        keys: List<KtExpression>,
    ): List<KtExpression>? {
        if (operationToken != KtTokens.EQ) return null
        val target = left
        val value = right ?: return null
        if (target is KtSimpleNameExpression && target.isResolvedReadOf(property)) return value.arrayLiteralContents()
        if (target !is KtArrayAccessExpression) return null
        if ((target.arrayExpression as? KtSimpleNameExpression)?.isResolvedReadOf(property) != true) return null
        return keys.withUpdatedElement(target.indexExpressions.singleOrNull(), value)
    }

    private fun KtDotQualifiedExpression.contentsAfterSet(
        property: KtProperty,
        keys: List<KtExpression>,
    ): List<KtExpression>? {
        if ((receiverExpression as? KtSimpleNameExpression)?.isResolvedReadOf(property) != true) return null
        val call = selectorExpression as? KtCallExpression ?: return null
        if (call.calleeExpression?.text != "set") return null
        val arguments = call.argumentExpressions()
        return if (arguments.size == 2) keys.withUpdatedElement(arguments[0], arguments[1]) else null
    }

    private fun List<KtExpression>.withUpdatedElement(
        index: KtExpression?,
        value: KtExpression,
    ): List<KtExpression>? {
        val position = index?.text?.toIntOrNull()?.takeIf { it in indices } ?: return null
        return toMutableList().also { it[position] = value }
    }

    private fun KtCallExpression.argumentExpressions(): List<KtExpression> =
        valueArguments
            .mapNotNull { argument -> argument.getArgumentExpression() }

    private fun KtExpression.rememberUpdatedStateCall(): KtCallExpression? =
        when (this) {
            is KtCallExpression -> this
            is KtDotQualifiedExpression -> selectorExpression as? KtCallExpression
            else -> null
        }

    private fun KtValueArgument.argumentName(): String? = getArgumentName()?.asName?.asString()

    private fun String?.isInitializerArgumentName(): Boolean = this == "calculation" || this == "init"

    private fun String?.isArrayContainerArgumentName(): Boolean = this == "keys" || this == "inputs"

    private fun KtSimpleNameExpression.isPropertyDeclarationName(): Boolean =
        (parent as? KtProperty)?.nameIdentifier == this

    private fun KtSimpleNameExpression.isStateValueReceiver(): Boolean =
        (parent as? KtDotQualifiedExpression)?.isStateValueReadOf(this) == true

    private fun KtExpression.isStateValueReadOf(property: KtProperty): Boolean =
        (this as? KtDotQualifiedExpression)?.let { qualifiedExpression ->
            (qualifiedExpression.receiverExpression as? KtSimpleNameExpression)?.isResolvedReadOf(property) == true &&
                qualifiedExpression.selectorExpression?.text == "value"
        } == true

    private fun KtDotQualifiedExpression.isStateValueReadOf(receiver: KtSimpleNameExpression): Boolean =
        receiverExpression == receiver && selectorExpression?.text == "value"
}

private data class RememberUpdatedStateProperty(
    val property: KtProperty,
    val readKind: RememberUpdatedStateReadKind,
    val sourceExpressions: List<KtExpression>,
)

private enum class RememberUpdatedStateReadKind {
    DelegatedValue,
    StateValue,
}

private fun staleReadMessage(cacheFunction: String): String {
    val argument = if (cacheFunction == "rememberSaveable") "an input" else "a key"
    return "This code reads a `rememberUpdatedState` value directly inside `$cacheFunction`. " +
        "The cached result can keep the value read when it was created even after `rememberUpdatedState` receives " +
        "a new value. Add the source value as $argument to recalculate the result when it changes, " +
        "or defer the read in a lambda to get the latest value when it is used."
}
