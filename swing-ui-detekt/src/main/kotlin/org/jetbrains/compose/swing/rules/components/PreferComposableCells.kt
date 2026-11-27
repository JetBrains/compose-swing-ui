// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.components

import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.compose.swing.rules.core.hasComposableAnnotation
import org.jetbrains.compose.swing.rules.psi.isJdkMember
import org.jetbrains.compose.swing.rules.runtime.composeRuntimeResolves
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.successfulVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtObjectLiteralExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSuperTypeListEntry
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Suggests composable cell content for a Swing cell renderer, in a module where
 * `androidx.compose.runtime.Composable` resolves.
 *
 * Each shape below is reported:
 * - A class, interface, object or object literal whose direct supertypes include `javax.swing.ListCellRenderer`,
 *   `javax.swing.table.TableCellRenderer`, `javax.swing.tree.TreeCellRenderer`, `javax.swing.DefaultListCellRenderer`,
 *   `javax.swing.table.DefaultTableCellRenderer` or `javax.swing.tree.DefaultTreeCellRenderer`. The finding sits
 *   at the name, or at the `object` keyword of an object literal. A type alias of one of these renderers also counts.
 * - An install of a renderer: `setCellRenderer` of `JList`, `JTree` or `TableColumn`, `setRenderer` of
 *   `JComboBox` and `setDefaultRenderer` of `JTable`, called or written as the `cellRenderer` or `renderer`
 *   property. The member must be the JDK's own, and a subclass receiver counts. The finding sits at the call or
 *   the assignment.
 *
 * A list, combo box, table or tree can draw a cell from composable content. The widget passes its selection
 * and focus state to the cell scope. An existing list or combo box renderer can be passed to `listItemRenderer`.
 *
 * Never reported:
 * - A class whose direct supertype is another class, such as a subclass of a renderer. Only the contract and the
 *   JDK default implementations count.
 * - An object literal that is an argument of a call to the library's `listItemRenderer` modifier, resolved by
 *   symbol, the documented route for a renderer the caller already has.
 * - A lambda converted to a renderer, which is not a supertype entry.
 * - A class that hosts a composition: a constructor parameter of a class is a `CompositionContext` or a
 *   `@Composable` function type, also as a type argument such as `State<@Composable () -> Unit>`. It is the
 *   composable cell the message asks for, wrapped in the renderer contract Swing needs. An install whose value
 *   is such a class or a subtype of one is not reported either.
 * - An assignment or install that forwards the `write` lambda's value parameter in
 *   `ComponentPropertyDescriptor(...)` or its `accessor(...)`, including inside an inline scope such as `run`.
 *   Renderer modifiers such as `listItemRenderer` use this pattern. A renderer built in the lambda is reported.
 * - An install of `null`, a read of a renderer and a call into one.
 * - A supertype or member that does not resolve.
 *
 * A renderer written only to get hover or a clickable cell is reported too and has no alternative until cells
 * report hover and receive input.
 */
internal object PreferComposableCells : ComposeSwingRule {
    override val id: String = "PreferComposableCells"
    override val description: String = "A cell should be composable content, not a Swing cell renderer"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Info
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val INSTALLERS: Map<String, List<ClassId>> =
        mapOf(
            "setCellRenderer" to
                listOf("javax/swing/JList", "javax/swing/JTree", "javax/swing/table/TableColumn"),
            "setRenderer" to listOf("javax/swing/JComboBox"),
            "setDefaultRenderer" to listOf("javax/swing/JTable"),
        ).mapValues { (_, ids) -> ids.map { ClassId.fromString(it) } }

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitClassOrObject(classOrObject: KtClassOrObject) {
                if (!classOrObject.isUncomposedRenderer()) return
                val at =
                    classOrObject.nameIdentifier
                        ?: (classOrObject as? KtObjectDeclaration)?.getObjectKeyword()
                        ?: classOrObject
                reporter.report(at, CELL_RENDERER_MESSAGE)
            }

