// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.foundation

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.RuleFinding
import org.jetbrains.compose.swing.rules.core.node.mayBeNodeCall
import org.jetbrains.compose.swing.rules.core.node.nodeCallWithFactory
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectLiteralExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSuperExpression
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getPossiblyQualifiedCallExpression
import org.jetbrains.kotlin.psi.psiUtil.parents

/**
 * Reports a `SwingNode` or `MenuNode` whose `factory` builds a component of this project that draws itself in a
 * `paintComponent` override.
 *
 * The rule checks the `factory` lambda literal of each call to the top-level `SwingNode` or `MenuNode` of
 * `org.jetbrains.compose.swing.node`. The last expression of the lambda must be a constructor call or an object
 * literal, optionally followed by `.apply { }` or `.also { }`, of a class that has `javax.swing.JComponent` among
 * its supertypes. The finding sits at that constructor call or object literal.
 *
 * The class counts as drawing when the override of `JComponent.paintComponent(Graphics)` that runs for it, declared
 * in the class or in a superclass with source in the analyzed module, calls a member on a `java.awt.Graphics`
 * receiver that draws or changes how drawing happens (`draw...`, `fill...`, `clip...`, `clearRect`, `copyArea`,
 * `translate`, `scale`, `rotate`, `shear`, `transform`, and the setters of the color, the font, the paint, the
 * stroke, the composite, the background, the clip, the transform and the rendering hints, whether called or
 * assigned as a property) outside any lambda that is not inlined, since such a lambda may never run. An override
 * that does not call `super.paintComponent` hides the drawing of its superclasses. The receiver may be the
 * parameter, a value derived from it such as `create()`, or a cast of it to `Graphics2D`. A call without an
 * explicit receiver, as in `with(g) { }`, is not counted.
 *
 * Never reported:
 * - A class whose `paintComponent` calls nothing that draws, such as a probe that counts calls, reads the clip,
 *   throws or only calls `super`.
 * - A class that overrides the no-argument `updateUI` or `getUIClassID`. It installs its own look and feel
 *   delegate, which a composition cannot reproduce with `Canvas`.
 * - A class that has `org.jetbrains.compose.swing.foundation.graphics.Decoratable` among its supertypes, directly
 *   or through a supertype. Its paint override is how a component takes part in the decoration order, and `Canvas`
 *   cannot replace it.
 * - A class that overrides only `paint`, `paintBorder` or `paintChildren`, which wrap the painting of children or
 *   the border rather than draw content.
 * - A factory that returns an existing instance, or builds a class without source in the module.
 * - A class never built by a node factory, such as a `LayerUI`, a decorator or a cell renderer.
 *
 * The library's `Canvas` draws inside the component's border and in the order of the decoration modifiers.
 * Swing gives `paintComponent` the component's full bounds. The module is the boundary: a component that wraps a real
 * widget on purpose is reported too, which is why the rule is a suggestion.
 *
 * The rule resolves calls and types, so it runs only under the type-resolving tasks (`detektMain`,
 * `detektTest`, `detektTestFixtures`). A call or type that does not resolve is never reported.
 */
internal object PreferCanvasDrawing : ComposeSwingRule {
    override val id: String = "PreferCanvasDrawing"
    override val description: String =
        "A component shown through `SwingNode` should not draw itself where `Canvas` exists"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Info
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                if (!expression.mayBeNodeCall()) return
                val finding = runCatching { analyze(expression) { findingFor(expression) } }.getOrNull()
                if (finding != null) reporter.report(finding.entity, finding.message)
            }
        }

    private fun KaSession.findingFor(call: KtCallExpression): RuleFinding? {
        val last =
            nodeCallWithFactory(call)
                ?.second
                ?.bodyExpression
                ?.statements
                ?.lastOrNull()
        val built = last?.let { with(BuiltInstances) { builtInstance(it) } }
        val component = built?.let { classOf(it) }
        return if (built != null && component != null && drawsItself(component)) {
            RuleFinding(entity = built, message = paintOverrideMessage(component.name?.asString()))
        } else {
            null
        }
    }

    /** The class [built] instantiates: the anonymous class itself for an object literal. */
    private fun KaSession.classOf(built: KtExpression): KaClassSymbol? =
        (built as? KtObjectLiteralExpression)?.objectDeclaration?.symbol
            ?: (built.expressionType as? KaClassType)?.symbol as? KaClassSymbol

    /**
     * Whether [component] is a `JComponent` that paints with drawing calls, keeps no look of its own and is not a
     * `Decoratable`.
     */
    private fun KaSession.drawsItself(component: KaClassSymbol): Boolean {
        val superTypes = component.superTypes.flatMap { sequenceOf(it) + it.allSupertypes }
        val eligible =
            superTypes.any { it.isSubtypeOf(ClassId.fromString("javax/swing/JComponent")) } &&
                superTypes.none {
                    it.isSubtypeOf(ClassId.fromString("org/jetbrains/compose/swing/foundation/graphics/Decoratable"))
                }
        if (!eligible) return false
        val supertypes = superTypes.mapNotNull { (it as? KaClassType)?.symbol as? KaClassSymbol }.toList()
        val hasOwnLook =
            (sequenceOf(component) + supertypes)
                .filter { it.psi is KtClassOrObject }
                .flatMap { it.declaredMemberScope.callables }
                .filterIsInstance<KaNamedFunctionSymbol>()
                .any { it.name.asString() in setOf("updateUI", "getUIClassID") && it.valueParameters.isEmpty() }
        return !hasOwnLook && with(PaintOverrides) { paintsWithDrawing(component) }
    }
}

/** Reads the `paintComponent(Graphics)` that runs for a component class and whether it draws. */
private object PaintOverrides {
    private val PAINT_COMPONENT: Name = Name.identifier("paintComponent")

