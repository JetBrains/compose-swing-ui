// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core

import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.modifier.isChain
import org.jetbrains.compose.swing.rules.core.node.BLOCK
import org.jetbrains.compose.swing.rules.core.node.argumentExpression
import org.jetbrains.compose.swing.rules.core.node.mayBeNodeCall
import org.jetbrains.compose.swing.rules.core.node.nodeCallWithFactory
import org.jetbrains.compose.swing.rules.core.node.referencedSymbol
import org.jetbrains.compose.swing.rules.core.node.runsInline
import org.jetbrains.compose.swing.rules.core.node.scopeLiteral
import org.jetbrains.compose.swing.rules.core.node.scopeSubject
import org.jetbrains.compose.swing.rules.core.node.stdlibScopeCall
import org.jetbrains.compose.swing.rules.psi.isJdkUiDeclaration
import org.jetbrains.compose.swing.rules.runtime.ExecutionSite
import org.jetbrains.compose.swing.rules.runtime.ExecutionSites
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a raw component listener registration during composition, an effect or a node update. In a node
 * factory, only a registration on the returned widget with a listener modifier that resolves is reported. An
 * updater init block can install a listener before the first property write. A DisposableEffect may register a
 * listener that it removes on disposal.
 */
internal object ListenerAddedInComposition : ComposeSwingRule {
    override val id: String = "ListenerAddedInComposition"
    override val description: String =
        "A listener should be attached with a listener modifier, not added in composition"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val component = ClassId.fromString("java/awt/Component")
    private val modifierOwners =
        mapOf(
            "Action" to
                setOf(
                    "javax/swing/AbstractButton",
                    "javax/swing/JTextField",
                    "javax/swing/JComboBox",
                    "javax/swing/JFileChooser",
                    "java/awt/Button",
                    "java/awt/TextField",
                    "java/awt/List",
                ),
            "Adjustment" to setOf("java/awt/Adjustable"),
            "Caret" to setOf("javax/swing/text/JTextComponent"),
            "Change" to
                setOf(
                    "javax/swing/AbstractButton",
                    "javax/swing/JSlider",
                    "javax/swing/JSpinner",
                    "javax/swing/JTabbedPane",
                    "javax/swing/JProgressBar",
                    "javax/swing/JViewport",
                ),
            "Component" to setOf("java/awt/Component"),
            "Container" to setOf("java/awt/Container"),
            "Focus" to setOf("java/awt/Component"),
            "Hierarchy" to setOf("java/awt/Component"),
            "Hyperlink" to setOf("javax/swing/JEditorPane"),
            "InternalFrame" to setOf("javax/swing/JInternalFrame"),
            "Item" to setOf("java/awt/ItemSelectable"),
            "Key" to setOf("java/awt/Component"),
            "ListSelection" to setOf("javax/swing/JList"),
            "Mouse" to setOf("java/awt/Component"),
            "MouseMotion" to setOf("java/awt/Component"),
            "MouseWheel" to setOf("java/awt/Component"),
            "PropertyChange" to setOf("java/awt/Component"),
            "TreeExpansion" to setOf("javax/swing/JTree"),
            "TreeSelection" to setOf("javax/swing/JTree"),
            "TreeWillExpand" to setOf("javax/swing/JTree"),
        )

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                val name = (expression.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return
                if (name.length <= "addListener".length || !name.startsWith("add") || !name.endsWith("Listener")) return
                val message = runCatching { analyze(expression) { registrationMessage(expression, name) } }.getOrNull()
                if (message != null) reporter.report(expression, message)
            }
        }

    private fun KaSession.registrationMessage(
        call: KtCallExpression,
        name: String,
    ): String? {
        val member: KaCallableMemberCall<*, *> = call.resolveToCall()?.successfulFunctionCallOrNull() ?: return null
        val receiver = member.partiallyAppliedSymbol.extensionReceiver ?: member.partiallyAppliedSymbol.dispatchReceiver
        val modifier = listenerModifier(member.symbol, name)
        val inComposition = ExecutionSites.of(this, call) != ExecutionSite.OUTSIDE
        return when {
            receiver == null || !receiver.type.isSubtypeOf(component) -> {
                null
            }

            inComposition && isRemovedOnDispose(call) -> {
                null
            }

            modifier != null && inComposition -> {
                listenerAddedMessage(name, availableListenerModifier(modifier))
            }

            modifier != null && availableListenerModifier(modifier) != null && isOnFactoryResult(call, receiver) -> {
                listenerAddedMessage(name, modifier)
            }

            inComposition -> {
                listenerAddedMessage(name)
            }

            else -> {
                null
            }
        }
    }

    private fun KaSession.listenerModifier(
        symbol: KaCallableSymbol,
        name: String,
    ): String? {
        val event = name.removePrefix("add").removeSuffix("Listener")
        val owners = modifierOwners[event] ?: return null
        val matches =
            (sequenceOf(symbol.fakeOverrideOriginal) + symbol.allOverriddenSymbols).any {
                it.isJdkUiDeclaration() && it.callableId?.classId?.asString() in owners
            }
        return (event.replaceFirstChar(Char::lowercaseChar) + "Listener").takeIf { matches }
    }

    private fun KaSession.isOnFactoryResult(
        call: KtCallExpression,
        receiver: KaReceiverValue,
    ): Boolean =
        call.parents.filterIsInstance<KtCallExpression>().filter { it.mayBeNodeCall() }.any { enclosing ->
            nodeCallWithFactory(enclosing)?.second?.let { factory ->
                runsInline(call, factory) && isFactoryResult(receiver, factory)
            } == true
        }

    private fun KaSession.isFactoryResult(
        receiver: KaReceiverValue,
        factory: KtLambdaExpression,
    ): Boolean {
        val result = factory.bodyExpression?.statements?.lastOrNull()
        val local = (result as? KtNameReferenceExpression)?.mainReference?.resolveToSymbol()?.psi as? KtProperty
        val returned = local?.takeIf { it.isLocal && !it.isVar && it.delegate == null }
        if (returned != null && refersToTarget(receiver, returned.symbol)) return true
        val chain = (returned?.initializer ?: result) as? KtQualifiedExpression
        val scope = chain?.selectorExpression as? KtCallExpression
        val resolved = scope?.let { stdlibScopeCall(it) }
        val lambda = resolved?.argumentExpression(BLOCK) as? KtLambdaExpression
        val subject = lambda?.functionLiteral?.symbol
        return when (
            resolved
                ?.symbol
                ?.callableId
                ?.callableName
                ?.asString()
        ) {
            "apply" -> subject?.receiverParameter?.let { refersToTarget(receiver, it) } == true
            "also" -> subject?.valueParameters?.singleOrNull()?.let { refersToTarget(receiver, it) } == true
            else -> false
        }
    }

    private fun KaSession.refersToTarget(
        receiver: KaReceiverValue,
        target: KaSymbol,
    ): Boolean {
        val symbol =
            when (receiver) {
                is KaImplicitReceiverValue -> receiver.symbol
                is KaExplicitReceiverValue -> targetSymbol(receiver.expression)
                else -> null
            }
        return generateSequence(symbol) { current ->
            scopeLiteral(current)?.let { scopeSubject(it) }?.let { targetSymbol(it) }
        }.any { it == target }
    }

    private fun KaSession.targetSymbol(expression: KtExpression): KaSymbol? =
        when (expression) {
            is KtThisExpression -> referencedSymbol(expression.instanceReference)
            is KtNameReferenceExpression -> expression.mainReference.resolveToSymbol()
            else -> null
        }

    private fun isRemovedOnDispose(add: KtCallExpression): Boolean {
        val effect = add.callAncestor("DisposableEffect") ?: return false
        val remove = "remove" + add.calleeExpression?.text?.removePrefix("add")
        val receiver = add.getQualifiedExpressionForSelector()?.receiverExpression?.text
        val listener = add.valueArguments.map { it.text }
        return PsiTreeUtil.findChildrenOfType(effect, KtCallExpression::class.java).any { call ->
            call.calleeExpression?.text == remove &&
                call.getQualifiedExpressionForSelector()?.receiverExpression?.text == receiver &&
                call.valueArguments.map { it.text } == listener &&
                call.callAncestor("onDispose") != null
        }
    }

    private fun KtCallExpression.callAncestor(name: String): KtCallExpression? =
        parents.filterIsInstance<KtCallExpression>().firstOrNull { it.calleeExpression?.text == name }
}

private val listenerPackages =
    listOf(
        FqName("org.jetbrains.compose.swing.modifier.listener"),
        FqName("org.jetbrains.compose.swing.components.modifier.listener"),
    )

/** Returns the typed listener modifier if the consumer has the module that provides it. */
internal fun KaSession.availableListenerModifier(modifier: String): String? =
    modifier.takeIf {
        listenerPackages.any { pkg ->
            findTopLevelCallables(pkg, Name.identifier(modifier)).any { declaration ->
                val receiver = declaration.receiverParameter
                receiver != null && isChain(receiver.returnType)
            }
        }
    }

private fun listenerAddedMessage(
    name: String,
    modifier: String?,
): String {
    val advice =
        modifier?.let { "`SwingModifier.$it` on the component" }
            ?: "`SwingModifier.listener` with a registration for this event"
    return "`$name` registers a listener by hand. The listener can keep an old callback or stay on the component " +
        "after its node is released. Use $advice."
}

private fun listenerAddedMessage(name: String): String =
    "`$name` registers a listener from composable code. Recomposition can add it repeatedly. " +
        "Use `SwingModifier.listener` with a registration for this event."
