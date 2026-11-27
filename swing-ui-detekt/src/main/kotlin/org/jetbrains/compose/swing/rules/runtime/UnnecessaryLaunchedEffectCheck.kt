// Copyright 2026 Nacho Lopez
// SPDX-License-Identifier: Apache-2.0
// Adapted to the library's host-neutral rule API.

package org.jetbrains.compose.swing.rules.runtime

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.experimental.contextArguments
import org.jetbrains.compose.swing.rules.experimental.contextParameterTypes
import org.jetbrains.compose.swing.rules.psi.KotlinFqNames
import org.jetbrains.compose.swing.rules.psi.isResolvedCallToAnyOf
import org.jetbrains.compose.swing.rules.psi.isResolvedInlineArgument
import org.jetbrains.compose.swing.rules.psi.lambdaArgumentMappedTo
import org.jetbrains.compose.swing.rules.psi.unwrapArgumentExpression
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.type
import org.jetbrains.kotlin.analysis.api.resolution.KaCall
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaCompoundVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.sourcePsiSafe
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.symbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtUnaryExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/** Runs [UnnecessaryLaunchedEffectCheck] as a [ComposeSwingRule]. */
internal object UnnecessaryLaunchedEffect : ComposeSwingRule {
    override val id: String = "UnnecessaryLaunchedEffect"
    override val description: String = "LaunchedEffect should only be used for work that requires a coroutine."
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Error
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid = UnnecessaryLaunchedEffectCheck(reporter, config)
}

// Upstream compose-rules structure, kept so later releases replay onto the fork without restructuring.

