// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.foundation

import com.intellij.psi.PsiElement
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.KaCallableMemberCall
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a call of a Swing or AWT member that takes the component being drawn, or reads it as its receiver,
 * inside `DrawScope` code: a lambda or function whose receiver is `DrawScope` or a subtype, such as `Canvas`,
 * `drawBehind`, `drawWithContent` and `DrawModifierNode.draw`, and the inline lambdas nested in them. A lambda that
 * is not inline, a class, and a named function without such a receiver end the scope.
 *
 * Images use the drawn component as their observer. Icons, borders, UI delegates and text metrics use its
 * look and feel. A modifier node can supply its own `component`, including through a local `val` or an inline
 * scope function. A `BufferedImage` or `VolatileImage` needs no component observer.
 *
 * The rule runs with type resolution and skips unresolved calls.
 */
internal object ComponentBoundCallInDrawScope : ComposeSwingRule {
    override val id: String = "ComponentBoundCallInDrawScope"
    override val description: String =
        "Draw with the scope's helpers so image updates repaint the drawing surface and Swing uses its appearance"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Warning
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val COMPONENT: ClassId = ClassId.fromString("java/awt/Component")

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                val name = expression.calleeExpression?.text ?: return
                if (name !in ComponentBoundCallees.NAMES) return
                val missing =
                    runCatching { analyze(expression) { needsDrawnComponent(expression) } }.getOrDefault(false)
                if (missing) {
                    reporter.report(expression, MISSING_DRAWN_COMPONENT_MESSAGE)
                }
            }
        }

    private fun KaSession.needsDrawnComponent(expression: KtCallExpression): Boolean {
        val call = expression.resolveToCall()?.successfulFunctionCallOrNull()
        val callee = call?.let { ComponentBoundCallees.match(this, it) }
        if (call == null || callee == null) return false
        return with(DrawScopeSites) { isInDrawScope(expression) } &&
            !isNodeComponentTarget(expression, call, callee) &&
            !isOffscreenImage(expression, callee)
    }

    /** Whether the component the call is given is the node's own component. */
    private fun KaSession.isNodeComponentTarget(
        expression: KtCallExpression,
        call: KaFunctionCall<*>,
        callee: ComponentBoundCallees.ComponentBoundCallee,
    ): Boolean {
        val receiver = (expression.parent as? KtQualifiedExpression)?.receiverExpression
        val parameter = callee.parameter
        return when {
            parameter != null -> componentArgument(call, parameter)?.let { isNodeComponent(it) } == true
            receiver != null -> isNodeComponent(receiver)
            else -> isImplicitNodeComponent(expression)
        }
    }

    /** Whether the image the call reads or draws is a `BufferedImage` or a `VolatileImage`. */
    private fun KaSession.isOffscreenImage(
        expression: KtCallExpression,
        callee: ComponentBoundCallees.ComponentBoundCallee,
    ): Boolean {
        val receiver = (expression.parent as? KtQualifiedExpression)?.receiverExpression
        val image =
            when (callee.image) {
                ComponentBoundCallees.ImageAt.NONE -> {
                    null
                }

                ComponentBoundCallees.ImageAt.RECEIVER -> {
                    receiver
                }

                ComponentBoundCallees.ImageAt.FIRST_ARGUMENT -> {
                    expression.valueArguments.firstOrNull()?.getArgumentExpression()
                }
            }?.expressionType
        val offscreen =
            listOf(
                ClassId.fromString("java/awt/image/BufferedImage"),
                ClassId.fromString("java/awt/image/VolatileImage"),
            )
        return image != null && offscreen.any { image.isSubtypeOf(it) }
    }

    /** The argument of the first parameter whose type is [parameter], which is the one the component is passed in. */
    private fun KaSession.componentArgument(
        call: KaFunctionCall<*>,
        parameter: ClassId,
    ): KtExpression? {
        val target = call.symbol.valueParameters.firstOrNull { it.returnType.isSubtypeOf(parameter) } ?: return null
        return call.valueArgumentMapping.entries
            .firstOrNull { it.value.symbol == target }
            ?.key
    }

    /**
     * Whether [expression] reads `component` of the node being drawn, which a subclass inherits as its own member,
     * on the implicit or `this` receiver that is that node and not another one, or reads a local `val` that does,
     * one level deep.
     */
    private fun KaSession.isNodeComponent(expression: KtExpression): Boolean {
        if (readsNodeComponent(expression)) return true
        val alias = (expression as? KtNameReferenceExpression)?.mainReference?.resolve() as? KtProperty
        val initializer = alias?.takeIf { it.isLocal && !it.isVar }?.initializer
        return initializer != null && readsNodeComponent(initializer)
    }

    private fun KaSession.readsNodeComponent(expression: KtExpression): Boolean {
        val access = expression.resolveToCall()?.successfulVariableAccessCall() ?: return false
        val symbol = access.symbol
        val declared = listOf(symbol) + symbol.allOverriddenSymbols
        val node = expression.getStrictParentOfType<KtClassOrObject>()?.symbol
        val isNodeMember =
            declared.any {
                it.callableId ==
                    CallableId(
                        ClassId.fromString("org/jetbrains/compose/swing/modifier/SwingModifier.ComponentNode"),
                        Name.identifier("component"),
                    )
            }
        val member: KaCallableMemberCall<*, *> = access
        return isNodeMember &&
            when (val receiver = member.partiallyAppliedSymbol.dispatchReceiver) {
                is KaImplicitReceiverValue -> {
                    receiver.symbol == node
                }

                is KaExplicitReceiverValue -> {
                    ((receiver.expression as? KtThisExpression)?.expressionType as? KaClassType)?.symbol == node
                }

                else -> {
                    false
                }
            }
    }

    /** Whether an unqualified call has as implicit receiver the node's component, put there by an inline scope call. */
    private fun KaSession.isImplicitNodeComponent(expression: KtCallExpression): Boolean {
        val lambda =
            expression.parents
                .takeWhile { it !is KtNamedFunction && it !is KtClassOrObject }
                .filterIsInstance<KtFunctionLiteral>()
                .map { it.parent as? KtLambdaExpression }
                .firstOrNull {
                    (it?.expressionType as? KaFunctionType)?.receiverType?.isSubtypeOf(COMPONENT) == true
                }
        val host = lambda?.let { DrawScopeSites.hostCall(it) }
        val scoped =
            host?.let {
                (it.parent as? KtQualifiedExpression)?.receiverExpression
                    ?: it.valueArguments.firstOrNull()?.getArgumentExpression()
            }
        return scoped != null && isNodeComponent(scoped)
    }
}

