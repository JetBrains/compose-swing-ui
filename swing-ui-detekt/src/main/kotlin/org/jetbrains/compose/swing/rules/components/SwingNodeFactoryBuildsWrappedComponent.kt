// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.components

import com.intellij.psi.PsiFile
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
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.getPossiblyQualifiedCallExpression

/**
 * Reports a `SwingNode` or `MenuNode` whose `factory` builds a JDK component that the library already has a
 * composable for.
 *
 * The rule checks the `factory` lambda literal of each call to the top-level `SwingNode` or `MenuNode` of
 * `org.jetbrains.compose.swing.node`. The last expression of the lambda must be a constructor call, optionally
 * followed by `.apply { }` or `.also { }`, of exactly one of the classes in the rule's table. The finding sits at
 * the constructor call and names the composable. The table lists `JLabel`, `JButton`, `JCheckBox`,
 * `JRadioButton`, `JToggleButton`, `JTextField`, `JPasswordField`, `JTextArea`, `JFormattedTextField`,
 * `JEditorPane`, `JTextPane`, `JComboBox`, `JSlider`, `JSpinner`, `JProgressBar`, `JSeparator`, `JTabbedPane`,
 * `JScrollPane`, `JSplitPane`, `JList`, `JTable`, `JTree`, `JPanel`, `JLayer`, `JToolBar`, `JDesktopPane`
 * and `JLayeredPane` for a `SwingNode`, each with its composable in `org.jetbrains.compose.swing.components`. A
 * `MenuNode` is checked against a separate table, `JMenu`, `JMenuItem`, `JCheckBoxMenuItem`,
 * `JRadioButtonMenuItem` and `JPopupMenu.Separator`, because only those composables run in a menu composition,
 * and a menu class under a `SwingNode` is not reported.
 *
 * A class declared in the module's own source is reported when it extends a table class whose composable takes a
 * factory, however many project classes lie between them. The nearest superclass outside the module's source
 * decides: it must be a class of the table, so a subclass of a library class such as `JBLabel` is not reported.
 * The finding sits at the constructor call, names both classes and the composable. `ScrollPane`, `ListBox`,
 * `Table` and `Tree` take a `factory` for such a subclass.
 *
 * The library does not wrap every JDK component. `JColorChooser` and `JScrollBar`, for one, have no composable,
 * and `SwingNode { JColorChooser() }` is the intended way to show them, so the rule reports only the table.
 *
 * Never reported:
 * - A subclass of a class from a library or the JDK that is not in the table, such as `JBLabel`, or an anonymous
 *   object that extends a JDK class.
 * - A JDK component that is not in the table.
 * - A factory that does not end in a constructor call, such as one that returns a remembered or shared instance.
 * - A node in the file that declares the composable, which is the library implementing it: the advice would call
 *   the composable from its own implementation. The rule skips a class whose composable is declared in the file
 *   of the call. Another file of the same module is reported.
 * - A class whose composable does not resolve, since the message would name code the module cannot call.
 *
 * The rule resolves calls and symbols, so it runs only under the type-resolving tasks (`detektMain`,
 * `detektTest`, `detektTestFixtures`). A call that does not resolve is never reported.
 */
internal object SwingNodeFactoryBuildsWrappedComponent : ComposeSwingRule {
    override val id: String = "SwingNodeFactoryBuildsWrappedComponent"
    override val description: String =
        "A `SwingNode` factory should use the library's composable instead of building a JDK component"
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Info
    override val activeByDefault: Boolean = true
    override val requiresAnalysisApi: Boolean = true

    private val STDLIB: FqName = FqName("kotlin")

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid =
        object : KtVisitorVoid() {
            override fun visitCallExpression(expression: KtCallExpression) {
                if (!expression.mayBeNodeCall()) return
                analyze(expression) { findingFor(expression) }?.let { reporter.report(it.entity, it.message) }
            }
        }

    private fun KaSession.findingFor(call: KtCallExpression): RuleFinding? {
        val nodeCall = nodeCallWithFactory(call)
        val factoryName =
            nodeCall
                ?.first
                ?.symbol
                ?.callableId
                ?.callableName
        val table =
            if (factoryName == Name.identifier("MenuNode")) {
                // Menu classes run only inside a MenuNode.
                mapOf(
                    wrapped("JMenu", "menu", "Menu"),
                    wrapped("JMenuItem", "menu", "MenuItem"),
                    wrapped("JCheckBoxMenuItem", "menu", "CheckBoxMenuItem"),
                    wrapped("JRadioButtonMenuItem", "menu", "RadioButtonMenuItem"),
                    wrapped("JPopupMenu.Separator", "menu", "MenuSeparator"),
                )
            } else {
                WRAPPED
            }
        val last =
            nodeCall
                ?.second
                ?.bodyExpression
                ?.statements
                ?.lastOrNull()
        val constructor = last?.let { builtInstance(it) }
        val built = constructor?.let { constructedClass(it) }
        return if (constructor != null && built != null) {
            wrappedFinding(constructor, built, table, call.containingFile)
        } else {
            null
        }
    }

    private fun KaSession.wrappedFinding(
        constructor: KtCallExpression,
        built: KaClassSymbol,
        table: Map<ClassId, CallableId>,
        file: PsiFile,
    ): RuleFinding? {
        val wrapped = wrappedBase(built)
        val composable =
            wrapped?.let(table::get)?.takeIf {
                (built.classId == wrapped || it.callableName.asString() in TAKES_FACTORY) && isCallableFrom(it, file)
            }
        return if (wrapped != null && composable != null) {
            RuleFinding(entity = constructor, message = wrappedComponentMessage(built, wrapped, composable))
        } else {
            null
        }
    }