            private fun KtClassOrObject.isUncomposedRenderer(): Boolean {
                val renderer = superTypeListEntries.any { it.resolvesToRenderer() } && !isItemRendererArgument()
                return renderer && composeRuntimeResolves() &&
                    !analyze(this) { CompositionHosts.declaredBy(this, this@isUncomposedRenderer) }
            }

            override fun visitCallExpression(expression: KtCallExpression) {
                if (expression.calleeExpression?.text !in INSTALLERS) return
                if (expression.composeRuntimeResolves() && analyze(expression) { installsRenderer(expression) }) {
                    reporter.report(expression, CELL_RENDERER_MESSAGE)
                }
            }

            override fun visitBinaryExpression(expression: KtBinaryExpression) {
                val target = expression.rendererAssignmentTarget() ?: return
                if (expression.composeRuntimeResolves() &&
                    analyze(expression) { assignsRenderer(expression, target) }
                ) {
                    reporter.report(expression, CELL_RENDERER_MESSAGE)
                }
            }
        }

    private fun KtSuperTypeListEntry.resolvesToRenderer(): Boolean {
        val reference = typeReference ?: return false
        val rendererClassIds =
            listOf(
                "javax/swing/ListCellRenderer",
                "javax/swing/table/TableCellRenderer",
                "javax/swing/tree/TreeCellRenderer",
                "javax/swing/DefaultListCellRenderer",
                "javax/swing/table/DefaultTableCellRenderer",
                "javax/swing/tree/DefaultTreeCellRenderer",
            ).map { ClassId.fromString(it) }
        return runCatching {
            analyze(reference) {
                val type = reference.type.fullyExpandedType as? KaClassType
                type != null && type.classId in rendererClassIds
            }
        }.getOrDefault(false)
    }

    private fun KtClassOrObject.isItemRendererArgument(): Boolean {
        val argument = (parent as? KtObjectLiteralExpression)?.parent as? KtValueArgument
        val call = argument?.getStrictParentOfType<KtCallExpression>() ?: return false
        val itemRenderer =
            CallableId(FqName("org.jetbrains.compose.swing.components.selection"), Name.identifier("listItemRenderer"))
        return runCatching {
            analyze(call) {
                call
                    .resolveToCall()
                    ?.successfulFunctionCallOrNull()
                    ?.symbol
                    ?.callableId == itemRenderer
            }
        }.getOrDefault(false)
    }

    private fun KtBinaryExpression.rendererAssignmentTarget(): KtExpression? {
        val target = left?.let { KtPsiUtil.safeDeparenthesize(it) }
        val name = (target as? KtQualifiedExpression)?.selectorExpression ?: target
        val properties = setOf("cellRenderer", "renderer")
        val assignsRenderer = (name as? KtNameReferenceExpression)?.getReferencedName() in properties
        val value = right?.let { KtPsiUtil.safeDeparenthesize(it) }
        val clears = value is KtConstantExpression && value.text == "null"
        return target.takeIf { operationToken == KtTokens.EQ && assignsRenderer && !clears }
    }

    private fun KaSession.installsRenderer(call: KtCallExpression): Boolean {
        val symbol = call.resolveToCall()?.successfulFunctionCallOrNull()?.symbol
        val value =
            call.valueArguments
                .lastOrNull()
                ?.getArgumentExpression()
                ?.let { KtPsiUtil.safeDeparenthesize(it) }
        val clears = value is KtConstantExpression && value.text == "null"
        return !clears && isInstaller(symbol) && !isHandedOn(call, value)
    }

    private fun KaSession.assignsRenderer(
        assignment: KtBinaryExpression,
        target: KtElement,
    ): Boolean {
        val property = target.resolveToCall()?.successfulVariableAccessCall()?.symbol as? KaSyntheticJavaPropertySymbol
        return isInstaller(property?.javaSetterSymbol) &&
            !isHandedOn(assignment, assignment.right?.let { KtPsiUtil.safeDeparenthesize(it) })
    }

    private fun KaSession.isHandedOn(
        install: KtExpression,
        value: KtExpression?,
    ): Boolean = CompositionHosts.isInstanceOfHost(this, value) || DescriptorWrites.writesThrough(this, install, value)

    private fun KaSession.isInstaller(symbol: KaCallableSymbol?): Boolean {
        val id = symbol?.callableId
        val owners = id?.let { INSTALLERS[it.callableName.asString()] }
        val declaring = id?.classId?.let { findClass(it) }?.defaultType
        return declaring != null && owners?.any { declaring.isSubtypeOf(it) } == true && isJdkMember(symbol)
    }
}

