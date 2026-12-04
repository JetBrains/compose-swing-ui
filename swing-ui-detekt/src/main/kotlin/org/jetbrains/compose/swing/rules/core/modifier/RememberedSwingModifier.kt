// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.modifier

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.hasComposableAnnotation
import org.jetbrains.compose.swing.rules.runtime.ComposeFqNames
import org.jetbrains.compose.swing.rules.runtime.ExecutionSite
import org.jetbrains.compose.swing.rules.runtime.ExecutionSites
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a `SwingModifier` that is remembered across recompositions, held in a property, or applied to more than
 * one node.
 *
 * A modifier can depend on the lifecycle of the component it is applied to, so it is built where it is applied. A
 * builder that takes a lambda reads the latest one, so a kept modifier also holds the callbacks and values of the
 * pass that built it.
 *
 * The forms below are reported. A call of `remember`, `rememberSaveable` or `retain` is reported at the call when its
 * result type is a `SwingModifier`, `SwingModifier.Companion` or a nullable of either. A property that stores such a
 * chain, a top-level or member `val` or `var` with an initializer, a delegate or `lateinit`, or a primary
 * constructor `val` or `var`, is reported at its declaration. A local `val` or `var` that holds a modifier, with an
 * initializer and written in composable code, is reported at its declaration when it is passed to two composable
 * calls that can both run in one pass. Reads in different branches of one `if` or `when` run exclusively and count
 * as one, and so do reads under a condition and its negation when that condition is one `val` or parameter, and so
 * does a read in a branch that ends in `return` or `throw` with one in a later statement of the same block.
 *
 * Not reported are a `remember`, `rememberSaveable` or `retain` of a `SwingModifier.Element` in a builder, a function
 * that extends `SwingModifier` and returns one, which can keep an element for its own arguments (the nearest enclosing
 * `fun` decides: a lambda in between is skipped, and a property accessor in between ends the search); a top-level or
 * member property that holds an element; a `remember` of state, a listener object or a lambda, which is what a modifier
 * is built from; a property with a getter and no backing field, which builds the chain on each read; a property of a
 * class that is itself a `SwingModifier`, where the chain implementation holds the chains it combines; and a local that
 * one node reads. A local counts only where it is itself the modifier a node takes, directly or as a branch result or
 * an operand of `then`: a chain derived from it, as in `base.padding(1)`, and a read in a condition do not count. A
 * local `by` delegate is declared afresh on each pass and is left alone, and a `remember` of a state that wraps a
 * modifier is not seen through.
 *
 * A call that does not resolve is never reported, and a `remember` imported under another name is not found. The
 * rule resolves types, so it runs only under the type-resolving detekt tasks.
 */
internal object RememberedSwingModifier : ComposeSwingRule {
    override val id: String = "RememberedSwingModifier"
    override val description: String = "A `SwingModifier` should be built where it is applied, not kept or shared"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val remembering = setOf("remember", "rememberSaveable", "retain")
    private val rememberers get() =
        setOf(
            ComposeFqNames.Remember,
            ComposeFqNames.RememberSaveable,
            ComposeFqNames.Retain,
        )

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                if (expression.calleeExpression?.text !in remembering) return
                val remembered =
                    runCatching { analyze(expression) { remembersModifier(expression) } }.getOrDefault(false)
                if (remembered) {
                    reporter.report(expression, REMEMBERED_MODIFIER_MESSAGE)
                }
            }

            override fun visitProperty(property: KtProperty) {
                val message =
                    runCatching {
                        analyze(property) { if (property.isLocal) sharedMessage(property) else heldMessage(property) }
                    }.getOrNull() ?: return
                reporter.report(property, message)
            }

            override fun visitParameter(parameter: KtParameter) {
                if (!parameter.hasValOrVar()) return
                val message =
                    runCatching {
                        analyze(parameter) {
                            heldMessage(parameter.symbol.returnType, parameter.containingClassOrObject)
                        }
                    }.getOrNull() ?: return
                reporter.report(parameter, message)
            }
        }

    private fun KaSession.remembersModifier(call: KtCallExpression): Boolean {
        val id =
            call
                .resolveToCall()
                ?.successfulFunctionCallOrNull()
                ?.symbol
                ?.callableId ?: return false
        val type = call.expressionType
        return id.asSingleFqName() in rememberers &&
            holdsModifier(type) &&
            !(holdsElement(type) && isInBuilder(call))
    }

    /** Whether the nearest `fun` around [call], skipping lambdas and stopping at a property accessor, is a builder. */
    private fun KaSession.isInBuilder(call: KtCallExpression): Boolean {
        val function =
            PsiTreeUtil.getParentOfType(call, KtNamedFunction::class.java, KtPropertyAccessor::class.java)
                as? KtNamedFunction ?: return false
        val symbol = function.symbol
        return holdsModifier(symbol.receiverParameter?.returnType) && holdsModifier(symbol.returnType)
    }

    private fun KaSession.sharedMessage(property: KtProperty): String? =
        if (
            holdsModifier(property.symbol.returnType) &&
            property.hasInitializer() &&
            with(LocalApplications) { isAppliedTwice(property) }
        ) {
            SHARED_MODIFIER_MESSAGE
        } else {
            null
        }

    private fun KaSession.heldMessage(property: KtProperty): String? =
        property
            .takeIf { it.hasInitializer() || it.hasDelegate() || it.hasModifier(KtTokens.LATEINIT_KEYWORD) }
            ?.let { heldMessage(it.symbol.returnType, it.containingClassOrObject) }

    private fun KaSession.heldMessage(
        type: KaType,
        owner: KtClassOrObject?,
    ): String? =
        if (holdsNonElementModifier(type) && !isChain(owner)) {
            HELD_MODIFIER_MESSAGE
        } else {
            null
        }

    /** Whether [owner], or the class a companion belongs to, is itself a chain, so its properties are the chain. */
    private fun KaSession.isChain(owner: KtClassOrObject?): Boolean {
        val chain = if (owner is KtObjectDeclaration && owner.isCompanion()) owner.containingClassOrObject else owner
        return (chain?.symbol as? KaClassSymbol)?.defaultType?.isSubtypeOf(swingModifier) == true
    }
}