/** Finds whether code sits in a draw pass: a `DrawScope` receiver, reached only through inline lambdas. */
internal object DrawScopeSites {
    private val DRAW_SCOPE: ClassId =
        ClassId.fromString("org/jetbrains/compose/swing/foundation/graphics/drawscope/DrawScope")

    /** Whether [element] sits in a function literal or function whose receiver is a draw scope. */
    fun KaSession.isInDrawScope(element: KtElement): Boolean =
        element.parents.firstNotNullOfOrNull { drawScopeVerdict(it) } ?: false

    /** Whether [parent] decides that its content is drawn (true) or not (false), or null when the search goes on. */
    private fun KaSession.drawScopeVerdict(parent: PsiElement): Boolean? =
        when {
            parent is KtFunctionLiteral -> {
                literalVerdict(parent)
            }

            parent is KtNamedFunction -> {
                (parent.symbol as? KaNamedFunctionSymbol)?.receiverType?.isSubtypeOf(DRAW_SCOPE) == true
            }

            parent is KtClassOrObject || parent is KtPropertyAccessor || parent.isMemberProperty() -> {
                false
            }

            else -> {
                null
            }
        }

    private fun KaSession.literalVerdict(literal: KtFunctionLiteral): Boolean? {
        val lambda = literal.parent as? KtLambdaExpression
        val receiver = (lambda?.expressionType as? KaFunctionType)?.receiverType
        return when {
            lambda == null -> false
            receiver?.isSubtypeOf(DRAW_SCOPE) == true -> true
            isInlineArgument(lambda) -> null
            else -> false
        }
    }

    private fun PsiElement.isMemberProperty(): Boolean = this is KtProperty && !isLocal

    fun hostCall(lambda: KtLambdaExpression): KtCallExpression? =
        lambda.parents
            .takeWhile { it !is KtDeclaration && it !is KtLambdaExpression }
            .filterIsInstance<KtCallExpression>()
            .firstOrNull()

