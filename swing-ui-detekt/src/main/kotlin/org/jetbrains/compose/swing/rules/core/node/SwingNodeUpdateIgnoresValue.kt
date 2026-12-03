// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.node

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Reports a `set(value) { … }` call in the `update` lambda of a `SwingNode` or `MenuNode` call whose block never reads
 * the value: no reference to the block's parameter, named or the implicit `it`, and none to an entry of a destructured
 * parameter.
 *
 * Such a block uses the value only to say that something changed, so the value goes around Compose instead of through
 * it. A composable is a function of its parameters and the snapshot state it reads, and the node applies each value
 * where it changes. The fix applies the value in the `set` block, or reads the state where the work runs so the
 * snapshot system records the read.
 *
 * A block that reads the value in any expression, including a comparison or a call argument, is not reported, and
 * neither is an `update(value) { … }` block. A value that cannot change is not reported either: a compile-time
 * constant, an entry of an enum such as `set(SortOrder.ASCENDING)`, or an `object` whose type is not nullable, such as
 * `set(Unit)`, applies only on the first pass. An `object` value of a nullable type is reported, because the value
 * changes between `null` and the `object`. A block passed as anything but a lambda literal is not checked.
 *
 * The rule resolves calls and symbols, so it runs only under the type-resolving tasks (`detektMain`,
 * `detektTest`, `detektTestFixtures`). A call that does not resolve is never reported.
 */
internal object SwingNodeUpdateIgnoresValue : ComposeSwingRule {
    override val id: String = "SwingNodeUpdateIgnoresValue"
    override val description: String = "A `set` block in a node updater should apply the value it is given"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                if (!expression.mayBeNodeCall()) return
                analyze(expression) { ignoringSetCalls(expression) }.forEach { reporter.report(it, MESSAGE) }
            }
        }

    private fun KaSession.ignoringSetCalls(call: KtCallExpression): List<KtCallExpression> =
        nodeUpdate(call)
            ?.blocks
            .orEmpty()
            .filterNot { readsValue(it.block) }
            .mapNotNull { it.block.getStrictParentOfType<KtCallExpression>() }
            .filter { setsChangingValue(it) }

    /** Whether [call] is the updater's `set` with a value that can change: no constant and no `object`. */
    private fun KaSession.setsChangingValue(call: KtCallExpression): Boolean {
        val set =
            call
                .resolveToCall()
                ?.successfulFunctionCallOrNull()
                ?.takeIf { it.symbol.callableId?.callableName == SET }
        val value = set?.argumentExpression(VALUE)
        return value != null && value.evaluate() == null && !isEnumEntry(value) && !isNonNullObject(value)
    }

    private fun KaSession.isEnumEntry(value: KtExpression): Boolean =
        referencedSymbol((value as? KtQualifiedExpression)?.selectorExpression ?: value) is KaEnumEntrySymbol

    private fun KaSession.isNonNullObject(value: KtExpression): Boolean {
        val type = value.expressionType as? KaClassType ?: return false
        val kind = (type.symbol as? KaClassSymbol)?.classKind
        return !type.isMarkedNullable && (kind == KaClassKind.OBJECT || kind == KaClassKind.COMPANION_OBJECT)
    }

    private fun KaSession.readsValue(block: KtLambdaExpression): Boolean {
        val parameter = block.functionLiteral.valueParameters.singleOrNull()
        val values: Set<KaSymbol> =
            parameter
                ?.destructuringDeclaration
                ?.entries
                ?.mapTo(mutableSetOf()) { it.symbol }
                ?: block.functionLiteral.symbol.valueParameters
                    .toSet()
        return block.bodyExpression
            ?.collectDescendantsOfType<KtNameReferenceExpression>()
            .orEmpty()
            .any { referencedSymbol(it) in values }
    }
}

private val SET: Name = Name.identifier("set")

private val VALUE: Name = Name.identifier("value")

private const val MESSAGE: String =
    "This `set` block never reads its value, so the value only says that something changed. A composable is a " +
        "function of its parameters and the state it reads, so input taken from elsewhere goes around Compose. " +
        "Pass the value the component shows and apply it in the block, or read the state where the work runs."