    /**
     * Whether the `paintComponent(Graphics)` that runs for [component] draws: the nearest declaration up the class
     * chain decides, and only a call to `super.paintComponent` goes on to the next one.
     */
    fun KaSession.paintsWithDrawing(component: KaClassSymbol): Boolean {
        val chain = generateSequence(component) { superclassOf(it) }.takeWhile { it.psi is KtClassOrObject }
        val paints =
            chain.mapNotNull { owner -> owner.declaredMemberScope.callables.firstNotNullOfOrNull { paintOverride(it) } }
        val deciding = paints.firstOrNull { draws(it) || !callsSuperPaint(it) }
        return deciding != null && draws(deciding)
    }

    private fun KaSession.paintOverride(symbol: KaCallableSymbol): KtNamedFunction? =
        (symbol as? KaNamedFunctionSymbol)
            ?.takeIf { function ->
                function.allOverriddenSymbols.any {
                    it.callableId == CallableId(ClassId.fromString("javax/swing/JComponent"), PAINT_COMPONENT)
                }
            }?.psi as? KtNamedFunction

    private fun superclassOf(symbol: KaClassSymbol?): KaClassSymbol? =
        symbol
            ?.superTypes
            ?.mapNotNull { (it as? KaClassType)?.symbol as? KaClassSymbol }
            ?.firstOrNull { it.classKind == KaClassKind.CLASS }

    private fun callsSuperPaint(function: KtNamedFunction): Boolean =
        function.collectDescendantsOfType<KtDotQualifiedExpression>().any {
            it.receiverExpression is KtSuperExpression &&
                (it.selectorExpression as? KtCallExpression)?.calleeExpression?.text == PAINT_COMPONENT.asString()
        }

    private fun KaSession.draws(function: KtNamedFunction): Boolean =
        function
            .collectDescendantsOfType<KtQualifiedExpression> { runsInPlace(it, function) }
            .any { drawsOnGraphics(it) } ||
            function
                .collectDescendantsOfType<KtBinaryExpression> { runsInPlace(it, function) }
                .any { setsGraphicsProperty(it) }

    /** Whether every lambda around [expression] inside [function] is inlined, so its body runs where it is written. */
    private fun KaSession.runsInPlace(
        expression: KtExpression,
        function: KtNamedFunction,
    ): Boolean =
        expression.parents
            .takeWhile { it != function }
            .filterIsInstance<KtLambdaExpression>()
            .all { with(DrawScopeSites) { isInlineArgument(it) } }

    private fun KaSession.drawsOnGraphics(expression: KtQualifiedExpression): Boolean {
        val name = (expression.selectorExpression as? KtCallExpression)?.calleeExpression?.text
        val drawingCalls =
            setOf(
                "clearRect",
                "copyArea",
                "translate",
                "scale",
                "rotate",
                "shear",
                "transform",
                "setColor",
                "setFont",
                "setPaint",
                "setStroke",
                "setComposite",
                "setBackground",
                "setClip",
                "setTransform",
                "setRenderingHint",
                "setRenderingHints",
            )
        return name != null &&
            (name in drawingCalls || listOf("draw", "fill", "clip").any { name.startsWith(it) }) &&
            isGraphics(expression.receiverExpression)
    }

    private fun KaSession.setsGraphicsProperty(assignment: KtBinaryExpression): Boolean {
        val target = KtPsiUtil.safeDeparenthesize(assignment.left ?: return false) as? KtQualifiedExpression
        val name = (target?.selectorExpression as? KtNameReferenceExpression)?.getReferencedName()
        return assignment.operationToken == KtTokens.EQ && name != null &&
            name in setOf("color", "font", "paint", "stroke", "composite", "background", "clip", "transform") &&
            isGraphics(target.receiverExpression)
    }

    private fun KaSession.isGraphics(expression: KtExpression): Boolean =
        expression.expressionType?.isSubtypeOf(ClassId.fromString("java/awt/Graphics")) == true
}

/** Finds the expression that builds the component a `factory` returns. */
private object BuiltInstances {
    /** The expression that builds the component [expression] returns, looking through `apply` and `also`. */
    fun KaSession.builtInstance(expression: KtExpression): KtExpression? {
        var current = KtPsiUtil.safeDeparenthesize(expression)
        while (current is KtDotQualifiedExpression && isScopeCall(current)) {
            current = KtPsiUtil.safeDeparenthesize(current.receiverExpression)
        }
        return when {
            current is KtObjectLiteralExpression -> current
            isConstructorCall(current) -> current.getPossiblyQualifiedCallExpression()
            else -> null
        }
    }

    private fun KaSession.isConstructorCall(expression: KtExpression): Boolean {
        val call = expression.getPossiblyQualifiedCallExpression() ?: return false
        return call.resolveToCall()?.successfulFunctionCallOrNull()?.symbol is KaConstructorSymbol
    }

    private fun KaSession.isScopeCall(expression: KtDotQualifiedExpression): Boolean {
        val call = expression.selectorExpression as? KtCallExpression ?: return false
        val id =
            call
                .resolveToCall()
                ?.successfulFunctionCallOrNull()
                ?.symbol
                ?.callableId
        return id in listOf("apply", "also").map { CallableId(FqName("kotlin"), Name.identifier(it)) }
    }
}

private fun paintOverrideMessage(className: String?): String =
    "This `factory` builds ${className?.let { "`$it`" } ?: "a component"} for custom drawing in `paintComponent`. " +
        "Swing gives the override the component's full bounds, while `Canvas` draws inside the border in modifier " +
        "order. Use `Canvas` for standalone drawing. To draw around content, use `drawBehind` or " +
        "`drawWithContent` on a `Decoratable` component."