private val swingModifier = ClassId.topLevel(FqName(SWING_MODIFIER_FQN))
private val swingModifierElement = ClassId(FqName(SWING_MODIFIER_PACKAGE), FqName("$SWING_MODIFIER.Element"), false)

private fun KaSession.holdsModifier(type: KaType?): Boolean =
    (type?.fullyExpandedType as? KaClassType)?.isSubtypeOf(swingModifier) == true

private fun KaSession.holdsElement(type: KaType?): Boolean =
    (type?.fullyExpandedType as? KaClassType)?.isSubtypeOf(swingModifierElement) == true

private fun KaSession.holdsNonElementModifier(type: KaType?): Boolean = holdsModifier(type) && !holdsElement(type)

/** The reads of a local modifier that hand it to a composable call, and whether two of them can run in one pass. */
private object LocalApplications {
    fun KaSession.isAppliedTwice(property: KtProperty): Boolean {
        val name = property.name ?: return false
        val symbol = property.symbol
        val reads =
            PsiTreeUtil
                .findChildrenOfType(property.parent, KtNameReferenceExpression::class.java)
                .filter { it.getReferencedName() == name && it.textOffset > property.textOffset }
                .filter { it.mainReference.resolveToSymbol() == symbol }
                .mapNotNull { read -> takenBy(read)?.let { read to it } }
        return ExecutionSites.of(this, property) != ExecutionSite.OUTSIDE &&
            reads.indices.any { first ->
                (first + 1 until reads.size).any { second ->
                    reads[first].second != reads[second].second &&
                        !areExclusive(reads[first].first, reads[second].first)
                }
            }
    }

    /**
     * The composable call that takes [value] as its modifier, or null when [value] only takes part in a chain built
     * from it: through parentheses, a branch result, or an operand of `then`.
     */
    private fun KaSession.takenBy(value: PsiElement): KtCallExpression? {
        val parent = value.parent
        return if (parent is KtValueArgument) {
            takenByArgument(parent)
        } else {
            valueOwner(value, parent)?.let { takenBy(it) }
        }
    }

    private fun valueOwner(
        value: PsiElement,
        parent: PsiElement,
    ): PsiElement? =
        when (parent) {
            is KtParenthesizedExpression -> {
                parent
            }

            is KtContainerNodeForControlStructureBody -> {
                parent.parent.takeIf { it is KtIfExpression }
            }

            is KtBlockExpression -> {
                parent.takeIf { it.yields(value) }
            }

            is KtWhenEntry -> {
                parent.takeIf { it.expression == value }?.parent
            }

            is KtBinaryExpression -> {
                parent.takeIf { it.operationReference.getReferencedName() == THEN }
            }

            is KtDotQualifiedExpression -> {
                parent.takeIf { it.selectorExpression == value || it.selectorExpression.isThenCall() }
            }

            else -> {
                null
            }
        }

    private fun KtBlockExpression.yields(value: PsiElement): Boolean =
        statements.lastOrNull() == value && (parent is KtContainerNodeForControlStructureBody || parent is KtWhenEntry)

    private fun KaSession.takenByArgument(argument: KtValueArgument): KtCallExpression? {
        val call = PsiTreeUtil.getParentOfType(argument, KtCallExpression::class.java)
        val resolved = call?.resolveToCall()?.successfulFunctionCallOrNull()
        val taken =
            resolved?.symbol?.hasComposableAnnotation() == true &&
                holdsModifier(resolved.valueArgumentMapping[argument.getArgumentExpression()]?.symbol?.returnType)
        return when {
            taken -> call
            else -> call?.takeIf { it.isThenCall() }?.let { takenBy(it) }
        }
    }

