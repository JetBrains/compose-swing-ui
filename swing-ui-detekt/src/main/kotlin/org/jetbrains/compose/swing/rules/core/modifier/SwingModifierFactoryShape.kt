// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.modifier

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.psi.declaresLibraryType
import org.jetbrains.compose.swing.rules.psi.hasVisibleNamesake
import org.jetbrains.compose.swing.rules.psi.isLibraryCompanionValue
import org.jetbrains.compose.swing.rules.psi.resolvesImportedName
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.parents
import org.jetbrains.kotlin.psi.psiUtil.unwrapNullability

/**
 * Reports a `SwingModifier` factory that returns the element it builds instead of the chain.
 *
 * A caller reads one type all the way through a chain of factory calls. A factory that narrows its
 * return type to the element it builds makes callers depend on the concrete type, and so makes the element
 * part of the API.
 *
 * A factory declared as an extension on `SwingModifier` is reported when its return type, declared or inferred, is a
 * subtype of `SwingModifier` rather than `SwingModifier` itself. A nullable return type is a lookup of an element in
 * a chain, which cannot be chained further, so it is not reported.
 */
internal object SwingModifierFactoryReturnType : ComposeSwingRule {
    override val id: String = "SwingModifierFactoryReturnType"
    override val description: String = "A `SwingModifier` factory should declare `SwingModifier` as its return type"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitNamedFunction(function: KtNamedFunction) {
                reportIfReturnTypeIsNotTheChain(function)
            }

            override fun visitProperty(property: KtProperty) {
                if (property.isFactoryCandidate()) reportIfReturnTypeIsNotTheChain(property)
            }

            private fun reportIfReturnTypeIsNotTheChain(declaration: KtCallableDeclaration) {
                val candidate = declaration.factoryCandidate() ?: return
                if (!candidate.receiverIsChain || candidate.returnsChain) return
                val returnType = declaration.typeReference
                reporter.report(
                    returnType ?: declaration.nameIdentifier ?: declaration,
                    factoryReturnTypeMessage(declaration.name, returnType?.text ?: candidate.returnTypeName),
                )
            }
        }

    private fun factoryReturnTypeMessage(
        name: String?,
        returnTypeText: String,
    ): String =
        "The `$name` factory returns `$returnTypeText` instead of `$SWING_MODIFIER`. " +
            "Callers then depend on that concrete type, so the factory cannot change what it builds " +
            "without breaking them. Declare `$SWING_MODIFIER` as the return type."
}

/**
 * Reports a `SwingModifier` factory that is not declared as an extension on the chain.
 *
 * A factory is declared as an extension on `SwingModifier` so that calls chain fluently. A factory that
 * is not an extension has to be joined onto the chain by hand with `then`.
 *
 * A function, or a top-level property with a getter, returning `SwingModifier` or a subtype whose receiver is not
 * `SwingModifier` is reported, whatever its visibility and whatever its return type is. A property with an
 * initializer holds a modifier instead of building one and is not a factory.
 */
internal object SwingModifierFactoryExtensionFunction : ComposeSwingRule {
    override val id: String = "SwingModifierFactoryExtensionFunction"
    override val description: String = "A `SwingModifier` factory should be an extension on `SwingModifier`"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitNamedFunction(function: KtNamedFunction) {
                if (function.isLocal || function.isMemberOfTheChain()) return
                reportIfNotExtension(function)
            }

            override fun visitProperty(property: KtProperty) {
                if (property.isFactoryCandidate()) reportIfNotExtension(property)
            }

            private fun reportIfNotExtension(declaration: KtCallableDeclaration) {
                val candidate = declaration.factoryCandidate() ?: return
                if (!candidate.receiverIsChain) {
                    reporter.report(declaration, factoryNotExtensionMessage(declaration.name))
                }
            }
        }

    private fun factoryNotExtensionMessage(name: String?): String =
        "The `$name` factory is not an extension on `$SWING_MODIFIER`. " +
            "Callers build a chain by calling one factory after another, " +
            "and only an extension joins that chain. " +
            "Declare it as an extension on `$SWING_MODIFIER` and build the result on `this`. " +
            "If the factory has another receiver now, take that value as a parameter."
}

/** What the factory gate learned of a declaration that passed it: its receiver and what it returns. */
internal class FactoryCandidate(
    val receiverIsChain: Boolean,
    val returnsChain: Boolean,
    val returnTypeName: String,
)

private val swingModifierId = ClassId.topLevel(FqName(SWING_MODIFIER_FQN))
private val parentDataModifierId = ClassId.topLevel(FqName("org.jetbrains.compose.swing.layout.ParentDataModifier"))

/**
 * The candidate [this] makes, or null when its resolved return type is not a `SwingModifier`
 * or is a `ParentDataModifier`, or it does not resolve.
 */
