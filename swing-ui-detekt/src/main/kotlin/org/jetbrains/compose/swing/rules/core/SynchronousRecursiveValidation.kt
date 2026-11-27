// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import com.intellij.psi.PsiElement
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSuperExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a `validateTree()` call outside an override of `validateTree` that calls `super`, and a walk over a
 * component tree that calls `invalidate()`, `validate()`, `revalidate()` or `doLayout()` on each component it
 * visits.
 *
 * A walk is a loop over `Container.components`, `getComponent(i)` or an extension on a component that returns
 * components (a `for` or `while` loop, or a lambda of `forEach` and its relatives; a lambda handed to `invokeLater`
 * runs later and a lazy `Sequence` step nobody consumes does not run, so neither is a walk; `invokeAndWait` runs the
 * lambda before it returns and is one), or a named function that calls itself on a child component, directly or
 * through a reference such as `components.forEach(::layOut)`. In a loop, the call is reported when its receiver is
 * a child from the container, a loop or lambda parameter, or a local initialized from one. In a recursive function
 * every such call on a component is reported.
 *
 * Only a call that takes no argument counts, so an overload such as `validate(form)` is not one. A callable
 * reference such as `components.forEach(Component::invalidate)` is not reported, and neither is a recursive step
 * posted to a deferred lambda.
 *
 * A call on a collection of components that is not a container's children is never reported, and neither is a
 * `doLayout()` that places the direct children of a container without descending. The `validateTree` call that is
 * reported is any member call on a `java.awt.Container`; the call `super.validateTree()` inside an override of
 * `validateTree` is not.
 *
 * `additionalReportedFunctions` names helpers that synchronously validate or lay out a subtree in one call.
 *
 * Test, fixture and harness source sets are checked too. A call that does not resolve is never reported. The rule
 * resolves calls and types, so it runs only under the type-resolving tasks.
 */
internal object SynchronousRecursiveValidation : ComposeSwingRule {
    override val id: String = "SynchronousRecursiveValidation"
    override val description: String =
        "Request layout on the affected component so Swing can combine changes in its next validation pass"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid {
        val additionalReportedFunctions = AdditionalReportedFunctions(config)
        return object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                val name = expression.calleeExpression?.text ?: return
                val configured = additionalReportedFunctions.takeIf { it.mayMatch(expression) }
                if (name != VALIDATE_TREE && name !in INVALIDATIONS && configured == null) return
                val message =
                    runCatching { analyze(expression) { messageFor(expression, name, configured) } }.getOrNull()
                if (message != null) reporter.report(expression, message)
            }
        }
    }

    private fun KaSession.messageFor(
        call: KtCallExpression,
        name: String,
        configured: AdditionalReportedFunctions?,
    ): String? {
        val resolved = call.resolveToCall()?.successfulFunctionCallOrNull() ?: return null
        val member: KaCallableMemberCall<*, *> = resolved
        val receiver = member.partiallyAppliedSymbol.dispatchReceiver?.type
        val noArgumentMember =
            resolved.symbol.valueParameters.isEmpty() && resolved.symbol.callableId
                ?.callableName
                ?.asString() == name
        val configuredName = configured?.match(this, resolved.symbol)
        val isInvalidation = noArgumentMember && name in INVALIDATIONS && receiver?.isSubtypeOf(COMPONENT) == true
        return when {
            name == VALIDATE_TREE && noArgumentMember && receiver?.isSubtypeOf(CONTAINER) == true -> {
                validateTreeMessage(name).takeUnless { call.isSuperValidateTree() }
            }

            configuredName != null -> {
                validateTreeMessage(configuredName)
            }

            isInvalidation && with(TreeWalks) { isInRecursiveFunction(call) || isOnVisitedChild(call) } -> {
                walkMessage(name)
            }

            else -> {
                null
            }
        }
    }

    private fun KtCallExpression.isSuperValidateTree(): Boolean {
        val receiver = getQualifiedExpressionForSelector()?.receiverExpression
        val enclosing = getStrictParentOfType<KtNamedFunction>()
        return receiver is KtSuperExpression &&
            enclosing?.name == VALIDATE_TREE &&
            enclosing.hasModifier(KtTokens.OVERRIDE_KEYWORD)
    }
}

