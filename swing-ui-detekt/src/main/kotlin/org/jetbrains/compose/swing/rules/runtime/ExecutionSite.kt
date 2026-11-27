// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.runtime

import com.intellij.psi.PsiElement
import org.jetbrains.compose.swing.rules.core.node.NODE_PACKAGE_NAME
import org.jetbrains.compose.swing.rules.core.node.SWING_NODE_UPDATER
import org.jetbrains.compose.swing.rules.core.node.UPDATE
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtAnonymousInitializer
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtObjectLiteralExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.psiUtil.parents

/** Where a piece of code runs relative to the composition that reaches it. */
internal enum class ExecutionSite {
    /** The body of a composable function or lambda, or an inline lambda passed from there. */
    COMPOSITION,

    /** A lambda of `SideEffect`, `DisposableEffect` (with `onDispose`), `LaunchedEffect` or `produceState`. */
    EFFECT,

    /**
     * The `update` lambda of `SwingNode`, `MenuNode` or `ExistingSwingNode` itself. Compose Runtime calls it while
     * composing, so code written directly in it, outside any `set`, `update` or `reconcile` block, runs at
     * composition time.
     */
    NODE_UPDATE_LAMBDA,

    /**
     * A `set`, `update`, `reconcile` or `reconcileWithChildren` block inside a node's `update` lambda. Compose
     * Runtime defers these blocks to apply time. An `init` block runs once per node and is [OUTSIDE].
     */
    NODE_UPDATE,

    /** Everything else: node factories, callbacks, listeners and lambdas handed to another thread. */
    OUTSIDE,
}

/**
 * Whether `androidx.compose.runtime.Composable` resolves from the module this element belongs to. The check for
 * declaration rules that run only in a module that uses Compose.
 */
internal fun KtElement.composeRuntimeResolves(): Boolean =
    runCatching { analyze(this) { findClass(ClassId.topLevel(ComposeFqNames.Composable)) != null } }
        .getOrDefault(false)

/** Classifies an element by walking up through the lambdas that enclose it. */
internal object ExecutionSites {
    private val effectFunctions: Set<Name> =
        setOf(
            "SideEffect",
            "DisposableEffect",
            "LaunchedEffect",
            "produceState",
        ).mapTo(mutableSetOf(), Name::identifier)
    private val updaterBlockFunctions: Set<Name> =
        setOf("set", "update", "reconcile").mapTo(mutableSetOf(), Name::identifier)
    private val updaterTopLevelFunctions: Set<Name> = setOf(Name.identifier("reconcileWithChildren"))
    private val rememberName = Name.identifier("remember")
    private val rememberSaveableName = Name.identifier("rememberSaveable")
    private val retainName = Name.identifier("retain")

    /** Coroutine scopes that keep the dispatcher of the effect that calls them. */
    private val scopeFunctions: Set<Name> =
        setOf("coroutineScope", "supervisorScope").mapTo(mutableSetOf(), Name::identifier)
    private val coroutinesPackage = FqName("kotlinx.coroutines")
    private val nodeFunctions: Set<Name> =
        setOf("SwingNode", "MenuNode", "ExistingSwingNode").mapTo(mutableSetOf(), Name::identifier)
    private val invokeName = Name.identifier("invoke")
    private val onDispose =
        CallableId(
            ClassId(FqName("androidx.compose.runtime"), Name.identifier("DisposableEffectScope")),
            Name.identifier("onDispose"),
        )

    /** The execution site of [element], inside the session [session]. */
    fun of(
        session: KaSession,
        element: KtElement,
    ): ExecutionSite = with(session) { siteAbove(element.parent, pending = null) }