/** The classes that host a composition: the composable cell, behind the renderer contract Swing needs. */
private object CompositionHosts {
    fun declaredBy(
        session: KaSession,
        classOrObject: KtClassOrObject,
    ): Boolean =
        runCatching {
            with(session) { (classOrObject.symbol as? KaClassSymbol)?.let { hosts(it) } == true }
        }.getOrDefault(false)

    fun isInstanceOfHost(
        session: KaSession,
        value: KtExpression?,
    ): Boolean =
        runCatching {
            with(session) {
                val type = value?.expressionType?.fullyExpandedType
                type != null &&
                    (sequenceOf(type) + type.allSupertypes).any { candidate ->
                        val symbol = (candidate as? KaClassType)?.symbol
                        symbol is KaClassSymbol && hosts(symbol)
                    }
            }
        }.getOrDefault(false)

    private fun KaSession.hosts(symbol: KaClassSymbol): Boolean =
        symbol.declaredMemberScope.constructors.any { constructor ->
            constructor.valueParameters.any { takesComposition(it.returnType) }
        }

    private fun KaSession.takesComposition(type: KaType): Boolean {
        val expanded = type.fullyExpandedType as? KaClassType ?: return false
        return expanded.isSubtypeOf(ClassId.fromString("androidx/compose/runtime/CompositionContext")) ||
            (expanded is KaFunctionType && expanded.hasComposableAnnotation()) ||
            expanded.typeArguments.any { argument -> argument.type?.let { takesComposition(it) } == true }
    }
}

/** The `write` lambdas of the library's property descriptor, which hand on the renderer a modifier declared. */
private object DescriptorWrites {
    fun writesThrough(
        session: KaSession,
        element: KtExpression,
        value: KtExpression?,
    ): Boolean = runCatching { with(session) { isInWriteLambda(element, value) } }.getOrDefault(false)

    private fun KaSession.isInWriteLambda(
        element: KtExpression,
        value: KtExpression?,
    ): Boolean {
        var lambda = element.getStrictParentOfType<KtLambdaExpression>()
        while (lambda != null && !isWriteLambda(lambda)) lambda = lambda.getStrictParentOfType()
        val installed = lambda?.valueParameters?.takeIf { it.size == 2 }?.last()
        val reference = value as? KtNameReferenceExpression
        return installed != null &&
            reference != null &&
            reference.resolveToCall()?.successfulVariableAccessCall()?.symbol == installed.symbol
    }

    private fun KaSession.isWriteLambda(lambda: KtLambdaExpression): Boolean {
        val call =
            (lambda.parent as? KtValueArgument)
                ?.getStrictParentOfType<KtCallExpression>()
                ?.resolveToCall()
                ?.successfulFunctionCallOrNull()
        val id = call?.symbol?.callableId
        val descriptorCompanion =
            ClassId.fromString("org/jetbrains/compose/swing/modifier/ComponentPropertyDescriptor.Companion")
        return call != null &&
            id != null &&
            id.classId == descriptorCompanion &&
            id.callableName.asString() in setOf("invoke", "accessor") &&
            call.valueArgumentMapping[lambda]?.name?.asString() == "write"
    }
}

private const val CELL_RENDERER_MESSAGE =
    "This code declares or installs a Swing cell renderer. A composable cell can read selection and " +
        "focus from its cell scope. Declare the display content on the widget's item, column or node. " +
        "To keep an existing list or combo box renderer, pass it through `SwingModifier.listItemRenderer`."
