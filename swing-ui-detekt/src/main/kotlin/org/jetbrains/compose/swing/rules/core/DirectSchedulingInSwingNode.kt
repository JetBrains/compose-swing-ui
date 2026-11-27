// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.node.NODE_PACKAGE_NAME
import org.jetbrains.compose.swing.rules.runtime.ExecutionSite
import org.jetbrains.compose.swing.rules.runtime.ExecutionSites
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtAnonymousInitializer
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports `SwingUtilities.invokeLater`, `EventQueue.invokeLater` and a `javax.swing.Timer` constructed with a
 * delay of `0` when they run from a node: in a `set`, `update` or `reconcile` block of a node update, or in a
 * member function or property of a class that extends `SwingModifier.Node` or `SwingComponentNode`. Such
 * a node has `requestAfterValidation`, which coalesces repeated requests and drops them when the node detaches.
 *
 * The composition body, the `update` lambda itself, an effect, a node `init` block, a node `factory`, callbacks and
 * listeners outside a node member, and a call inside the lambda handed to `requestAfterValidation` are not
 * reported. The composition body and the `update` lambda belong to [WorkScheduledDuringComposition]. A call in an
 * argument that is evaluated before the request is made is not inside the lambda and is reported. Other
 * schedulers can be added by fully qualified name in `additionalReportedFunctions`. The built-in `Timer` check
 * reports only construction with a literal `0` delay.
 *
 * The rule resolves calls and types, so it runs only under the type-resolving tasks (`detektMain`, `detektTest`,
 * `detektTestFixtures`). A call that does not resolve is never reported.
 */
internal object DirectSchedulingInSwingNode : ComposeSwingRule {
    override val id: String = "DirectSchedulingInSwingNode"
    override val description: String = "Work scheduled directly from a Swing node can outlive it"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Info
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val invokeLater = Name.identifier("invokeLater")
    private val requestAfterValidation = Name.identifier("requestAfterValidation")
    private val schedulers =
        setOf(
            CallableId(ClassId.fromString("javax/swing/SwingUtilities"), invokeLater),
            CallableId(ClassId.fromString("java/awt/EventQueue"), invokeLater),
        )
    private val timer = ClassId.fromString("javax/swing/Timer")
    private val nodeTypes =
        listOf(
            ClassId(FqName("org.jetbrains.compose.swing.modifier"), FqName("SwingModifier.Node"), false),
            ClassId(NODE_PACKAGE_NAME, Name.identifier("SwingComponentNode")),
        )

    private val aliasedFqNames = schedulers.map { it.asSingleFqName() }.toSet() + timer.asSingleFqName()

    /** The local names that the file's import aliases give to a scheduler or to `Timer`. */
    private fun aliasesIn(file: KtFile): Set<String> =
        file.importDirectives
            .filter { it.aliasName != null && it.importedFqName in aliasedFqNames }
            .mapNotNull { it.aliasName }
            .toSet()

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            private val additionalReportedFunctions = AdditionalReportedFunctions(config)

            override fun visitCallExpression(expression: KtCallExpression) {
                val name = expression.calleeExpression?.text
                val named = name == invokeLater.asString() || name == timer.shortClassName.asString()
                if (!named &&
                    !additionalReportedFunctions.mayMatch(expression) &&
                    name !in aliasesIn(expression.containingKtFile)
                ) {
                    return
                }
                val message =
                    runCatching {
                        analyze(
                            expression,
                        ) { bypassOf(expression, additionalReportedFunctions) }
                    }.getOrNull()
                        ?: return
                reporter.report(expression, message)
            }
        }

    /** The finding's message for [call], or null when [call] is not a bypass of `requestAfterValidation`. */
    private fun KaSession.bypassOf(
        call: KtCallExpression,
        additionalReportedFunctions: AdditionalReportedFunctions,
    ): String? {
        val resolved = call.resolveToCall()?.successfulFunctionCallOrNull() ?: return null
        val callee = resolved.symbol.callableId
        val inUpdate = ExecutionSites.of(this, call) == ExecutionSite.NODE_UPDATE
        val message =
            when {
                callee in schedulers -> {
                    schedulingMessage("${callee?.classId?.shortClassName}.invokeLater", inUpdate)
                }

                resolved.symbol is KaConstructorSymbol && resolved.symbol.returnType.isSubtypeOf(timer) -> {
                    TIMER_MESSAGE.takeIf { call.valueArguments.firstOrNull()?.text == "0" }
                }

                else -> {
                    null
                }
            } ?: additionalReportedFunctions.match(this, resolved.symbol)?.let { schedulingMessage(it, inUpdate) }
        return message?.takeIf { (inUpdate || inNodeMember(call)) && !insideRequest(call) }
    }

    /** Whether the member that encloses [call] is declared by a class that extends a node base. */
    private fun KaSession.inNodeMember(call: KtCallExpression): Boolean {
        val member = call.parents.firstOrNull { it.isMemberBoundary() }
        val owner = member?.takeUnless { it is KtAnonymousInitializer || it is KtClassOrObject }?.parent?.parent
        val type = ((owner as? KtClassOrObject)?.symbol as? KaClassSymbol)?.defaultType
        return type != null && nodeTypes.any { type.isSubtypeOf(it) }
    }

    private fun PsiElement.isMemberBoundary(): Boolean =
        this is KtAnonymousInitializer ||
            this is KtClassOrObject ||
            (this is KtNamedFunction && !isLocal) ||
            (this is KtProperty && !isLocal)

    /** Whether [call] runs in the lambda that is written as an argument of `requestAfterValidation`. */
    private fun KaSession.insideRequest(call: KtCallExpression): Boolean =
        call.parents
            .takeWhile { !it.isMemberBoundary() }
            .filterIsInstance<KtCallExpression>()
            .any { request ->
                val id =
                    request
                        .resolveToCall()
                        ?.successfulFunctionCallOrNull()
                        ?.symbol
                        ?.callableId
                id?.packageName == NODE_PACKAGE_NAME &&
                    id.callableName == requestAfterValidation &&
                    request.valueArguments.any {
                        val action = it.getArgumentExpression()
                        action is KtLambdaExpression && PsiTreeUtil.isAncestor(action, call, true)
                    }
            }
}

private const val TIMER_MESSAGE =
    "This node creates a zero-delay Swing timer. Once started, it can keep firing after the node detaches. " +
        "If this timer belongs to the node, start it on attach and stop it on detach."

private fun schedulingMessage(
    call: String,
    inUpdate: Boolean,
): String =
    if (inUpdate) {
        "`$call` posts work from a node update. The callback can run after the component is released. " +
            "Apply ordinary property changes directly in the update block. If this scheduler is required, " +
            "cancel the work from a modifier node on detach or check `isAttached` in its callback."
    } else {
        "`$call` posts work that can run after the node detaches. To defer work during Swing validation, " +
            "use `requestAfterValidation` on the attached node with a stable callback so pending requests coalesce. " +
            "If this scheduler is required, cancel the work on detach or check `isAttached` in its callback."
    }