    /**
     * The receiver parameter of the nearest lambda around [element] that is the block of a node updater's `set`,
     * `update`, `reconcile` or `reconcileWithChildren`, which stands for the node being updated; null when there is
     * none or the analysis cannot tell.
     */
    fun nodeUpdaterReceiver(
        session: KaSession,
        element: KtElement,
    ): KaSymbol? =
        with(session) {
            element.parents
                .takeWhile { !(it is KtDeclaration && it !is KtFunctionLiteral) }
                .filterIsInstance<KtLambdaExpression>()
                .firstOrNull { lambda -> enclosingCall(lambda)?.symbol?.callableId?.let(::isUpdaterBlock) == true }
                ?.functionLiteral
                ?.symbol
                ?.receiverParameter
        }

    /** Walks up from [node]; [pending] is the effect or update lambda passed through so far. */
    private fun KaSession.siteAbove(
        node: PsiElement?,
        pending: ExecutionSite?,
    ): ExecutionSite =
        when {
            node == null -> {
                ExecutionSite.OUTSIDE
            }

            node is KtLambdaExpression -> {
                siteThroughLambda(node, pending)
            }

            node is KtNamedFunction || node is KtPropertyAccessor -> {
                if (isComposableBoundary(node)) {
                    pending ?: ExecutionSite.COMPOSITION
                } else {
                    ExecutionSite.OUTSIDE
                }
            }

            node is KtAnonymousInitializer || (node is KtProperty && !node.isLocal) -> {
                LambdaArgumentSites.objectLiteralOf(node)?.let { siteAbove(it.parent, pending) }
                    ?: ExecutionSite.OUTSIDE
            }

            node.endsWalk() -> {
                ExecutionSite.OUTSIDE
            }

            else -> {
                siteAbove(node.parent, pending)
            }
        }

    /**
     * A declaration that composition does not run through, other than a lambda's function, a local variable or a
     * destructuring declaration, whose initializer runs where it is written.
     */
    private fun PsiElement.endsWalk(): Boolean =
        this is KtFile ||
            (
                this is KtDeclaration &&
                    this !is KtFunctionLiteral &&
                    this !is KtDestructuringDeclaration &&
                    !(this is KtProperty && isLocal)
            )

    private fun KaSession.siteThroughLambda(
        lambda: KtLambdaExpression,
        pending: ExecutionSite?,
    ): ExecutionSite =
        if (isComposableBoundary(lambda)) {
            pending ?: ExecutionSite.COMPOSITION
        } else {
            lambdaSite(lambda)?.let {
                siteAbove(
                    lambda.parent,
                    pending ?: it.takeIf { site -> site != ExecutionSite.COMPOSITION },
                )
            }
                ?: ExecutionSite.OUTSIDE
        }

    /**
     * What a non-composable lambda passes through: [ExecutionSite.EFFECT], [ExecutionSite.NODE_UPDATE_LAMBDA] or
     * [ExecutionSite.NODE_UPDATE] for the lambdas the rules name, [ExecutionSite.COMPOSITION] for one that runs
     * where it is written, null when it runs later.
     */
    private fun KaSession.lambdaSite(lambda: KtLambdaExpression): ExecutionSite? =
        if (LambdaArgumentSites.isImmediatelyInvoked(this, lambda)) {
            ExecutionSite.COMPOSITION
        } else {
            enclosingCall(lambda)?.let { LambdaArgumentSites.siteIn(it, lambda) }
        }

    /** What the lambda arguments of a resolved call mean for the code inside them. */
    private object LambdaArgumentSites {
        /** The site of the `block` of a known callee, null for any other callee. */
        fun blockSite(id: CallableId): ExecutionSite? =
            when {
                id == onDispose || id.isTopLevelIn(ComposeFqNames.runtime, effectFunctions) -> {
                    ExecutionSite.EFFECT
                }

                isUpdaterBlock(id) -> {
                    ExecutionSite.NODE_UPDATE
                }

                id.isCalculation() || id.isTopLevelIn(coroutinesPackage, scopeFunctions) -> {
                    ExecutionSite.COMPOSITION
                }

                else -> {
                    null
                }
            }

