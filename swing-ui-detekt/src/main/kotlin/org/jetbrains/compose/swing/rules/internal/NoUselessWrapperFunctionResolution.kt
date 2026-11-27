// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.internal

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.singleFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSamConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtQualifiedExpression

/**
 * Whether the call resolves to exactly one callable, every value parameter of [function] is
 * referenced through a resolved reference in the call, and the callable is one the wrapper's callers
 * could also reach. A call that does not resolve to one callable is not judged.
 *
 * The target and declarations used to reach it must be visible to the wrapper's callers and require no
 * additional opt-ins. A private wrapper can forward to a private top-level function. Protected targets
 * are treated as unreachable.
 */
internal fun WrapperCall.forwardsToReachableDeclaration(function: KtNamedFunction): Boolean =
    analyze(call) {
        val resolved = call.resolveToCall()?.singleFunctionCallOrNull() ?: return@analyze false
        val member: KaCallableMemberCall<*, *> = resolved
        resolved.symbol.psi != function &&
            with(WrapperReads) { referencedParameters(this@forwardsToReachableDeclaration, resolved) }
                .containsAll(function.valueParameters) &&
            !isProtectedMember(resolved.symbol) &&
            function.symbol.returnType.semanticallyEquals(member.partiallyAppliedSymbol.signature.returnType) &&
            !with(WrapperAudience) { reachesNarrowerAudience(function, resolved.symbol) } &&
            !with(WrapperReads) { readsNarrowerAudience(this@forwardsToReachableDeclaration, function, resolved) } &&
            !(reachesPrivateDeclaration(resolved) && !isPrivateWrapperOfPrivateTopLevelFunction(function, resolved))
    }

/** Who can reach a declaration. The entries run from the narrowest audience to the widest, and compare so. */
private enum class DeclarationAudience { DECLARING_SCOPE, MODULE, EVERYONE }

/** Compares who can reach a wrapper with who can reach its target. */
private object WrapperAudience {
    fun KaSession.reachesNarrowerAudience(
        function: KtNamedFunction,
        target: KaCallableSymbol,
    ): Boolean {
        val wrapper = function.symbol
        return audience(target) < audience(wrapper) || !optInMarkers(wrapper).containsAll(optInMarkers(target))
    }

    // A member the wrapper reads or invokes through (an `internal` property of a parameter, the `internal`
    // function-typed property of an implicit `invoke`) is hidden from callers outside the wrapper's audience,
    // and one that requires an opt-in would impose it on callers that inline the wrapper.
    fun KaSession.readsNarrowerAudience(
        function: KtNamedFunction,
        read: Collection<KaSymbol>,
    ): Boolean {
        val wrapper = function.symbol
        val wrapperAudience = audience(wrapper)
        val wrapperMarkers = optInMarkers(wrapper)
        return read.any { symbol ->
            audience(symbol) < wrapperAudience || !wrapperMarkers.containsAll(optInMarkers(symbol))
        }
    }

    private fun KaSession.audience(symbol: KaSymbol): DeclarationAudience =
        declarationChain(symbol)
            .minOfOrNull { declaration ->
                when (declaration.visibility) {
                    KaSymbolVisibility.PRIVATE -> DeclarationAudience.DECLARING_SCOPE
                    KaSymbolVisibility.INTERNAL -> DeclarationAudience.MODULE
                    else -> DeclarationAudience.EVERYONE
                }
            } ?: DeclarationAudience.EVERYONE

    private fun KaSession.declarationChain(symbol: KaSymbol): Sequence<KaDeclarationSymbol> =
        generateSequence(symbol) { it.containingDeclaration }.filterIsInstance<KaDeclarationSymbol>()

    private fun KaSession.optInMarkers(symbol: KaSymbol): Set<ClassId> =
        declarationChain(symbol)
            .flatMap { declaration -> declaration.annotations.mapNotNull { annotation -> annotation.classId } }
            .filter { classId -> findClass(classId)?.annotations?.get(requiresOptIn)?.isNotEmpty() == true }
            .toSet()
}

private val requiresOptIn = ClassId.topLevel(FqName("kotlin.RequiresOptIn"))

/** Whether the annotation is an opt-in marker, which marks an API's audience and is not an external contract. */
internal fun KtAnnotationEntry.isOptInMarker(): Boolean =
    analyze(this) {
        val annotation = typeReference?.type as? KaClassType
        annotation
            ?.symbol
            ?.annotations
            ?.get(requiresOptIn)
            ?.isNotEmpty() == true
    }