/** The shapes of a tree walk. */
private object TreeWalks {
    /** Whether [call] sits in a function that calls itself on a child of a container. */
    fun KaSession.isInRecursiveFunction(call: KtCallExpression): Boolean {
        val function = call.getStrictParentOfType<KtNamedFunction>() ?: return false
        return !with(LambdaSites) { isDeferred(call) } &&
            function.collectDescendantsOfType<KtElement>().any {
                callsItselfOnChild(it, function) && !with(LambdaSites) { isDeferred(it) }
            }
    }

    /** Whether [call] is made on a child of a container inside a loop over the children. */
    fun KaSession.isOnVisitedChild(call: KtCallExpression): Boolean {
        val receiver =
            call.getQualifiedExpressionForSelector()?.receiverExpression ?: with(LambdaSites) { call.scopeReceiver() }
        return with(ChildComponents) { isChild(receiver) } && isInIteration(call)
    }

    private fun KaSession.callsItselfOnChild(
        element: KtElement,
        function: KtNamedFunction,
    ): Boolean =
        with(ChildComponents) {
            when (element) {
                is KtCallExpression -> {
                    element.calleeExpression?.text == function.name &&
                        element
                            .resolveToCall()
                            ?.successfulFunctionCallOrNull()
                            ?.symbol
                            ?.psi == function &&
                        (
                            element.valueArguments.any { isChild(it.getArgumentExpression()) } ||
                                isChild(element.getQualifiedExpressionForSelector()?.receiverExpression)
                        )
                }

                is KtCallableReferenceExpression -> {
                    element.callableReference.getReferencedName() == function.name &&
                        element.callableReference.mainReference
                            .resolveToSymbols()
                            .any { it.psi == function } &&
                        isChild(
                            (element.parent as? KtValueArgument)
                                ?.getStrictParentOfType<KtCallExpression>()
                                ?.getQualifiedExpressionForSelector()
                                ?.receiverExpression,
                        )
                }

                else -> {
                    false
                }
            }
        }

    /**
     * Whether the call runs during a loop, or a lambda of `forEach` or one of its relatives. A lambda that does not
     * run where it is written, such as one handed to `invokeLater` or stored as a listener, ends the search, and so
     * does a lazy `Sequence` operation nobody consumes.
     */
    private fun KaSession.isInIteration(call: KtCallExpression): Boolean =
        with(LambdaSites) {
            call.parents.firstNotNullOfOrNull { parent ->
                when (parent) {
                    is KtLoopExpression -> true

                    is KtLambdaExpression if !runsInPlace(parent) -> false

                    is KtLambdaExpression if (parent.parent as? KtValueArgument)
                        ?.getStrictParentOfType<KtCallExpression>()
                        ?.calleeExpression
                        ?.text in ITERATORS -> true

                    is KtNamedFunction -> false

                    else -> null
                }
            } == true
        }
}

/** Where a lambda runs: in place, or deferred past the call it is passed to. */
private object LambdaSites {
    /** Whether [element] sits in a lambda, inside its function, that does not run where it is written. */
    fun KaSession.isDeferred(element: KtElement): Boolean =
        element.parents
            .takeWhile { it !is KtNamedFunction }
            .filterIsInstance<KtLambdaExpression>()
            .any { !runsInPlace(it) }

    /**
     * Whether the lambda runs before the call it is passed to returns: a lambda of an iterator, of an inline
     * function or of `invokeAndWait`, other than a lazy `Sequence` step nobody consumes.
     */
    fun KaSession.runsInPlace(lambda: KtLambdaExpression): Boolean {
        val call = (lambda.parent as? KtValueArgument)?.getStrictParentOfType<KtCallExpression>()
        return when (call?.calleeExpression?.text) {
            "invokeLater" -> false
            in ITERATORS -> !isUnconsumedLazyStep(lambda)
            "invokeAndWait" -> true
            else -> isInlineCallArgument(call, lambda)
        }
    }