        /**
         * The site of [lambda], an argument of [call]. A known callee runs only the lambda that is its last
         * parameter: a lambda passed as a key or a stored value is data, not a block.
         */
        fun siteIn(
            call: KaFunctionCall<*>,
            lambda: KtLambdaExpression,
        ): ExecutionSite? {
            val function = call.symbol as? KaNamedFunctionSymbol
            val id = function?.callableId
            val parameter = call.valueArgumentMapping[lambda]?.symbol
            val isBlock = parameter != null && parameter == function?.valueParameters?.lastOrNull()
            val runsInline =
                function?.isInline == true && parameter != null && !parameter.isNoinline && !parameter.isCrossinline
            val family = id?.let(::blockSite)
            return when {
                id == null -> {
                    null
                }

                id.isTopLevelIn(NODE_PACKAGE_NAME, nodeFunctions) -> {
                    ExecutionSite.NODE_UPDATE_LAMBDA.takeIf { parameter?.name == UPDATE }
                }

                family != null -> {
                    family.takeIf { isBlock }
                }

                runsInline -> {
                    ExecutionSite.COMPOSITION
                }

                else -> {
                    null
                }
            }
        }

        /** Whether the lambda is called where it is written: `({ ... })()` or `{ ... }.invoke()`. */
        fun isImmediatelyInvoked(
            session: KaSession,
            lambda: KtLambdaExpression,
        ): Boolean {
            val written = lambda.parents.takeWhile { it is KtParenthesizedExpression }.lastOrNull() ?: lambda
            return when (val parent = written.parent) {
                is KtCallExpression -> {
                    parent.calleeExpression == written && session.invokesFunctionValue(parent)
                }

                is KtDotQualifiedExpression if parent.receiverExpression == written -> {
                    (parent.selectorExpression as? KtCallExpression)?.let { session.invokesFunctionValue(it) } == true
                }

                else -> {
                    false
                }
            }
        }

        /** Whether [call] resolves to the `invoke` member of a function type, not to a user `invoke` extension. */
        private fun KaSession.invokesFunctionValue(call: KtCallExpression): Boolean {
            val id =
                call
                    .resolveToCall()
                    ?.successfulFunctionCallOrNull()
                    ?.symbol
                    ?.callableId
            return id?.callableName == invokeName && id.classId?.asString()?.startsWith("kotlin/Function") == true
        }

        /** The object expression whose initializer or property initializer is [member], null for any other member. */
        fun objectLiteralOf(member: PsiElement): KtObjectLiteralExpression? =
            ((member.parent as? KtClassBody)?.parent as? KtObjectDeclaration)?.parent as? KtObjectLiteralExpression
    }

    /** A block of the update scope that runs on every update: `set`, `update`, `reconcile`, not `init`. */
    private fun isUpdaterBlock(id: CallableId): Boolean =
        (id.classId == SWING_NODE_UPDATER && id.callableName in updaterBlockFunctions) ||
            id.isTopLevelIn(NODE_PACKAGE_NAME, updaterTopLevelFunctions)

    /** `remember`, `rememberSaveable` and `retain` run their calculation while composing. */
    private fun CallableId.isCalculation(): Boolean =
        isTopLevelIn(ComposeFqNames.runtime, setOf(rememberName)) ||
            isTopLevelIn(ComposeFqNames.runtimeSaveable, setOf(rememberSaveableName)) ||
            isTopLevelIn(ComposeFqNames.runtimeRetain, setOf(retainName))

    private fun CallableId.isTopLevelIn(
        packageName: FqName,
        names: Set<Name>,
    ): Boolean = this.packageName == packageName && classId == null && callableName in names

    private fun KaSession.enclosingCall(lambda: KtLambdaExpression): KaFunctionCall<*>? =
        lambda.parents
            .takeWhile { it !is KtDeclaration && it !is KtLambdaExpression }
            .filterIsInstance<KtCallExpression>()
            .firstOrNull()
            ?.resolveToCall()
            ?.successfulFunctionCallOrNull()
}
