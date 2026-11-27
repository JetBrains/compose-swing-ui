// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.foundation

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.runtime.composeRuntimeResolves
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDelegatedSuperTypeEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Reports the layout protocol written by hand in a module where `androidx.compose.runtime.Composable` resolves: a
 * class, interface, object or object literal whose direct supertypes include `java.awt.LayoutManager` or
 * `java.awt.LayoutManager2`, unless the interface is delegated with `by`.
 *
 * A layout manager keeps each child's constraints apart from the child. `Row`, `Column` and `Box` take padding,
 * weight, alignment and arrangement from modifiers and arguments declared beside each child. Use those, or `Layout`
 * with a measure policy.
 *
 * Only a direct supertype counts: a class that extends `BorderLayout` or another layout class is not reported.
 * A plain Swing class in a module that uses Compose is reported too. An alias of `LayoutManager` counts.
 * An unresolved type is ignored.
 *
 * Also reported is an override of `getPreferredSize`, `getMinimumSize` or `getMaximumSize` of a
 * `java.awt.Component` that reads the component's own `width`, `height`, `size`, `bounds`, `x` or `y` (a call of
 * the resolved `Component` member such as `getWidth()`, or the synthetic property for it, on the implicit receiver
 * or `this`), anywhere in the getter including its lambdas but not in a class or object declared inside it. Those
 * bounds come from an earlier layout pass, so the answer follows the previous pass and the layout may need another
 * pass to settle. Size the content with a Foundation `Layout` and a measure policy. Each read is reported. A class
 * that implements `org.jetbrains.compose.swing.foundation.layout.Constrainable` is not reported, because it
 * answers at the extent its parent offers. A read in a helper the getter calls is not followed, and neither is a
 * read through another receiver, including the receiver of a scope function such as `with(child)` or of an
 * enclosing class, `insets`, a field or a property that shadows the bounds.

 */
internal object PreferFoundationLayout : ComposeSwingRule {
    override val id: String = "PreferFoundationLayout"
    override val description: String =
        "A layout should be a Foundation `Layout`, not a `LayoutManager` or a size getter that reads its own bounds"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Info
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val layoutManagerClassIds =
        setOf(ClassId.fromString("java/awt/LayoutManager"), ClassId.fromString("java/awt/LayoutManager2"))

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitClassOrObject(classOrObject: KtClassOrObject) {
                if (classOrObject.superTypeListEntries.none {
                        it !is KtDelegatedSuperTypeEntry && it.resolvesToLayoutManager()
                    } || !classOrObject.composeRuntimeResolves()
                ) {
                    return
                }
                val at =
                    classOrObject.nameIdentifier
                        ?: (classOrObject as? KtObjectDeclaration)?.getObjectKeyword()
                        ?: classOrObject
                reporter.report(at, LAYOUT_MANAGER_MESSAGE)
            }

            override fun visitNamedFunction(function: KtNamedFunction) {
                if (function.name !in SizeGetters.names || !function.hasModifier(KtTokens.OVERRIDE_KEYWORD)) return
                if (!function.composeRuntimeResolves()) return
                SizeGetters.boundsReads(function).forEach {
                    reporter.report(it, SIZE_GETTER_MESSAGE)
                }
            }
        }

    private fun KtSuperTypeListEntry.resolvesToLayoutManager(): Boolean {
        val reference = typeReference ?: return false
        return runCatching {
            analyze(reference) {
                val type = reference.type.fullyExpandedType as? KaClassType
                type != null && type.classId in layoutManagerClassIds
            }
        }.getOrDefault(false)
    }
}

/** The overrides of `Component` size getters that read the component's own bounds. */
private object SizeGetters {
    val names: Set<String> = setOf("getPreferredSize", "getMinimumSize", "getMaximumSize")

    private val component = ClassId.fromString("java/awt/Component")
    private val boundsReads =
        setOf(
            "width",
            "height",
            "size",
            "bounds",
            "x",
            "y",
            "getWidth",
            "getHeight",
            "getSize",
            "getBounds",
            "getX",
            "getY",
        )

    /** The reads of the component's own bounds in the body of [function], or nothing when it is not reported. */
    fun boundsReads(function: KtNamedFunction): List<KtNameReferenceExpression> {
        val reads =
            function.bodyExpression
                ?.collectDescendantsOfType<KtNameReferenceExpression>({ it !is KtClassOrObject }) {
                    it.getReferencedName() in boundsReads && it.isOnOwnReceiver()
                }.orEmpty()
        if (reads.isEmpty()) return emptyList()
        return runCatching {
            analyze(function) {
                val owner = function.getStrictParentOfType<KtClassOrObject>()?.symbol as? KaClassSymbol
                if (
                    owner != null && isComponentGetter(function) &&
                    !owner.defaultType.isSubtypeOf(
                        ClassId.fromString("org/jetbrains/compose/swing/foundation/layout/Constrainable"),
                    )
                ) {
                    reads.filter { isComponentBounds(it, owner) }
                } else {
                    emptyList()
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun KtNameReferenceExpression.isOnOwnReceiver(): Boolean {
        val receiver = getQualifiedExpressionForSelector()?.receiverExpression
        return receiver == null || receiver is KtThisExpression
    }

    private fun KaSession.isComponentGetter(function: KtNamedFunction): Boolean =
        (function.symbol as? KaNamedFunctionSymbol)
            ?.allOverriddenSymbols
            ?.any { it.callableId?.classId == component } == true

    private fun KaSession.isComponentBounds(
        name: KtNameReferenceExpression,
        owner: KaClassSymbol,
    ): Boolean {
        val target = (name.parent as? KtCallExpression)?.takeIf { it.calleeExpression == name } ?: name
        val resolved = target.resolveToCall()
        val function: KaCallableMemberCall<*, *>? = resolved?.successfulFunctionCallOrNull()
        val access: KaCallableMemberCall<*, *>? = resolved?.successfulVariableAccessCall()
        val symbol = function?.symbol ?: access?.symbol ?: return false
        val getter = if (symbol is KaSyntheticJavaPropertySymbol) symbol.javaGetterSymbol else symbol
        val receiver =
            function?.partiallyAppliedSymbol?.dispatchReceiver ?: access?.partiallyAppliedSymbol?.dispatchReceiver
        return isOnOwner(receiver, owner) && isDeclaredOnComponent(getter)
    }

    private fun KaSession.isOnOwner(
        receiver: KaReceiverValue?,
        owner: KaClassSymbol,
    ): Boolean =
        when (receiver) {
            is KaImplicitReceiverValue -> {
                receiver.symbol == owner
            }

            is KaExplicitReceiverValue -> {
                ((receiver.expression as? KtThisExpression)?.expressionType as? KaClassType)?.symbol == owner
            }

            else -> {
                false
            }
        }

    /** `JComponent` overrides `getWidth`, `getHeight`, `getX` and `getY`, so the override chain is searched too. */
    private fun KaSession.isDeclaredOnComponent(symbol: KaCallableSymbol): Boolean =
        symbol.callableId?.classId == component ||
            symbol.allOverriddenSymbols.any { it.callableId?.classId == component }
}

private const val LAYOUT_MANAGER_MESSAGE =
    "This declaration defines a layout by hand. A child's layout settings are harder to find. " +
        "Use `Row`, `Column` or `Box`, or `Layout` with a measure policy."

private const val SIZE_GETTER_MESSAGE =
    "This size getter reads the component's current size or position. " +
        "The reported size can be stale after the content changes. " +
        "Size the content with `Layout` and a measure policy, or an existing Foundation layout."