    /** Whether the lambda is inlined into the call: a `noinline` or `crossinline` block may be kept and run later. */
    private fun KaSession.isInlineCallArgument(
        call: KtCallExpression?,
        lambda: KtLambdaExpression,
    ): Boolean {
        val resolved = call?.resolveToCall()?.successfulFunctionCallOrNull()
        val parameter = resolved?.valueArgumentMapping?.get(lambda)?.symbol
        return parameter != null &&
            (resolved.symbol as? KaNamedFunctionSymbol)?.isInline == true &&
            !parameter.isNoinline &&
            !parameter.isCrossinline
    }

    /** The receiver of the nearest enclosing `apply`, `run` or `with` lambda, which is the implicit receiver. */
    fun KtCallExpression.scopeReceiver(): KtExpression? {
        val scope =
            parents
                .takeWhile { it !is KtNamedFunction }
                .filterIsInstance<KtLambdaExpression>()
                .map { (it.parent as? KtValueArgument)?.getStrictParentOfType<KtCallExpression>() }
                .firstOrNull { it?.calleeExpression?.text in setOf("apply", "run", "with") }
        return when {
            scope == null -> null
            scope.calleeExpression?.text == "with" -> scope.valueArguments.firstOrNull()?.getArgumentExpression()
            else -> scope.getQualifiedExpressionForSelector()?.receiverExpression
        }
    }

    private fun KaSession.isUnconsumedLazyStep(lambda: KtLambdaExpression): Boolean {
        val call = (lambda.parent as? KtValueArgument)?.getStrictParentOfType<KtCallExpression>()
        val sequence = ClassId.fromString("kotlin/sequences/Sequence")
        val member: KaCallableMemberCall<*, *>? = call?.resolveToCall()?.successfulFunctionCallOrNull()
        val onSequence =
            member
                ?.partiallyAppliedSymbol
                ?.extensionReceiver
                ?.type
                ?.isSubtypeOf(sequence) == true
        val lazySteps = setOf("onEach", "map", "mapIndexed", "flatMap", "filter")
        if (call == null || !onSequence || call.calleeExpression?.text !in lazySteps) return false
        val end =
            generateSequence<KtExpression>(call.getQualifiedExpressionForSelector() ?: call) { current ->
                (current.parent as? KtQualifiedExpression)?.takeIf { parent ->
                    parent.receiverExpression == current && parent.expressionType?.isSubtypeOf(sequence) == true
                }
            }.last()
        val consumer = end.parent as? KtQualifiedExpression
        val iterated = (end.parent?.parent as? KtForExpression)?.loopRange == end
        return !iterated && (consumer == null || consumer.receiverExpression != end)
    }
}

/** Tells whether an expression is a child of a container, or a collection of its children. */
private object ChildComponents {
    fun KaSession.isChild(expression: KtExpression?): Boolean {
        val unwrapped = expression?.let(::unwrap) ?: return false
        return when (unwrapped) {
            is KtQualifiedExpression -> {
                unwrapped.selectorExpression?.let { isChildSource(it) } == true ||
                    (!isComponent(unwrapped.receiverExpression) && isChild(unwrapped.receiverExpression))
            }

            is KtArrayAccessExpression -> {
                isChild(unwrapped.arrayExpression)
            }

            is KtNameReferenceExpression -> {
                isChildSource(unwrapped) || isBoundToChild(unwrapped)
            }

            is KtCallExpression -> {
                isChildSource(unwrapped)
            }

            else -> {
                false
            }
        }
    }

    private fun KaSession.isComponent(expression: KtExpression): Boolean =
        expression.expressionType?.isSubtypeOf(COMPONENT) == true

    private fun unwrap(expression: KtExpression): KtExpression =
        when (val inner = KtPsiUtil.safeDeparenthesize(expression)) {
            is KtBinaryExpressionWithTypeRHS -> unwrap(inner.left)
            is KtPostfixExpression -> inner.baseExpression?.let(::unwrap) ?: inner
            else -> inner
        }

    private fun KaSession.isChildSource(element: KtExpression): Boolean =
        isContainerChildSource(element) || isComponentListExtension(element)