internal fun KtCallableDeclaration.factoryCandidate(): FactoryCandidate? =
    runCatching {
        analyze(this) {
            val declared = this@factoryCandidate.symbol as? KaCallableSymbol
            val returned = declared?.returnType?.fullyExpandedType as? KaClassType
            val receiver = declared?.receiverParameter?.returnType?.fullyExpandedType as? KaClassType
            returned
                ?.takeIf { it.isSubtypeOf(swingModifierId) && !it.isSubtypeOf(parentDataModifierId) }
                ?.let {
                    FactoryCandidate(
                        receiverIsChain = receiver?.classId == swingModifierId,
                        returnsChain = it.classId == swingModifierId || it.isMarkedNullable,
                        returnTypeName = it.classId.shortClassName.asString(),
                    )
                }
        }
    }.getOrNull()

/**
 * Whether [this] names the library chain in a form this PSI-only rule can identify reliably.
 *
 * An arbitrary qualified name ending in `SwingModifier` is not enough: a consumer can define
 * `Other.SwingModifier`, and resolving that name would make the rule depend on a compiler classpath.
 * Keep the accepted forms to the imported/simple name and the library's exact FQN.
 */
internal fun KtTypeReference?.declaresSwingModifier(): Boolean =
    (this?.typeElement?.unwrapNullability() as? KtUserType)?.let { type ->
        type.declaresLibraryType(SWING_MODIFIER_FQN)
    } == true

internal const val SWING_MODIFIER_PACKAGE: String = "org.jetbrains.compose.swing.modifier"

internal const val SWING_MODIFIER_FQN: String = "$SWING_MODIFIER_PACKAGE.$SWING_MODIFIER"

/**
 * Whether [this] is declared inside `SwingModifier` itself, where it is already on the chain and an
 * extension receiver would say the same thing twice.
 */
internal fun KtCallableDeclaration.isMemberOfTheChain(): Boolean =
    parents.filterIsInstance<KtClassOrObject>().any {
        it.name == SWING_MODIFIER && containingKtFile.packageFqName.asString() == SWING_MODIFIER_PACKAGE
    } || isImplementingSomething()

/**
 * Whether [this] property is a factory candidate: a top-level `val` with a getter, the shape a property
 * takes when it acts as a `SwingModifier` factory.
 */
internal fun KtProperty.isFactoryCandidate(): Boolean = containingClassOrObject == null && !isVar && getter != null

internal object ModifierComposed : ComposeSwingRule {
    override val id: String = "ModifierComposed"
    override val description: String = "SwingModifier.composed should be used with caution"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = false

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid {
        val customModifiers = config.valueOrDefault("customModifiers", emptyList<String>()).toSet()
        return object : KtVisitorVoid() {
            override fun visitNamedFunction(function: KtNamedFunction) {
                val receiver = function.receiverTypeReference ?: return
                val isModifier = receiver.declaresSwingModifier() || receiver.text in customModifiers
                if (!isModifier || function.isComposable()) return
                if (function.returnedExpressions().any { it.isSwingComposedCall(function) }) {
                    reporter.report(function.nameIdentifier ?: function, MODIFIER_COMPOSED_MESSAGE)
                }
            }
        }
    }

    private fun KtNamedFunction.returnedExpressions(): Sequence<KtExpression> =
        if (hasBlockBody()) {
            bodyBlockExpression
                ?.statements
                .orEmpty()
                .asSequence()
                .filterIsInstance<KtReturnExpression>()
                .mapNotNull { it.returnedExpression }
        } else {
            sequenceOf(bodyExpression).filterNotNull()
        }

    private fun KtExpression.isSwingComposedCall(factory: KtNamedFunction): Boolean {
        val expression = KtPsiUtil.safeDeparenthesize(this)
        val qualified = expression as? KtDotQualifiedExpression
        val call = (qualified?.selectorExpression ?: expression) as? KtCallExpression ?: return false
        val callee = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        return callee != null &&
            containingKtFile.resolvesImportedName(callee, SWING_COMPOSED_FQN) &&
            !call.hasVisibleNamesake(callee) &&
            qualified?.receiverExpression.isSwingModifierReceiver(factory)
    }

    private fun KtExpression?.isSwingModifierReceiver(factory: KtNamedFunction): Boolean =
        when (val receiver = this?.let(KtPsiUtil::safeDeparenthesize)) {
            null -> true
            is KtThisExpression -> receiver.getLabelName()?.let { it == factory.name } ?: true
            is KtNameReferenceExpression -> receiver.isLibraryCompanionValue(SWING_MODIFIER_FQN)
            else -> false
        }
}

private const val SWING_COMPOSED_FQN = "$SWING_MODIFIER_PACKAGE.composed"

private const val MODIFIER_COMPOSED_MESSAGE =
    "This modifier factory uses `composed`. Each call creates a new element, so a composable taking it cannot skip. " +
        "Consider a `SwingModifier.ComponentNode` for per-component state and behavior. " +
        "Keep `composed` when the modifier must call composables."