// Both ends are visible to the same callers, so the wrapper adds nothing.
private fun isPrivateWrapperOfPrivateTopLevelFunction(
    function: KtNamedFunction,
    resolved: KaFunctionCall<*>,
): Boolean =
    function.hasModifier(KtTokens.PRIVATE_KEYWORD) &&
        (resolved.symbol as? KaNamedFunctionSymbol)?.location == KaSymbolLocation.TOP_LEVEL

/** Reads the symbols a wrapper's call refers to, through its arguments and receivers. */
private object WrapperReads {
    fun KaSession.referencedParameters(
        wrapper: WrapperCall,
        resolved: KaFunctionCall<*>,
    ): Set<PsiElement> {
        val roots = wrapper.roots()
        val references =
            roots.flatMap { root -> PsiTreeUtil.collectElementsOfType(root, KtNameReferenceExpression::class.java) }
        val calls = roots.flatMap { root -> PsiTreeUtil.collectElementsOfType(root, KtCallExpression::class.java) }
        val nestedReceivers =
            calls.flatMap { nested ->
                nested
                    .resolveToCall()
                    ?.singleFunctionCallOrNull()
                    ?.let { nestedCall -> receiverSymbols(nestedCall) }
                    .orEmpty()
            }
        val symbols =
            buildList {
                references.flatMapTo(this) { reference -> reference.mainReference.resolveToSymbols() }
                addAll(receiverSymbols(resolved))
                addAll(nestedReceivers)
            }
        return symbols.filterIsInstance<KaValueParameterSymbol>().mapNotNullTo(mutableSetOf()) { it.psi }
    }

    private fun WrapperCall.roots(): List<KtExpression> =
        listOfNotNull(receiver) + call.valueArguments.mapNotNull { it.getArgumentExpression() }

    fun KaSession.readsNarrowerAudience(
        wrapper: WrapperCall,
        function: KtNamedFunction,
        resolved: KaFunctionCall<*>,
    ): Boolean = with(WrapperAudience) { readsNarrowerAudience(function, readSymbols(wrapper, resolved)) }

    private fun KaSession.readSymbols(
        wrapper: WrapperCall,
        resolved: KaFunctionCall<*>,
    ): List<KaSymbol> {
        val roots = wrapper.roots()
        val referenced =
            roots
                .flatMap { root -> PsiTreeUtil.collectElementsOfType(root, KtNameReferenceExpression::class.java) }
                .flatMap { reference -> reference.mainReference.resolveToSymbols() }
        val reads = referenced + receiverSymbols(resolved)
        return reads.filter { it is KaCallableSymbol && it !is KaValueParameterSymbol }
    }

    fun KaSession.receiverSymbols(resolved: KaCallableMemberCall<*, *>): List<KaSymbol> =
        listOfNotNull(
            resolved.partiallyAppliedSymbol.dispatchReceiver,
            resolved.partiallyAppliedSymbol.extensionReceiver,
        ).filterIsInstance<KaExplicitReceiverValue>()
            .flatMap { receiver -> referencedSymbols(receiver.expression) }

    private fun KaSession.referencedSymbols(expression: KtExpression): Collection<KaSymbol> =
        ((expression as? KtQualifiedExpression)?.selectorExpression ?: expression)
            .let { it as? KtNameReferenceExpression }
            ?.mainReference
            ?.resolveToSymbols()
            .orEmpty()
}

private fun KaSession.reachesPrivateDeclaration(resolved: KaFunctionCall<*>): Boolean {
    val symbol = resolved.symbol
    val reached =
        listOfNotNull(symbol, (symbol as? KaSamConstructorSymbol)?.let { (it.returnType as? KaClassType)?.symbol }) +
            with(WrapperReads) { receiverSymbols(resolved) }.filter { it !is KaValueParameterSymbol }
    return reached.any { declaration ->
        generateSequence(declaration) { it.containingDeclaration }
            .any { (it as? KaDeclarationSymbol)?.visibility == KaSymbolVisibility.PRIVATE }
    }
}

private fun KaSession.isProtectedMember(symbol: KaCallableSymbol): Boolean {
    val declaration = symbol.fakeOverrideOriginal
    // The Analysis API reports a Java `protected` member as package-protected, and a Kotlin one as protected.
    return declaration.visibility in setOf(KaSymbolVisibility.PROTECTED, KaSymbolVisibility.PACKAGE_PROTECTED)
}

/** Whether the reference resolves to a declaration whose declared visibility is `private`. */
internal fun KtNameReferenceExpression.resolvesToPrivateDeclaration(): Boolean =
    analyze(this) {
        (mainReference.resolveToSymbols().firstOrNull() as? KaCallableSymbol)?.visibility ==
            KaSymbolVisibility.PRIVATE
    }