    /** Whether [lambda] is passed to a parameter that is inlined, so it runs in the draw pass of its caller. */
    fun KaSession.isInlineArgument(lambda: KtLambdaExpression): Boolean {
        val host = hostCall(lambda)
        val resolved = host?.resolveToCall()?.successfulFunctionCallOrNull()
        val parameter = resolved?.valueArgumentMapping?.get(lambda)?.symbol
        return (resolved?.symbol as? KaNamedFunctionSymbol)?.isInline == true &&
            parameter?.let { !it.isNoinline && !it.isCrossinline } == true
    }
}

/** The members whose behavior depends on the component they are given or called on. */
private object ComponentBoundCallees {
    /** Where the image of the call is, for the rows that take one. */
    enum class ImageAt { NONE, RECEIVER, FIRST_ARGUMENT }

    /**
     * A row: [names] on any of [classes] is a callee when it has a parameter of type [parameter], or, with a null
     * [parameter], when the component is its receiver.
     */
    class ComponentBoundCallee(
        classes: List<String>,
        names: List<String>,
        val parameter: ClassId?,
        val image: ImageAt = ImageAt.NONE,
    ) {
        val classIds: Set<ClassId> = classes.mapTo(mutableSetOf()) { ClassId.fromString(it) }
        val names: Set<String> = names.toSet()
    }

    private val OBSERVER = ClassId.fromString("java/awt/image/ImageObserver")
    private val COMPONENT = ClassId.fromString("java/awt/Component")
    private val J_COMPONENT = ClassId.fromString("javax/swing/JComponent")

    private val ROWS: List<ComponentBoundCallee> =
        listOf(
            ComponentBoundCallee(
                listOf("java/awt/Graphics", "java/awt/Graphics2D"),
                listOf("drawImage"),
                OBSERVER,
                ImageAt.FIRST_ARGUMENT,
            ),
            ComponentBoundCallee(
                listOf("java/awt/Image"),
                listOf("getWidth", "getHeight", "getProperty"),
                OBSERVER,
                ImageAt.RECEIVER,
            ),
            ComponentBoundCallee(listOf("javax/swing/Icon"), listOf("paintIcon"), COMPONENT),
            ComponentBoundCallee(
                listOf("javax/swing/border/Border", "javax/swing/border/AbstractBorder"),
                listOf("paintBorder", "getBorderInsets"),
                COMPONENT,
            ),
            ComponentBoundCallee(
                listOf("javax/swing/plaf/ComponentUI"),
                listOf(
                    "paint",
                    "update",
                    "getPreferredSize",
                    "getMinimumSize",
                    "getMaximumSize",
                    "getBaseline",
                    "contains",
                ),
                J_COMPONENT,
            ),
            ComponentBoundCallee(listOf("java/awt/Component"), listOf("getFontMetrics"), null),
            ComponentBoundCallee(listOf("javax/swing/SwingUtilities"), listOf("layoutCompoundLabel"), J_COMPONENT),
            ComponentBoundCallee(
                listOf("javax/swing/plaf/basic/BasicGraphicsUtils"),
                listOf("drawString", "drawStringUnderlineCharAt"),
                J_COMPONENT,
            ),
        )

    val NAMES: Set<String> = ROWS.flatMapTo(mutableSetOf()) { it.names }

    /** The row [call] is a member of, or an override of a member of, or null. */
    fun match(
        session: KaSession,
        call: KaFunctionCall<*>,
    ): ComponentBoundCallee? =
        with(session) {
            val symbol = call.symbol
            val declared = (listOf(symbol) + symbol.allOverriddenSymbols).mapNotNull { it.callableId }
            ROWS.firstOrNull { row ->
                declared.any { it.classId in row.classIds && it.callableName.asString() in row.names } &&
                    (row.parameter == null || symbol.valueParameters.any { it.returnType.isSubtypeOf(row.parameter) })
            }
        }
}

private const val MISSING_DRAWN_COMPONENT_MESSAGE =
    "Use the draw scope's `drawImage`, `drawIcon` or `drawText` where applicable. Image updates must repaint " +
        "the surface displaying the image. Swing icons, borders and UI delegates can also use that surface's " +
        "appearance. When calling Swing directly from a draw modifier node, pass its `component` or use it " +
        "as the receiver."
