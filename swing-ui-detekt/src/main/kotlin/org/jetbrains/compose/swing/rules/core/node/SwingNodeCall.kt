// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.node

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

internal val NODE_PACKAGE_NAME: FqName = FqName("org.jetbrains.compose.swing.node")
private val NODE_CALLEE_NAMES: Set<Name> = setOf(Name.identifier("SwingNode"), Name.identifier("MenuNode"))
internal val UPDATE: Name = Name.identifier("update")
internal val BLOCK: Name = Name.identifier("block")
internal val SWING_NODE_UPDATER: ClassId = ClassId(NODE_PACKAGE_NAME, Name.identifier("SwingNodeUpdater"))

/** Whether [this] names a node function or an import alias of one. */
internal fun KtCallExpression.mayBeNodeCall(): Boolean {
    val callee = (calleeExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return false
    return NODE_CALLEE_NAMES.any { it.asString() == callee } ||
        containingKtFile.importDirectives.any {
            it.aliasName == callee && it.importedFqName?.shortName() in NODE_CALLEE_NAMES
        }
}

/** Whether [this] calls the top-level `SwingNode` or `MenuNode` of the node package. */
internal fun KaFunctionCall<*>.isNodeCall(): Boolean {
    val id = symbol.callableId ?: return false
    return id.packageName == NODE_PACKAGE_NAME && id.classId == null && id.callableName in NODE_CALLEE_NAMES
}

/** The resolved node call [call] makes and its factory lambda literal, or null when it is not one. */
internal fun KaSession.nodeCallWithFactory(call: KtCallExpression): Pair<KaFunctionCall<*>, KtLambdaExpression>? {
    val resolved = call.resolveToCall()?.successfulFunctionCallOrNull()?.takeIf { it.isNodeCall() }
    val factory = resolved?.argumentExpression(Name.identifier("factory")) as? KtLambdaExpression
    return if (resolved != null && factory != null) resolved to factory else null
}

/** The argument of [this] call that maps to the parameter named [name], without its parentheses. */
internal fun KaFunctionCall<*>.argumentExpression(name: Name): KtExpression? =
    valueArgumentMapping.entries
        .firstOrNull { it.value.name == name }
        ?.key
        ?.let { KtPsiUtil.safeDeparenthesize(it) }

/** Whether [this] is `SwingNodeUpdater.set` or `SwingNodeUpdater.update`. */
internal fun KaFunctionSymbol.isUpdaterWrite(): Boolean {
    val id = callableId ?: return false
    return id.callableName in setOf(Name.identifier("set"), UPDATE) && id.classId == SWING_NODE_UPDATER
}

/** Whether [this] is the node package's `SwingNodeUpdater.declare` extension, which takes a `MirrorState`. */
internal fun KaFunctionSymbol.isUpdaterDeclare(): Boolean {
    val id = callableId ?: return false
    val mirrorState = ClassId(NODE_PACKAGE_NAME, Name.identifier("MirrorState"))
    return id.packageName == NODE_PACKAGE_NAME && id.classId == null && id.callableName == Name.identifier("declare") &&
        valueParameters.any { (it.returnType as? KaClassType)?.classId == mirrorState }
}

/**
 * An updater block: the block lambda literal of a `set` or `update` call, the parameter symbol of its receiver and
 * the class symbol of the receiver's type, or null when that type is not a class.
 */
internal class UpdaterBlock(
    val block: KtLambdaExpression,
    val receiver: KaSymbol,
    val component: KaClassSymbol?,
)

/** A node call and the updater blocks of the `update` lambda literal it passes, in source order. */
internal class NodeUpdate(
    val call: KaFunctionCall<*>,
    val blocks: List<UpdaterBlock>,
)

/** The node call [call] makes with an `update` lambda literal, or null when it is not one. */
internal fun KaSession.nodeUpdate(call: KtCallExpression): NodeUpdate? {
    val resolved = call.resolveToCall()?.successfulFunctionCallOrNull()?.takeIf { it.isNodeCall() }
    val update = resolved?.argumentExpression(UPDATE) as? KtLambdaExpression
    return if (resolved != null && update != null) NodeUpdate(resolved, updaterBlocks(update)) else null
}

/**
 * The blocks of the `set` and `update` calls that the `update` lambda literal [update] makes on its own receiver. A
 * call on any other updater, such as one the lambda captures, is left out.
 */
private fun KaSession.updaterBlocks(update: KtLambdaExpression): List<UpdaterBlock> {
    val updater = update.functionLiteral.symbol.receiverParameter ?: return emptyList()
    return update
        .collectDescendantsOfType<KtCallExpression>()
        .mapNotNull { call ->
            call
                .resolveToCall()
                ?.successfulFunctionCallOrNull()
                ?.takeIf { write ->
                    val member: KaCallableMemberCall<*, *> = write
                    write.symbol.isUpdaterWrite() && isReceiver(member.partiallyAppliedSymbol.dispatchReceiver, updater)
                }
        }.mapNotNull { write -> write.argumentExpression(BLOCK) as? KtLambdaExpression }
        .mapNotNull { block ->
            block.functionLiteral.symbol.receiverParameter?.let {
                UpdaterBlock(block, it, (it.returnType as? KaClassType)?.symbol as? KaClassSymbol)
            }
        }
}

/** The symbol named by the first Kotlin reference on [element], or null if that reference is absent or unresolved. */
internal fun KaSession.referencedSymbol(element: KtElement): KaSymbol? =
    element.references
        .filterIsInstance<KtReference>()
        .firstOrNull()
        ?.resolveToSymbol()

/** Whether [returned] returns by label from the lambda or function whose symbol is [target]; no other return does. */
internal fun KaSession.returnsFrom(
    returned: KtReturnExpression,
    target: KaSymbol,
): Boolean = returned.getTargetLabel()?.let { referencedSymbol(it) } == target