    private fun PsiElement?.isThenCall(): Boolean = (this as? KtCallExpression)?.calleeExpression?.text == THEN

    private fun KaSession.areExclusive(
        first: PsiElement,
        second: PsiElement,
    ): Boolean =
        when (val common = PsiTreeUtil.findCommonParent(first, second)) {
            is KtIfExpression -> {
                val branches = listOfNotNull(common.then, common.`else`)
                val firstBranch = branches.indexOfFirst { PsiTreeUtil.isAncestor(it, first, false) }
                val secondBranch = branches.indexOfFirst { PsiTreeUtil.isAncestor(it, second, false) }
                firstBranch >= 0 && secondBranch >= 0 && firstBranch != secondBranch
            }

            is KtWhenExpression -> {
                val firstEntry = common.entries.indexOfFirst { PsiTreeUtil.isAncestor(it, first, false) }
                val secondEntry = common.entries.indexOfFirst { PsiTreeUtil.isAncestor(it, second, false) }
                firstEntry >= 0 && secondEntry >= 0 && firstEntry != secondEntry
            }

            else -> {
                val secondGuards = guards(second)
                guards(first).any { (symbol, positive) ->
                    secondGuards.any { it.first == symbol && it.second != positive }
                } || leavesBefore(first, second) || leavesBefore(second, first)
            }
        }

    /** Whether [early] sits in a branch that ends in `return` or `throw`, before a statement that holds [late]. */
    private fun leavesBefore(
        early: PsiElement,
        late: PsiElement,
    ): Boolean =
        early.parents.filterIsInstance<KtIfExpression>().any { branching ->
            val branch =
                listOfNotNull(
                    branching.then,
                    branching.`else`,
                ).firstOrNull { PsiTreeUtil.isAncestor(it, early, false) }
            val last = (branch as? KtBlockExpression)?.statements?.lastOrNull()
            val statements = (branching.parent as? KtBlockExpression)?.statements.orEmpty()
            (last is KtThrowExpression || (last is KtReturnExpression && last.getLabelName() == null)) &&
                statements.dropWhile { it != branching }.drop(1).any { PsiTreeUtil.isAncestor(it, late, false) }
        }

    private fun KaSession.guards(read: PsiElement): List<Pair<KaSymbol, Boolean>> =
        read.parents
            .filterIsInstance<KtIfExpression>()
            .mapNotNull { guard(it, read) }
            .toList()

    /** The condition of [expression] as a stable Boolean and whether [read] runs when it holds, or null. */
    private fun KaSession.guard(
        expression: KtIfExpression,
        read: PsiElement,
    ): Pair<KaSymbol, Boolean>? {
        val inThen = expression.then?.let { PsiTreeUtil.isAncestor(it, read, false) } == true
        val inElse = expression.`else`?.let { PsiTreeUtil.isAncestor(it, read, false) } == true
        val condition = expression.condition?.let(KtPsiUtil::safeDeparenthesize)
        val negation = (condition as? KtPrefixExpression)?.takeIf { it.operationToken == KtTokens.EXCL }
        val reference =
            (negation?.baseExpression ?: condition)?.let(KtPsiUtil::safeDeparenthesize) as? KtNameReferenceExpression
        val symbol = reference?.mainReference?.resolveToSymbol()?.takeIf { it.isStableBoolean() }
        return if (symbol != null && (inThen || inElse)) {
            symbol to (inThen == (negation == null))
        } else {
            null
        }
    }

    private fun KaSymbol.isStableBoolean(): Boolean =
        this is KaValueParameterSymbol || (this is KaLocalVariableSymbol && isVal)
}

private const val THEN: String = "then"

private const val REMEMBERED_MODIFIER_MESSAGE =
    "This modifier is remembered across recompositions instead of being built where it is " +
        "applied. A modifier can depend on the lifecycle of the component it is applied to, so " +
        "a remembered one can end up on a component it was not built for. " +
        "Remember the state the modifier needs, and build the modifier in place from it."

private const val SHARED_MODIFIER_MESSAGE =
    "This modifier is applied to more than one component. " +
        "A modifier can depend on the lifecycle of the component it is applied to, so a shared one " +
        "can end up on a component it was not built for. " +
        "Build the modifier where each component applies it, or write a function that returns it."

private const val HELD_MODIFIER_MESSAGE =
    "This property holds a modifier instead of building it where it is applied. " +
        "A modifier can depend on the lifecycle of the component it is applied to, so a held one " +
        "can end up on a component it was not built for. " +
        "Hold the state the modifier needs, and build the modifier in place from it."