    /**
     * Whether [element] is a call of an extension on a component that returns components, such as a helper that
     * lists the children a container's array does not hold.
     */
    private fun KaSession.isComponentListExtension(element: KtExpression): Boolean {
        val call = (element as? KtCallExpression)?.resolveToCall()?.successfulFunctionCallOrNull() ?: return false
        val member: KaCallableMemberCall<*, *> = call
        val returned = call.symbol.returnType
        return member.partiallyAppliedSymbol.extensionReceiver
            ?.type
            ?.isSubtypeOf(COMPONENT) == true &&
            returned.isSubtypeOf(ClassId.fromString("kotlin/collections/Iterable")) &&
            (returned as? KaClassType)
                ?.typeArguments
                ?.singleOrNull()
                ?.type
                ?.isSubtypeOf(COMPONENT) == true
    }

    /** Whether [element] is `components`, `getComponents()` or `getComponent(i)` on a `java.awt.Container`. */
    private fun KaSession.isContainerChildSource(element: KtExpression): Boolean {
        val name =
            (element as? KtCallExpression)?.calleeExpression?.text ?: (element as? KtNameReferenceExpression)?.text
        if (name !in setOf("components", "getComponents", "getComponent")) return false
        val member: KaCallableMemberCall<*, *>? =
            if (element is KtCallExpression) {
                element.resolveToCall()?.successfulFunctionCallOrNull()
            } else {
                element.resolveToCall()?.successfulVariableAccessCall()
            }
        return member
            ?.partiallyAppliedSymbol
            ?.dispatchReceiver
            ?.type
            ?.isSubtypeOf(CONTAINER) == true
    }

    /** Whether the name is a loop or lambda parameter over the children, or a local initialized from a child. */
    private fun KaSession.isBoundToChild(name: KtNameReferenceExpression): Boolean {
        val local =
            name.mainReference
                .resolveToSymbols()
                .firstOrNull()
                ?.psi as? KtProperty
        return name.parents.firstNotNullOfOrNull { parent -> bindsToChild(parent, name) }
            ?: (local?.let { isChild(it.initializer) } == true)
    }

    /** Whether [parent] binds [name] and the source it binds to is a child, or null when it does not bind it. */
    private fun KaSession.bindsToChild(
        parent: PsiElement,
        name: KtNameReferenceExpression,
    ): Boolean? {
        val referenced = name.getReferencedName()
        return when (parent) {
            is KtForExpression -> {
                isChild(parent.loopRange).takeIf {
                    parent.loopParameter?.name == referenced && parent.body?.isAncestor(name) == true
                }
            }

            is KtLambdaExpression -> {
                val parameters = parent.valueParameters
                val binds = if (parameters.isEmpty()) referenced == "it" else parameters.any { it.name == referenced }
                binds.takeIf { it }?.let {
                    isChild(
                        (parent.parent as? KtValueArgument)
                            ?.getStrictParentOfType<KtCallExpression>()
                            ?.getQualifiedExpressionForSelector()
                            ?.receiverExpression,
                    )
                }
            }

            else -> {
                null
            }
        }
    }
}

private const val VALIDATE_TREE: String = "validateTree"

private val INVALIDATIONS = setOf("invalidate", "validate", "revalidate", "doLayout")

private val ITERATORS: Set<String> =
    setOf("forEach", "forEachIndexed", "onEach", "map", "mapIndexed", "flatMap", "filter", "repeat")

private val COMPONENT: ClassId = ClassId.fromString("java/awt/Component")

private val CONTAINER: ClassId = ClassId.fromString("java/awt/Container")

private fun validateTreeMessage(name: String): String =
    "This `$name` call forces synchronous layout or validation of a subtree. Request layout where the component " +
        "changes so Swing can combine changes in its next pass. Forcing validation here can hide a missing request."

private fun walkMessage(name: String): String =
    "Calling `$name` across a subtree can repeat work on unchanged components and hide a missing layout request. " +
        "Remove the walk. If the setter does not already request layout, call " +
        "`revalidate()` on the component whose layout requirements changed."