/** Reports `LaunchedEffect` calls whose block does no coroutine work. */
@Suppress(
    "ComplexCondition",
    "CyclomaticComplexMethod",
    "LargeClass",
    "LongMethod",
    "ReturnCount",
    "TooManyFunctions",
    "UnusedPrivateFunction",
)
internal class UnnecessaryLaunchedEffectCheck(
    private val reporter: ComposeSwingRuleReporter,
    config: ComposeSwingRuleConfig,
) : KtVisitorVoid() {
    private val allowedCallReceiverTypes = config.valueOrDefault("allowedCallReceiverTypes", emptyList<String>())
    private val allowedCallReceiverTypesSet by lazy { allowedCallReceiverTypes.toSet() }
    private val allowedCallNames = config.valueOrDefault("allowedCallNames", emptyList<String>())
    private val allowedCallNamesSet by lazy { allowedCallNames.toSet() }

    override fun visitCallExpression(expression: KtCallExpression) {
        if (!expression.isResolvedCallToAnyOf(setOf(ComposeFqNames.LaunchedEffect))) return
        if (!expression.hasKeyedSideEffect()) return

        val body = expression.lambdaArgumentMappedTo("block")?.bodyExpression ?: return
        val effectCallName = expression.calleeExpression?.text
        val requiresCoroutine =
            body
                .collectDescendantsOfType<KtElement> { candidate -> candidate.canRequireLaunchedEffect() }
                .filterNot { candidate ->
                    candidate is KtCallableReferenceExpression && !candidate.isInvokedCallableReference(body)
                }.filterNot { candidate ->
                    candidate.canResolveToFunctionCall() &&
                        candidate.isInsideUnusedLocalFunction(body) &&
                        !candidate.hasCoroutineScopeReceiver(body)
                }.filterNot { candidate ->
                    candidate.canResolveToFunctionCall() &&
                        candidate.parents
                            .takeWhile { parent ->
                                parent != body
                            }.any { parent -> parent is KtNamedFunction } &&
                        !candidate.hasCoroutineScopeReceiver(body) &&
                        !candidate.hasConfiguredCall()
                }.filterNot { candidate ->
                    candidate.canResolveToFunctionCall() &&
                        candidate.isInsideDeferredLambda(body) &&
                        !candidate.isInsideInvokedLocalLambda(body) &&
                        !candidate.hasCoroutineScopeReceiver(
                            effectBody = body,
                            includeNestedReceiverContextArguments = false,
                        )
                }.any { candidate ->
                    if (candidate.canResolveToFunctionCall()) {
                        candidate.isSuspendOrUnresolvedCall(body)
                    } else {
                        (candidate as? KtExpression)?.usesCoroutineScope(body, effectCallName) == true
                    }
                }

        if (!requiresCoroutine) {
            reporter.report(
                expression.calleeExpression ?: expression,
                UnnecessaryLaunchedEffect,
            )
        }
    }

    private fun KtElement.canResolveToFunctionCall(): Boolean =
        when (this) {
            is KtBinaryExpression -> operationToken !in NonFunctionCallBinaryOperations

            is KtCallExpression,
            is KtUnaryExpression,
            is KtArrayAccessExpression,
            is KtCallableReferenceExpression,
            is KtDestructuringDeclarationEntry,
            is KtForExpression,
            is KtPropertyDelegate,
            -> true

            else -> false
        }

    private fun KtCallExpression.hasKeyedSideEffect(): Boolean =
        runCatching {
            analyze(this) {
                findTopLevelCallables(ComposeFqNames.runtime, Name.identifier("SideEffect"))
                    .filterIsInstance<KaNamedFunctionSymbol>()
                    .any { function ->
                        function.valueParameters.any { parameter -> parameter.name.asString().startsWith("key") }
                    }
            }
        }.getOrDefault(false)

    private fun KtElement.canRequireLaunchedEffect(): Boolean =
        canResolveToFunctionCall() || this is KtNameReferenceExpression || this is KtThisExpression

    private fun KtElement.isSuspendOrUnresolvedCall(effectBody: KtExpression): Boolean =
        runCatching {
            analyze(this) {
                val operators = operatorSymbols(this@isSuspendOrUnresolvedCall)
                if (operators != null) {
                    return@analyze operators.isEmpty() ||
                        operators.any { function -> function.needsLaunchedEffect() } ||
                        hasConfiguredOperatorReceiver(this@isSuspendOrUnresolvedCall)
                }
                val call =
                    this@isSuspendOrUnresolvedCall
                        .resolveToCall()
                        ?.successfulCallOrNull<KaCall>()
                        ?: return@analyze true
                if (call is KaFunctionCall<*>) {
                    call.needsLaunchedEffect(
                        hasExplicitReceiver = hasExplicitReceiver(),
                        hasNestedExternalReceiver = isInsideNestedExternalReceiverLambda(effectBody),
                    )
                } else {
                    true
                }
            }
        }.getOrDefault(true)

    private fun KtElement.hasCoroutineScopeReceiver(
        effectBody: KtExpression,
        includeNestedReceiverContextArguments: Boolean = true,
    ): Boolean =
        runCatching {
            analyze(this) {
                val isInsideNestedExternalReceiver = isInsideNestedExternalReceiverLambda(effectBody)
                val includeFunctionReceivers =
                    !hasExplicitReceiver() && !isInsideNestedExternalReceiver
                val includeContextArguments =
                    includeNestedReceiverContextArguments || !isInsideNestedExternalReceiver
                if (this@hasCoroutineScopeReceiver is KtForExpression) {
                    return@analyze includeContextArguments &&
                        operatorSymbols(this@hasCoroutineScopeReceiver)
                            .orEmpty()
                            .any { function -> function.hasCoroutineScopeContextParameter() }
                }
                val call =
                    this@hasCoroutineScopeReceiver.resolveToCall()?.successfulCallOrNull<KaCall>()
                        ?: return@analyze false
                if (call is KaFunctionCall<*>) {
                    call.hasCoroutineScopeReceiver(
                        includeFunctionReceivers = includeFunctionReceivers,
                        includeContextArguments = includeContextArguments,
                    )
                } else {
                    false
                }
            }
        }.getOrDefault(false)

    private fun KtExpression.usesCoroutineScope(
        effectBody: KtExpression,
        effectCallName: String?,
    ): Boolean =
        runCatching {
            analyze(this) {
                if (this@usesCoroutineScope is KtThisExpression &&
                    this@usesCoroutineScope.referencesEffectReceiver(effectCallName, effectBody) &&
                    (
                        this@usesCoroutineScope.getLabelName() != null ||
                            !isInsideNestedExternalReceiverLambda(effectBody)
                    ) &&
                    this@usesCoroutineScope
                        .expressionType
                        ?.symbol
                        ?.classId
                        ?.asSingleFqName() ==
                    KotlinFqNames.CoroutineScope
                ) {
                    return@analyze true
                }
                val variableAccess =
                    this@usesCoroutineScope
                        .resolveToCall()
                        ?.successfulCallOrNull<KaVariableAccessCall>()
                if (!isInsideNestedExternalReceiverLambda(effectBody) &&
                    variableAccess?.hasCoroutineScopeReceiver(
                        includeFunctionReceivers = !hasExplicitReceiver(),
                    ) == true
                ) {
                    return@analyze true
                }
                val property =
                    (this@usesCoroutineScope as? KtNameReferenceExpression)
                        ?.mainReference
                        ?.resolveToSymbol() as? KaPropertySymbol
                if (!hasExplicitReceiver() &&
                    !isInsideNestedExternalReceiverLambda(effectBody) &&
                    (property?.hasCoroutineScopeReceiver() == true || property?.isCoroutineContext() == true)
                ) {
                    return@analyze true
                }
                val callableReference = this@usesCoroutineScope.parent as? KtCallableReferenceExpression
                if (!hasExplicitReceiver() &&
                    !isInsideNestedExternalReceiverLambda(effectBody) &&
                    callableReference?.callableReference == this@usesCoroutineScope &&
                    callableReference.receiverExpression == null &&
                    callableReference
                        .resolveToCall()
                        ?.successfulCallOrNull<KaFunctionCall<*>>()
                        ?.hasCoroutineScopeReceiver() == true
                ) {
                    return@analyze true
                }
                val function =
                    (this@usesCoroutineScope as? KtNameReferenceExpression)
                        ?.mainReference
                        ?.resolveToSymbol() as? KaNamedFunctionSymbol
                        ?: return@analyze false
                !hasExplicitReceiver() && !isInsideNestedExternalReceiverLambda(effectBody) &&
                    function.hasCoroutineScopeReceiver()
            }
        }.getOrDefault(false)

    private fun KtThisExpression.referencesEffectReceiver(
        effectCallName: String?,
        effectBody: KtExpression,
    ): Boolean {
        val label = getLabelName() ?: return true
        val effectLambda = effectBody.getStrictParentOfType<KtLambdaExpression>()
        val labeledExpression =
            parents
                .filterIsInstance<KtLabeledExpression>()
                .firstOrNull { expression -> expression.getLabelName() == label }
        if (labeledExpression != null) {
            return labeledExpression.baseExpression?.unwrapArgumentExpression() == effectLambda
        }
        val callSiteLabel =
            parents
                .filterIsInstance<KtLambdaExpression>()
                .firstOrNull { lambda ->
                    lambda.getStrictParentOfType<KtCallExpression>()?.calleeExpression?.text == label
                }
        if (callSiteLabel != null) return callSiteLabel == effectLambda
        return label == effectCallName
    }

    private fun KtElement.hasExplicitReceiver(): Boolean =
        when (this) {
            is KtBinaryExpression -> {
                left != null
            }

            is KtUnaryExpression -> {
                baseExpression != null
            }

            is KtArrayAccessExpression -> {
                arrayExpression != null
            }

            is KtForExpression -> {
                loopRange != null
            }

            is KtDestructuringDeclarationEntry -> {
                (parent as? KtDestructuringDeclaration)?.initializer != null
            }

            is KtPropertyDelegate -> {
                expression != null
            }

            else -> {
                (parent as? KtQualifiedExpression)?.let { qualified ->
                    qualified.selectorExpression == this ||
                        qualified.selectorExpression == (this as? KtCallExpression)?.calleeExpression
                } == true ||
                    (parent as? KtCallExpression)?.let { call ->
                        call.calleeExpression == this &&
                            (call.parent as? KtQualifiedExpression)?.selectorExpression == call
                    } == true ||
                    (parent as? KtCallableReferenceExpression)?.let { reference ->
                        reference.callableReference == this && reference.receiverExpression != null
                    } == true
            }
        }

    private fun KtElement.isInsideDeferredLambda(effectBody: KtExpression): Boolean =
        parents
            .takeWhile { parent -> parent != effectBody }
            .filterIsInstance<KtLambdaExpression>()
            .any { lambda ->
                lambda.getStrictParentOfType<KtCallExpression>()?.isResolvedInlineArgument(lambda) != true
            }

    private fun KtElement.isInsideNestedExternalReceiverLambda(effectBody: KtExpression): Boolean =
        parents
            .takeWhile { parent -> parent != effectBody }
            .any { parent ->
                when (parent) {
                    is KtLambdaExpression -> parent.hasCoroutineScopeReceiver()
                    is KtNamedFunction -> parent.hasCoroutineScopeReceiver()
                    else -> false
                }
            }

    private fun KtElement.isInsideUnusedLocalFunction(effectBody: KtExpression): Boolean {
        val localFunction =
            parents
                .takeWhile { parent -> parent != effectBody }
                .filterIsInstance<KtNamedFunction>()
                .firstOrNull()
                ?: return false
        if (localFunction.isInlineArgument()) return false
        if (localFunction.isInvokedFunctionValue(effectBody)) return false
        return !localFunction.isCalledFrom(effectBody)
    }

    private fun KtNamedFunction.isCalledFrom(effectBody: KtExpression): Boolean {
        val localFunctions = effectBody.collectDescendantsOfType<KtNamedFunction>().toSet()
        val reachableFunctions = mutableSetOf<KtNamedFunction>()
        do {
            val previousSize = reachableFunctions.size
            (
                effectBody.reachableInvocationScopes(includeLocalFunctions = false) +
                    reachableFunctions.mapNotNull { function -> function.bodyExpression }
            ).flatMap { scope -> scope.calledLocalFunctions(localFunctions) }
                .forEach { function -> reachableFunctions.add(function) }
        } while (reachableFunctions.size != previousSize)
        return this in reachableFunctions
    }

    private fun KtExpression.calledLocalFunctions(localFunctions: Set<KtNamedFunction>): List<KtNamedFunction> =
        collectDescendantsOfType<KtCallExpression> { call -> call.isReachableInCurrentFunctionBody(this) }
            .mapNotNull { call -> call.resolvedLocalFunction(localFunctions) } +
            collectDescendantsOfType<KtCallableReferenceExpression> { reference ->
                reference.isReachableInCurrentFunctionBody(this) && reference.isInvokedIn(this)
            }.mapNotNull { reference -> reference.resolvedLocalFunction(localFunctions) } +
            calledLocalFunctionReferences(localFunctions)

    private fun KtExpression.calledLocalFunctionReferences(
        localFunctions: Set<KtNamedFunction>,
    ): List<KtNamedFunction> {
        val references = localFunctionReferenceProperties(localFunctions)
        if (references.isEmpty()) return emptyList()
        val referenceProperties = references.mapTo(mutableSetOf()) { reference -> reference.property }
        return collectDescendantsOfType<KtCallExpression> { call -> call.isInCurrentFunctionBody(this) }
            .flatMap { call ->
                val property =
                    call.referencedLocalFunctionReferenceProperty(this, referenceProperties)
                        ?: return@flatMap emptyList()
                references.activeAt(property, call.textOffset, this).map { reference -> reference.function }
            } +
            collectDescendantsOfType<KtNameReferenceExpression> { reference -> reference.isInCurrentFunctionBody(this) }
                .flatMap { reference ->
                    val inlineCall =
                        reference
                            .getStrictParentOfType<KtCallExpression>()
                            ?.takeIf { call -> call.isResolvedInlineArgument(reference) }
                    if (inlineCall == null) return@flatMap emptyList()
                    val property =
                        reference.referencedTrackedLocalProperty(this, referenceProperties)
                            ?: return@flatMap emptyList()
                    references.activeAt(property, reference.textOffset, this).map { functionReference ->
                        functionReference.function
                    }
                }
    }

    private fun KtExpression.localFunctionReferenceProperties(
        localFunctions: Set<KtNamedFunction>,
    ): List<LocalFunctionReference> {
        val references = mutableListOf<LocalFunctionReference>()
        do {
            val previousSize = references.size
            collectDescendantsOfType<KtProperty> { property -> property.isInCurrentFunctionBody(this) }
                .forEach { property ->
                    val referenceProperties = references.mapTo(mutableSetOf()) { reference -> reference.property }
                    val initializer = property.initializer?.unwrapArgumentExpression()
                    val reference =
                        when (initializer) {
                            is KtCallableReferenceExpression -> {
                                initializer
                                    .resolvedLocalFunction(localFunctions)
                                    ?.let { function ->
                                        LocalFunctionReference(property, function, property.textOffset)
                                    }
                            }

                            is KtNameReferenceExpression -> {
                                initializer
                                    .referencedTrackedLocalProperty(this, referenceProperties)
                                    ?.let { referencedProperty ->
                                        references.activeAt(referencedProperty, property.textOffset, this).lastOrNull()
                                    }?.let { reference ->
                                        LocalFunctionReference(property, reference.function, property.textOffset)
                                    }
                            }

                            else -> {
                                null
                            }
                        } ?: return@forEach
                    references.addIfAbsent(reference)
                }
            collectDescendantsOfType<KtBinaryExpression> { assignment -> assignment.isInCurrentFunctionBody(this) }
                .forEach { assignment ->
                    val referenceProperties = references.mapTo(mutableSetOf()) { reference -> reference.property }
                    val property = assignment.assignedLocalProperty(this) ?: return@forEach
                    val initializer = assignment.right?.unwrapArgumentExpression()
                    val reference =
                        when (initializer) {
                            is KtCallableReferenceExpression -> {
                                initializer
                                    .resolvedLocalFunction(localFunctions)
                                    ?.let { function ->
                                        LocalFunctionReference(property, function, assignment.textOffset)
                                    }
                            }

                            is KtNameReferenceExpression -> {
                                initializer
                                    .referencedTrackedLocalProperty(this, referenceProperties)
                                    ?.let { referencedProperty ->
                                        references
                                            .activeAt(
                                                referencedProperty,
                                                assignment.textOffset,
                                                this,
                                            ).lastOrNull()
                                    }?.let { reference ->
                                        LocalFunctionReference(property, reference.function, assignment.textOffset)
                                    }
                            }

                            else -> {
                                null
                            }
                        } ?: return@forEach
                    references.addIfAbsent(reference)
                }
        } while (references.size != previousSize)
        return references
    }

    private fun MutableList<LocalFunctionReference>.addIfAbsent(reference: LocalFunctionReference) {
        if (reference !in this) add(reference)
    }

    private fun List<LocalFunctionReference>.activeAt(
        property: KtProperty,
        offset: Int,
        scope: KtExpression,
    ): List<LocalFunctionReference> =
        filter { reference ->
            reference.property == property &&
                offset > reference.startOffset &&
                !scope.hasAssignmentBetween(
                    property = property,
                    properties = setOf(property),
                    startOffset = reference.startOffset,
                    endOffset = offset,
                )
        }

    private data class LocalFunctionReference(
        val property: KtProperty,
        val function: KtNamedFunction,
        val startOffset: Int,
    )

    private fun KtCallExpression.referencedLocalFunctionReferenceProperty(
        scope: KtExpression,
        properties: Set<KtProperty>,
    ): KtProperty? =
        (
            ((parent as? KtQualifiedExpression)?.receiverExpression as? KtNameReferenceExpression)
                ?.takeIf {
                    (parent as? KtQualifiedExpression)?.selectorExpression == this &&
                        (calleeExpression as? KtNameReferenceExpression)?.getReferencedName() == "invoke"
                }
                ?: calleeExpression as? KtNameReferenceExpression
        )?.referencedTrackedLocalProperty(scope, properties)

    private fun KtNameReferenceExpression.referencedTrackedLocalProperty(
        scope: KtExpression,
        properties: Set<KtProperty>,
    ): KtProperty? =
        resolvedLocalProperty()?.takeIf { property -> property in properties }
            ?: scope.visibleLocalProperty(getReferencedName(), this)?.takeIf { property -> property in properties }

    private fun KtElement.isInCurrentFunctionBody(scope: KtElement): Boolean =
        parents.takeWhile { parent -> parent != scope }.none { parent -> parent is KtNamedFunction } &&
            (scope !is KtExpression || !isInsideDeferredLambda(scope))

    private fun KtElement.isReachableInCurrentFunctionBody(scope: KtElement): Boolean =
        isInCurrentFunctionBody(scope) || (scope is KtExpression && isInsideDirectlyInvokedLocalLambda(scope))

    private fun KtElement.isInsideInvokedLocalLambda(effectBody: KtExpression): Boolean =
        nearestDeferredLambda(effectBody)
            ?.let { lambda ->
                lambda.isDirectlyInvoked(effectBody) ||
                    lambda.isInvokedFunctionValue(effectBody)
            } == true

    private fun KtElement.isInsideDirectlyInvokedLocalLambda(scope: KtExpression): Boolean =
        nearestDeferredLambda(scope)
            ?.let { lambda ->
                lambda.isDirectlyInvoked(scope) ||
                    lambda.localLambdaProperty()?.isDirectlyInvokedIn(scope) == true
            } == true

    private fun KtElement.nearestDeferredLambda(scope: KtExpression): KtLambdaExpression? =
        parents
            .takeWhile { parent -> parent != scope }
            .filterIsInstance<KtLambdaExpression>()
            .firstOrNull { lambda ->
                lambda.getStrictParentOfType<KtCallExpression>()?.isResolvedInlineArgument(lambda) != true
            }

    private fun KtLambdaExpression.localLambdaProperty(): KtProperty? =
        getStrictParentOfType<KtProperty>()
            ?.takeIf { property -> property.initializer?.unwrapArgumentExpression() == this }

    private fun KtLambdaExpression.isInvokedFunctionValue(effectBody: KtExpression): Boolean =
        localLambdaProperty()?.let { property -> property.isInvokedAfter(property.textOffset, effectBody) } == true ||
            assignedLocalProperty(effectBody)?.let { (property, assignment) ->
                property.isInvokedAfter(assignment.textOffset, effectBody)
            } == true

    private fun KtNamedFunction.isInvokedFunctionValue(effectBody: KtExpression): Boolean =
        getStrictParentOfType<KtProperty>()
            ?.takeIf { property -> property.initializer?.unwrapArgumentExpression() == this }
            ?.let { property -> property.isInvokedAfter(property.textOffset, effectBody) } == true ||
            assignedLocalProperty(effectBody)?.let { (property, assignment) ->
                property.isInvokedAfter(assignment.textOffset, effectBody)
            } == true

    private fun KtNamedFunction.isInlineArgument(): Boolean =
        getStrictParentOfType<KtCallExpression>()?.isResolvedInlineArgument(this) == true

    private fun KtLambdaExpression.isDirectlyInvoked(scope: KtElement): Boolean =
        parents
            .takeWhile { parent -> parent != scope && parent !is KtProperty }
            .filterIsInstance<KtCallExpression>()
            .any { call ->
                val parentsToCall = parents.takeWhile { parent -> parent != call }.toList()
                call.calleeExpression == this || parentsToCall.occupiesCalleeOf(call)
            }

    private fun KtCallableReferenceExpression.isDirectlyInvoked(scope: KtElement): Boolean =
        parents
            .takeWhile { parent -> parent != scope && parent !is KtProperty }
            .filterIsInstance<KtCallExpression>()
            .any { call ->
                val parentsToCall = parents.takeWhile { parent -> parent != call }.toList()
                call.calleeExpression == this || parentsToCall.occupiesCalleeOf(call)
            }

    private fun List<*>.occupiesCalleeOf(call: KtCallExpression): Boolean =
        none { parent -> parent is KtValueArgument } && any { parent -> parent == call.calleeExpression }

    private fun KtCallableReferenceExpression.isInvokedIn(scope: KtElement): Boolean =
        isDirectlyInvoked(scope) || getStrictParentOfType<KtCallExpression>()?.isResolvedInlineArgument(this) == true

    private fun KtCallableReferenceExpression.isInvokedCallableReference(effectBody: KtExpression): Boolean {
        if (isInvokedIn(effectBody)) return true
        val initializerProperty =
            getStrictParentOfType<KtProperty>()
                ?.takeIf { property -> property.initializer?.unwrapArgumentExpression() == this }
        if (initializerProperty != null) {
            return initializerProperty.isInvokedAfter(initializerProperty.textOffset, effectBody)
        }
        val (property, assignment) =
            assignedLocalProperty(effectBody)
                ?: return false
        return property.isInvokedAfter(assignment.textOffset, effectBody)
    }

    private fun KtExpression.assignedLocalProperty(effectBody: KtExpression): Pair<KtProperty, KtBinaryExpression>? {
        val assignment =
            getStrictParentOfType<KtBinaryExpression>()
                ?.takeIf { expression ->
                    expression.operationToken == KtTokens.EQ && expression.right?.unwrapArgumentExpression() == this
                }
                ?: return null
        val reference = assignment.left as? KtNameReferenceExpression ?: return null
        val property = reference.referencedLocalProperty(effectBody, emptySet()) ?: return null
        return property to assignment
    }

    private fun KtProperty.isInvokedIn(effectBody: KtExpression): Boolean =
        effectBody.reachableInvocationScopes().any { scope ->
            scope.hasDirectInvocationOf(scope.localFunctionValueProperties(setOf(this)))
        }

    private fun KtProperty.isInvokedAfter(
        startOffset: Int,
        effectBody: KtExpression,
    ): Boolean =
        effectBody.reachableInvocationScopes().any { scope ->
            val scopeStartOffset =
                scope.executionStartOffset(
                    effectBody = effectBody,
                    property = this,
                    startOffset = startOffset,
                ) ?: return@any false
            scope.hasDirectInvocationOfAfter(
                properties = scope.localFunctionValueProperties(setOf(this), scopeStartOffset),
                startOffset = scopeStartOffset,
            )
        }

    private fun KtExpression.executionStartOffset(
        effectBody: KtExpression,
        property: KtProperty,
        startOffset: Int,
    ): Int? {
        if (this == effectBody) return startOffset
        val function =
            getStrictParentOfType<KtNamedFunction>()
                ?.takeIf { function -> function.bodyExpression == this }
        if (function == null) {
            return if (getStrictParentOfType<KtLambdaExpression>()?.bodyExpression == this) Int.MIN_VALUE else null
        }
        return if (function.isCalledAfter(effectBody, property, startOffset)) Int.MIN_VALUE else null
    }

    private fun KtNamedFunction.isCalledAfter(
        effectBody: KtExpression,
        property: KtProperty,
        startOffset: Int,
    ): Boolean =
        effectBody
            .collectDescendantsOfType<KtCallExpression> { call ->
                call.isInCurrentFunctionBody(effectBody) &&
                    call.textOffset > startOffset &&
                    !effectBody.hasAssignmentBetween(
                        property = property,
                        properties = setOf(property),
                        startOffset = startOffset,
                        endOffset = call.textOffset,
                    )
            }.any { call -> call.resolvedLocalFunction(setOf(this)) == this }

    private fun KtExpression.reachableInvocationScopes(includeLocalFunctions: Boolean = true): Set<KtExpression> {
        val scopes =
            (
                listOf(this) +
                    if (includeLocalFunctions) {
                        collectDescendantsOfType<KtNamedFunction>()
                            .filter { function -> function.isCalledFrom(this) }
                            .mapNotNull { function -> function.bodyExpression }
                    } else {
                        emptyList()
                    }
            ).toMutableSet()
        do {
            val previousSize = scopes.size
            scopes
                .toList()
                .flatMap { scope ->
                    scope.collectDescendantsOfType<KtProperty> { property ->
                        property.isInCurrentFunctionBody(scope) && property.isDirectlyInvokedIn(scope)
                    }
                }.mapNotNull { property -> property.functionValueBodyExpression() }
                .plus(
                    scopes
                        .toList()
                        .flatMap { scope ->
                            scope
                                .collectDescendantsOfType<KtBinaryExpression> { expression ->
                                    expression.isInCurrentFunctionBody(scope)
                                }.mapNotNull { assignment ->
                                    val property = assignment.assignedLocalProperty(scope) ?: return@mapNotNull null
                                    if (
                                        scope.hasDirectInvocationOfAfter(
                                            properties =
                                                scope.localFunctionValueProperties(
                                                    seedProperties = setOf(property),
                                                    startOffset = assignment.textOffset,
                                                ),
                                            startOffset = assignment.textOffset,
                                        )
                                    ) {
                                        assignment.right?.unwrapArgumentExpression()?.functionValueBodyExpression()
                                    } else {
                                        null
                                    }
                                }
                        },
                ).forEach { body -> scopes.add(body) }
        } while (scopes.size != previousSize)
        return scopes
    }

    private fun KtProperty.functionValueBodyExpression(): KtExpression? =
        initializer?.unwrapArgumentExpression()?.functionValueBodyExpression()

    private fun KtExpression.functionValueBodyExpression(): KtExpression? =
        when (this) {
            is KtLambdaExpression -> bodyExpression
            is KtNamedFunction -> bodyExpression
            else -> null
        }

    private fun KtProperty.isDirectlyInvokedIn(scope: KtExpression): Boolean =
        scope.hasDirectInvocationOfAfter(
            properties = scope.localFunctionValueProperties(setOf(this), textOffset),
            startOffset = textOffset,
        )

    private fun KtExpression.hasDirectInvocationOf(properties: Set<KtProperty>): Boolean {
        val scope = this
        return scope
            .collectDescendantsOfType<KtCallExpression> { call ->
                call.isInCurrentFunctionBody(scope)
            }.any { call -> call.referencedLocalFunctionValueProperty(scope, properties) in properties } ||
            scope
                .collectDescendantsOfType<KtNameReferenceExpression> { reference ->
                    reference.isInCurrentFunctionBody(scope)
                }.any { reference ->
                    reference.referencedLocalProperty(scope, properties) in properties &&
                        reference.getStrictParentOfType<KtCallExpression>()?.isResolvedInlineArgument(reference) == true
                }
    }

    private fun KtExpression.hasDirectInvocationOfAfter(
        properties: Set<KtProperty>,
        startOffset: Int,
    ): Boolean {
        val scope = this
        return scope
            .collectDescendantsOfType<KtCallExpression> { call ->
                call.isInCurrentFunctionBody(scope) &&
                    call.textOffset > startOffset
            }.any { call ->
                val property = call.referencedLocalFunctionValueProperty(scope, properties)
                property != null &&
                    property in properties &&
                    !scope.hasAssignmentBetween(
                        property = property,
                        properties = properties,
                        startOffset = startOffset,
                        endOffset = call.textOffset,
                    )
            } ||
            scope
                .collectDescendantsOfType<KtNameReferenceExpression> { reference ->
                    reference.isInCurrentFunctionBody(scope) &&
                        reference.textOffset > startOffset
                }.any { reference ->
                    val property = reference.referencedLocalProperty(scope, properties)
                    property != null &&
                        property in properties &&
                        !scope.hasAssignmentBetween(
                            property = property,
                            properties = properties,
                            startOffset = startOffset,
                            endOffset = reference.textOffset,
                        ) &&
                        reference.getStrictParentOfType<KtCallExpression>()?.isResolvedInlineArgument(reference) == true
                }
    }

    private fun KtExpression.hasAssignmentBetween(
        property: KtProperty,
        properties: Set<KtProperty>,
        startOffset: Int,
        endOffset: Int,
    ): Boolean =
        collectDescendantsOfType<KtBinaryExpression> { expression ->
            expression.operationToken == KtTokens.EQ &&
                expression.isInCurrentFunctionBody(this) &&
                expression.textOffset > startOffset &&
                expression.textOffset < endOffset &&
                (expression.left as? KtNameReferenceExpression)
                    ?.referencedLocalProperty(this, setOf(property)) == property &&
                (expression.right?.unwrapArgumentExpression() as? KtNameReferenceExpression)
                    ?.referencedLocalProperty(this, properties) !in properties
        }.isNotEmpty()

    private fun KtExpression.localFunctionValueProperties(
        seedProperties: Set<KtProperty>,
        startOffset: Int = Int.MIN_VALUE,
    ): Set<KtProperty> {
        val properties = seedProperties.associateWith { startOffset }.toMutableMap()
        do {
            val previousSize = properties.size
            collectDescendantsOfType<KtProperty> { property -> property.isInCurrentFunctionBody(this) }
                .forEach { property ->
                    val reference =
                        property.initializer?.unwrapArgumentExpression() as? KtNameReferenceExpression
                            ?: return@forEach
                    val referencedProperty =
                        reference.referencedActiveLocalProperty(
                            scope = this,
                            properties = properties,
                            offset = property.textOffset,
                        ) ?: return@forEach
                    properties[property] = maxOf(properties.getValue(referencedProperty), property.textOffset)
                }
            collectDescendantsOfType<KtBinaryExpression> { assignment -> assignment.isInCurrentFunctionBody(this) }
                .forEach { assignment ->
                    val property = assignment.assignedLocalProperty(this) ?: return@forEach
                    val reference =
                        assignment.right?.unwrapArgumentExpression() as? KtNameReferenceExpression
                            ?: return@forEach
                    val referencedProperty =
                        reference.referencedActiveLocalProperty(
                            scope = this,
                            properties = properties,
                            offset = assignment.textOffset,
                        ) ?: return@forEach
                    properties[property] = maxOf(properties.getValue(referencedProperty), assignment.textOffset)
                }
        } while (properties.size != previousSize)
        return properties.keys
    }

    private fun KtNameReferenceExpression.referencedActiveLocalProperty(
        scope: KtExpression,
        properties: Map<KtProperty, Int>,
        offset: Int,
    ): KtProperty? {
        val property = referencedLocalProperty(scope, properties.keys) ?: return null
        val startOffset = properties[property] ?: return null
        return property.takeIf {
            offset > startOffset &&
                !scope.hasAssignmentBetween(
                    property = property,
                    properties = setOf(property),
                    startOffset = startOffset,
                    endOffset = offset,
                )
        }
    }

    private fun KtBinaryExpression.assignedLocalProperty(scope: KtExpression): KtProperty? {
        if (operationToken != KtTokens.EQ) return null
        val reference = left as? KtNameReferenceExpression ?: return null
        return reference.referencedLocalProperty(scope, emptySet())
    }

    private fun KtCallExpression.referencedLocalFunctionValueProperty(
        scope: KtExpression,
        properties: Set<KtProperty>,
    ): KtProperty? =
        (
            ((parent as? KtQualifiedExpression)?.receiverExpression as? KtNameReferenceExpression)
                ?.takeIf {
                    (parent as? KtQualifiedExpression)?.selectorExpression == this &&
                        (calleeExpression as? KtNameReferenceExpression)?.getReferencedName() == "invoke"
                }
                ?: calleeExpression as? KtNameReferenceExpression
        )?.referencedLocalProperty(scope, properties)

    private fun KtNameReferenceExpression.referencedLocalProperty(
        scope: KtExpression,
        properties: Set<KtProperty>,
    ): KtProperty? =
        resolvedLocalProperty()
            ?: scope.visibleLocalProperty(getReferencedName(), this)
            ?: properties.singleOrNull { property -> property.name == getReferencedName() }

    private fun KtExpression.visibleLocalProperty(
        name: String,
        reference: KtElement,
    ): KtProperty? =
        collectDescendantsOfType<KtProperty> { property ->
            property.isInCurrentFunctionBody(this) &&
                property.name == name &&
                property.textOffset < reference.textOffset
        }.maxByOrNull { property -> property.textOffset }

    private fun KtNameReferenceExpression.resolvedLocalProperty(): KtProperty? =
        runCatching {
            analyze(this) {
                val variableAccess = this@resolvedLocalProperty.resolveToCall() as? KaVariableAccessCall
                val variableAccessProperty = variableAccess?.symbol as? KaPropertySymbol
                variableAccessProperty?.sourcePsiSafe<KtProperty>()
                    ?: mainReference.resolveToSymbol()?.sourcePsiSafe<KtProperty>()
            }
        }.getOrNull()

    private fun KtCallExpression.resolvedLocalFunction(localFunctions: Set<KtNamedFunction>): KtNamedFunction? =
        runCatching {
            analyze(this) {
                resolveToCall()
                    ?.successfulCallOrNull<KaFunctionCall<*>>()
                    ?.symbol
                    ?.sourcePsiSafe<KtNamedFunction>()
                    ?.takeIf { function -> function in localFunctions }
            }
        }.getOrNull()

    private fun KtCallableReferenceExpression.resolvedLocalFunction(
        localFunctions: Set<KtNamedFunction>,
    ): KtNamedFunction? =
        runCatching {
            analyze(this) {
                (callableReference.mainReference.resolveToSymbol() as? KaNamedFunctionSymbol)
                    ?.sourcePsiSafe<KtNamedFunction>()
                    ?.takeIf { function -> function in localFunctions }
                    ?: resolveToCall()
                        ?.successfulCallOrNull<KaFunctionCall<*>>()
                        ?.symbol
                        ?.sourcePsiSafe<KtNamedFunction>()
                        ?.takeIf { function -> function in localFunctions }
            }
        }.getOrNull()

    /**
     * The `iterator`/`hasNext`/`next` operators of a `for` loop or the `provideDelegate`/`getValue`/`setValue`
     * operators of a property delegate. Also returns the operator applied by a compound assignment such as `a += x`.
     * Returns null for any other element.
     * Their receivers are always written explicitly, so only the declared context parameters can bring a scope.
     */
    private fun KaSession.operatorSymbols(element: KtElement): List<KaNamedFunctionSymbol>? =
        when (element) {
            is KtForExpression, is KtPropertyDelegate -> {
                element.references
                    .filterIsInstance<KtReference>()
                    .flatMap { reference -> reference.resolveToSymbols() }
                    .filterIsInstance<KaNamedFunctionSymbol>()
            }

            is KtBinaryExpression -> {
                compoundOperationCall(element)
                    ?.symbol
                    ?.let { symbol -> listOfNotNull(symbol as? KaNamedFunctionSymbol) }
            }

            else -> {
                null
            }
        }

    /** The concrete type of the iterated or delegated expression; a generic operator declares a type parameter. */
    private fun KaSession.hasConfiguredOperatorReceiver(element: KtElement): Boolean {
        val receiver =
            when (element) {
                is KtForExpression -> element.loopRange
                is KtPropertyDelegate -> element.expression
                else -> null
            }
        val classId = receiver?.expressionType?.symbol?.classId
        if (classId?.asSingleFqName()?.asString() in allowedCallReceiverTypesSet) return true
        val operation = (element as? KtBinaryExpression)?.let { compoundOperationCall(it) }
        return operation?.hasConfiguredReceiverType() == true
    }

    /** The operator call of a compound assignment; its receivers are the actual ones, not the declared ones. */
    private fun KaSession.compoundOperationCall(element: KtBinaryExpression): KaFunctionCall<*>? =
        (element.resolveToCall()?.successfulCallOrNull<KaCall>() as? KaCompoundVariableAccessCall)
            ?.compoundOperation
            ?.operationCall

    private fun KaNamedFunctionSymbol.needsLaunchedEffect(): Boolean =
        isSuspend || isConfiguredCall() || hasCoroutineScopeContextParameter() || hasConfiguredReceiverType()

    /** Context parameters that cannot be read are unknown and count as a scope, so the effect is not reported. */
    private fun KaNamedFunctionSymbol.hasCoroutineScopeContextParameter(): Boolean =
        contextParameterTypes(this)?.any { type ->
            type.symbol?.classId?.asSingleFqName() == KotlinFqNames.CoroutineScope
        } ?: true

    private fun KaNamedFunctionSymbol.hasConfiguredReceiverType(): Boolean =
        contextParameterTypes(this)?.let { contextTypes ->
            (listOfNotNull(receiverParameter?.returnType) + contextTypes)
                .mapNotNull { type -> type.symbol?.classId }
                .plus(listOfNotNull(callableId?.classId))
                .any { classId -> classId.asSingleFqName().asString() in allowedCallReceiverTypesSet }
        } ?: true

    private fun KaFunctionCall<*>.needsLaunchedEffect(
        hasExplicitReceiver: Boolean = false,
        hasNestedExternalReceiver: Boolean = false,
    ): Boolean {
        val function = symbol as? KaNamedFunctionSymbol
        if (function?.isSuspend == true) return true
        if (function?.isConfiguredCall() == true) return true
        val hasEffectCoroutineScopeReceiver =
            !hasNestedExternalReceiver &&
                hasCoroutineScopeReceiver(
                    includeFunctionReceivers = !hasExplicitReceiver,
                )
        return hasEffectCoroutineScopeReceiver || hasConfiguredReceiverType()
    }

    private fun KaCallableMemberCall<*, *>.hasCoroutineScopeReceiver(
        includeFunctionReceivers: Boolean = true,
        includeContextArguments: Boolean = true,
    ): Boolean =
        receiverTypes(
            includeFunctionReceivers = includeFunctionReceivers,
            includeContextArguments = includeContextArguments,
        )?.any { type -> type.symbol?.classId?.asSingleFqName() == KotlinFqNames.CoroutineScope } ?: true

    private fun KtElement.hasConfiguredCall(): Boolean =
        runCatching {
            analyze(this) {
                val operators = operatorSymbols(this@hasConfiguredCall)
                if (operators != null) {
                    return@analyze operators.any { function ->
                        function.isConfiguredCall() || function.hasConfiguredReceiverType()
                    } || hasConfiguredOperatorReceiver(this@hasConfiguredCall)
                }
                val call =
                    this@hasConfiguredCall
                        .resolveToCall()
                        ?.successfulCallOrNull<KaFunctionCall<*>>()
                        ?: return@analyze false
                (call.symbol as? KaNamedFunctionSymbol)?.isConfiguredCall() == true || call.hasConfiguredReceiverType()
            }
        }.getOrDefault(false)

    private fun KtLambdaExpression.hasCoroutineScopeReceiver(): Boolean =
        runCatching {
            analyze(this) {
                listOfNotNull(
                    (functionLiteral.functionType as? KaFunctionType)?.receiverType,
                    (expectedType as? KaFunctionType)?.receiverType,
                ).any { type ->
                    !type.isMarkedNullable &&
                        (
                            type.symbol?.classId?.asSingleFqName() == KotlinFqNames.CoroutineScope ||
                                type.allSupertypes.any { supertype ->
                                    supertype.symbol?.classId?.asSingleFqName() == KotlinFqNames.CoroutineScope
                                }
                        )
                }
            }
        }.getOrDefault(false)

    private fun KtNamedFunction.hasCoroutineScopeReceiver(): Boolean =
        runCatching {
            analyze(this) {
                val receiverType = receiverTypeReference?.type ?: return@analyze false
                !receiverType.isMarkedNullable &&
                    (
                        receiverType.symbol?.classId?.asSingleFqName() == KotlinFqNames.CoroutineScope ||
                            receiverType.allSupertypes.any { supertype ->
                                supertype.symbol?.classId?.asSingleFqName() == KotlinFqNames.CoroutineScope
                            }
                    )
            }
        }.getOrDefault(false)

    private fun KaNamedFunctionSymbol.isConfiguredCall(): Boolean =
        callableId?.asSingleFqName()?.asString() in allowedCallNamesSet

    private fun KaCallableMemberCall<*, *>.hasConfiguredReceiverType(): Boolean =
        receiverTypes()
            ?.mapNotNull { type ->
                type.symbol
                    ?.classId
                    ?.asSingleFqName()
                    ?.asString()
            }?.any { type -> type in allowedCallReceiverTypesSet } ?: true

    /** The receiver types of this call; null when its context arguments are requested but cannot be read. */
    private fun KaCallableMemberCall<*, *>.receiverTypes(
        includeFunctionReceivers: Boolean = true,
        includeContextArguments: Boolean = true,
    ): List<KaType>? {
        val functionReceivers =
            if (includeFunctionReceivers) {
                listOfNotNull(
                    partiallyAppliedSymbol.dispatchReceiver?.type,
                    partiallyAppliedSymbol.extensionReceiver?.type,
                )
            } else {
                emptyList()
            }
        if (!includeContextArguments) return functionReceivers
        val contextReceivers = contextArguments(partiallyAppliedSymbol)?.map { receiver -> receiver.type }
        return contextReceivers?.let { functionReceivers + it }
    }

    private fun KaPropertySymbol.hasCoroutineScopeReceiver(): Boolean =
        receiverParameter
            ?.returnType
            ?.symbol
            ?.classId
            ?.asSingleFqName() == KotlinFqNames.CoroutineScope ||
            callableId?.classId?.asSingleFqName() == KotlinFqNames.CoroutineScope

    private fun KaPropertySymbol.isCoroutineContext(): Boolean =
        callableId?.asSingleFqName() == KotlinFqNames.CoroutineContext

    private fun KaNamedFunctionSymbol.hasCoroutineScopeReceiver(): Boolean =
        receiverParameter
            ?.returnType
            ?.symbol
            ?.classId
            ?.asSingleFqName() == KotlinFqNames.CoroutineScope ||
            callableId?.classId?.asSingleFqName() == KotlinFqNames.CoroutineScope

    internal companion object {
        private val NonFunctionCallBinaryOperations =
            setOf(
                KtTokens.EQ,
                KtTokens.ANDAND,
                KtTokens.OROR,
                KtTokens.ELVIS,
                KtTokens.EQEQEQ,
                KtTokens.EXCLEQEQEQ,
            )

        val UnnecessaryLaunchedEffect =
            """
            LaunchedEffect is unnecessary when its body only calls non-suspending functions. Use keyed SideEffect instead.
            """.trimIndent()
    }
}