    private fun KaSession.constructedClass(call: KtCallExpression): KaClassSymbol? {
        val symbol =
            call
                .resolveToCall()
                ?.successfulFunctionCallOrNull()
                ?.symbol
        return (symbol as? KaConstructorSymbol)?.containingDeclaration as? KaClassSymbol
    }

    /** [built], or when it is declared in source, its nearest superclass that is not. */
    private fun wrappedBase(built: KaClassSymbol): ClassId? =
        generateSequence(built) { current ->
            current.superTypes
                .mapNotNull { (it as? KaClassType)?.symbol as? KaClassSymbol }
                .firstOrNull { it.classKind == KaClassKind.CLASS }
        }.firstOrNull { it.origin != KaSymbolOrigin.SOURCE }?.classId

    /** Whether [composable] resolves here and none of its declarations is in [file]. */
    private fun KaSession.isCallableFrom(
        composable: CallableId,
        file: PsiFile,
    ): Boolean {
        val declarations = findTopLevelCallables(composable.packageName, composable.callableName).toList()
        return declarations.isNotEmpty() && declarations.none { it.psi?.containingFile == file }
    }

    /** The call that builds the instance [expression] returns, looking through `apply` and `also`. */
    private fun KaSession.builtInstance(expression: KtExpression): KtCallExpression? {
        var current = KtPsiUtil.safeDeparenthesize(expression)
        while (current is KtDotQualifiedExpression && isScopeCall(current)) {
            current = KtPsiUtil.safeDeparenthesize(current.receiverExpression)
        }
        return current.getPossiblyQualifiedCallExpression()
    }

    private fun KaSession.isScopeCall(expression: KtDotQualifiedExpression): Boolean {
        val call = expression.selectorExpression as? KtCallExpression ?: return false
        val id =
            call
                .resolveToCall()
                ?.successfulFunctionCallOrNull()
                ?.symbol
                ?.callableId
        return id == CallableId(STDLIB, Name.identifier("apply")) || id == CallableId(STDLIB, Name.identifier("also"))
    }
}

private val COMPONENTS_PACKAGE: FqName = FqName("org.jetbrains.compose.swing.components")

private fun wrapped(
    swingClass: String,
    subPackage: String,
    name: String,
): Pair<ClassId, CallableId> {
    val packageName =
        if (subPackage.isEmpty()) COMPONENTS_PACKAGE else COMPONENTS_PACKAGE.child(Name.identifier(subPackage))
    return ClassId(FqName("javax.swing"), FqName(swingClass), false) to CallableId(packageName, Name.identifier(name))
}

/** The JDK classes the library wraps, each with its composable. */
private val WRAPPED: Map<ClassId, CallableId> =
    mapOf(
        wrapped("JLabel", "", "Label"),
        wrapped("JButton", "button", "Button"),
        wrapped("JCheckBox", "button", "CheckBox"),
        wrapped("JRadioButton", "button", "RadioButton"),
        wrapped("JToggleButton", "button", "ToggleButton"),
        wrapped("JTextField", "text", "TextField"),
        wrapped("JPasswordField", "text", "PasswordField"),
        wrapped("JTextArea", "text", "TextArea"),
        wrapped("JFormattedTextField", "text", "FormattedTextField"),
        wrapped("JEditorPane", "text", "EditorPane"),
        wrapped("JTextPane", "text", "TextPane"),
        wrapped("JComboBox", "", "ComboBox"),
        wrapped("JSlider", "", "Slider"),
        wrapped("JSpinner", "", "Spinner"),
        wrapped("JProgressBar", "", "ProgressBar"),
        wrapped("JSeparator", "", "Separator"),
        wrapped("JLayer", "", "Layer"),
        wrapped("JTabbedPane", "layout", "TabbedPane"),
        wrapped("JScrollPane", "layout", "ScrollPane"),
        wrapped("JSplitPane", "layout", "SplitPane"),
        wrapped("JPanel", "layout", "Panel"),
        wrapped("JToolBar", "layout", "ToolBar"),
        wrapped("JDesktopPane", "desktop", "DesktopPane"),
        wrapped("JLayeredPane", "desktop", "LayeredPane"),
        wrapped("JList", "selection", "ListBox"),
        wrapped("JTable", "selection", "Table"),
        wrapped("JTree", "selection", "Tree"),
    )

/** The composables that take a `factory` building the subclass, so that the subclass is kept. */
private val TAKES_FACTORY: Set<String> = setOf("ScrollPane", "ListBox", "Table", "Tree")

private fun wrappedComponentMessage(
    built: KaClassSymbol,
    wrapped: ClassId,
    composable: CallableId,
): String {
    val builtName = built.classId?.relativeClassName ?: built.name
    val subject =
        if (built.classId == wrapped) {
            "a `${wrapped.relativeClassName}`"
        } else {
            "a `$builtName`, a subclass of `${wrapped.relativeClassName}`"
        }
    val instead =
        if (built.classId != wrapped && composable.callableName.asString() in TAKES_FACTORY) {
            "Use `${composable.callableName}` from `${composable.packageName}` and pass the subclass as its `factory`."
        } else {
            "Use `${composable.callableName}` from `${composable.packageName}`."
        }
    return "This `factory` builds $subject, which the library already provides as a composable. " +
        "A node built here lacks the composable's style kind. $instead"
}
