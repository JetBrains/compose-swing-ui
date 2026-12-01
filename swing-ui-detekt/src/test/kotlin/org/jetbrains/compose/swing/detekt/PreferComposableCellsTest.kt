// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.runtime.ComposeFqNames
import org.jetbrains.kotlin.name.FqName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PreferComposableCellsTest {
    @ParameterizedTest(name = "reports {0}")
    @MethodSource("reported")
    fun `reports a cell renderer declaration or install`(
        label: String,
        code: String,
        positions: List<String>,
    ) {
        assertEquals(positions, positionsIn(code), label)
    }

    @ParameterizedTest(name = "passes {0}")
    @MethodSource("passed")
    fun `does not report code that declares or installs no cell renderer`(
        label: String,
        code: String,
    ) {
        assertEquals(emptyList(), positionsIn(code), label)
    }

    @Test
    fun `does not report in a module without the Compose runtime`() {
        val previous = ComposeFqNames.runtime
        try {
            ComposeFqNames.runtime = FqName("com.example.compose.missing")

            assertEquals(emptyList(), positionsIn(declare("abstract class Names : DefaultListCellRenderer()")))
            assertEquals(
                emptyList(),
                positionsIn(declare(INSTALL_LIST)),
            )
        } finally {
            ComposeFqNames.runtime = previous
        }
    }

    @Test
    fun `says what to do instead`() {
        val finding = lint(declare("abstract class Names : DefaultListCellRenderer()")).single()

        assertEquals(
            "This code declares or installs a Swing cell renderer. A composable cell can read selection and " +
                "focus from its cell scope. Declare the display content on the widget's item, column or node. " +
                "To keep an existing list or combo box renderer, pass it through `SwingModifier.listItemRenderer`.",
            finding.message,
        )
    }

    private fun positionsIn(code: String) =
        lint(code).map { positionOf(code, it.entity.location.text.start, it.entity.location.text.end) }

    private fun lint(code: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("PreferComposableCells"))
            .lintWithContext(
                environment,
                code,
                """
package other

interface ListCellRenderer<E>
""",
            )

    companion object {
        private val environment = createEnvironment()

        private const val DESCRIPTOR = "org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor"

        private const val INSTALL_LIST =
            "fun install(list: JList<String>, r: ListCellRenderer<String>) { list.cellRenderer = r }"

        private fun declare(declaration: String): String =
            """
package sample

import androidx.compose.runtime.Composable
import javax.swing.DefaultListCellRenderer
import javax.swing.JComboBox
import javax.swing.JList
import javax.swing.JTable
import javax.swing.JTree
import javax.swing.ListCellRenderer
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.TableCellRenderer
import javax.swing.table.TableColumn
import javax.swing.tree.DefaultTreeCellRenderer
import javax.swing.tree.TreeCellRenderer
import javax.swing.ListCellRenderer as ItemRenderer
import org.jetbrains.compose.swing.components.selection.listItemRenderer as rendererModifier
import org.jetbrains.compose.swing.components.selection.listItemRenderer
import org.jetbrains.compose.swing.modifier.SwingModifier

class MyList : JList<String>()

$declaration
"""

        private fun case(
            label: String,
            declaration: String,
            vararg positions: String,
        ): Arguments = Arguments.of(label, declare(declaration), positions.toList())

        private fun clean(
            label: String,
            declaration: String,
        ): Arguments = Arguments.of(label, declare(declaration))

        @JvmStatic
        fun reported(): List<Arguments> =
            buildList {
                addAll(reportedDeclarations())
                addAll(reportedInstalls())
                addAll(reportedInstallSites())
            }

        private fun reportedDeclarations(): List<Arguments> =
            listOf(
                case("a list renderer", "abstract class Names : ListCellRenderer<String>", "Names"),
                case(
                    "an object literal handed to an unrelated listItemRenderer",
                    "fun Any.listItemRenderer(renderer: ListCellRenderer<*>) {}\n" +
                        "fun use(owner: Any) { owner.listItemRenderer(object : DefaultListCellRenderer() {}) }",
                    "object",
                ),
                case(
                    "a write lambda that ignores its value",
                    """
                    val renderer = $DESCRIPTOR<JList<String>, ListCellRenderer<in String>?>(
                        "r",
                        read = { it.cellRenderer },
                        write = { list, _ -> list.cellRenderer = DefaultListCellRenderer() },
                    )
                    """.trimIndent(),
                    "list.cellRenderer = DefaultListCellRenderer()",
                ),
                case("a default list renderer", "class Names : DefaultListCellRenderer()", "Names"),
                case("a table renderer", "abstract class Cells : TableCellRenderer", "Cells"),
                case("a default table renderer", "class Cells : DefaultTableCellRenderer()", "Cells"),
                case("a tree renderer", "abstract class Nodes : TreeCellRenderer", "Nodes"),
                case("a default tree renderer", "class Nodes : DefaultTreeCellRenderer()", "Nodes"),
                case("an interface", "interface Names : ListCellRenderer<String>", "Names"),
                case("an object", "object Names : DefaultListCellRenderer()", "Names"),
                case("an object literal", "val names = object : DefaultListCellRenderer() {}", "object"),
                case(
                    "a renderer among other supertypes",
                    "abstract class Names : Runnable, ListCellRenderer<String>",
                    "Names",
                ),
                case("an imported alias", "abstract class Names : ItemRenderer<String>", "Names"),
            )

        private fun reportedInstalls(): List<Arguments> =
            listOf(
                case(
                    "a type alias of the renderer",
                    "typealias Rows = javax.swing.ListCellRenderer<String>\nabstract class Names : Rows",
                    "Names",
                ),
                case(
                    "an object literal that is not a listItemRenderer argument",
                    "val names = listOf(object : DefaultListCellRenderer() {})",
                    "object",
                ),
                case(
                    "a list renderer property",
                    INSTALL_LIST,
                    "list.cellRenderer = r",
                ),
                case(
                    "a subclass of a renderer class only at its base",
                    "open class Base : DefaultListCellRenderer()\nclass Names : Base()",
                    "Base #1",
                ),
                case(
                    "a list setter call",
                    "fun install(list: JList<String>, r: ListCellRenderer<String>) { list.setCellRenderer(r) }",
                    "setCellRenderer(r)",
                ),
                case(
                    "a property assigned in apply",
                    "fun build(r: ListCellRenderer<String>) = JList<String>().apply { cellRenderer = r }",
                    "cellRenderer = r",
                ),
                case(
                    "a combo box renderer",
                    "fun install(combo: JComboBox<String>, r: ListCellRenderer<String>) { combo.renderer = r }",
                    "combo.renderer = r",
                ),
                case(
                    "a tree renderer property",
                    "fun install(tree: JTree, r: TreeCellRenderer) { tree.cellRenderer = r }",
                    "tree.cellRenderer = r",
                ),
                case(
                    "a table default renderer",
                    "fun install(table: JTable, r: TableCellRenderer) " +
                        "{ table.setDefaultRenderer(String::class.java, r) }",
                    "setDefaultRenderer(String::class.java, r)",
                ),
                case(
                    "a column renderer",
                    "fun install(column: TableColumn, r: TableCellRenderer) { column.cellRenderer = r }",
                    "column.cellRenderer = r",
                ),
                case(
                    "a subclass receiver",
                    "fun install(list: MyList, r: ListCellRenderer<String>) { list.cellRenderer = r }",
                    "list.cellRenderer = r",
                ),
            )

        private fun reportedInstallSites(): List<Arguments> =
            listOf(
                case(
                    "a hand-written table renderer and its install",
                    "class HandCells : DefaultTableCellRenderer()\n" +
                        "fun install(column: TableColumn) { column.cellRenderer = HandCells() }",
                    "HandCells #1",
                    "column.cellRenderer = HandCells()",
                ),
                case(
                    "an install in a lambda that is not a descriptor write",
                    "fun install(list: JList<String>, r: ListCellRenderer<String>) { run { list.cellRenderer = r } }",
                    "list.cellRenderer = r",
                ),
                case(
                    "an install in a write lambda of a look-alike builder",
                    "fun accessor(write: (JList<String>, ListCellRenderer<String>) -> Unit) {}\n" +
                        "val look = accessor(write = { list, r -> list.cellRenderer = r })",
                    "list.cellRenderer = r",
                ),
            )

        @JvmStatic
        fun passed(): List<Arguments> = passedNonRenderers() + passedHandedOnRenderers()

        private fun passedNonRenderers(): List<Arguments> =
            listOf(
                clean("a class with no supertype", "class Names"),
                clean("a class with another supertype", "abstract class Names : Runnable"),
                clean("a renderer type of the same name", "abstract class Names : other.ListCellRenderer<String>"),
                clean(
                    "a suppressed declaration",
                    """
@Suppress("PreferComposableCells")
abstract class Names : ListCellRenderer<String>
                    """,
                ),
                clean(
                    "an object literal handed to listItemRenderer",
                    "fun use(owner: SwingModifier) { owner.listItemRenderer(object : DefaultListCellRenderer() {}) }",
                ),
                clean(
                    "a write lambda that forwards its value through an inline scope",
                    """
                    val renderer = $DESCRIPTOR<JList<String>, ListCellRenderer<in String>?>(
                        "r",
                        read = { it.cellRenderer },
                        write = { list, r -> run { list.cellRenderer = r } },
                    )
                    """.trimIndent(),
                ),
                clean(
                    "an object literal handed to an aliased listItemRenderer",
                    "fun use(owner: SwingModifier) " +
                        "{ owner.rendererModifier(object : DefaultListCellRenderer() {}) }",
                ),
                clean(
                    "a lambda converted to a renderer",
                    "val names = ListCellRenderer<String> { _, _, _, _, _ -> null }",
                ),
                clean(
                    "a renderer cleared with null",
                    "fun clear(list: JList<String>) { list.cellRenderer = null }",
                ),
                clean(
                    "a renderer read from a list",
                    "fun read(list: JList<String>) = list.cellRenderer",
                ),
                clean(
                    "a call into a renderer",
                    "fun render(list: JList<String>, r: ListCellRenderer<String>) " +
                        "{ r.getListCellRendererComponent(list, \"a\", 0, false, false) }",
                ),
                clean(
                    "a property of the same name on another type",
                    "class Holder { var cellRenderer: Any? = null }\n" +
                        "fun install(holder: Holder) { holder.cellRenderer = Any() }",
                ),
                clean(
                    "a setter of the same name on another type",
                    "class Holder { fun setDefaultRenderer(renderer: Any) {} }\n" +
                        "fun install(holder: Holder) { holder.setDefaultRenderer(Any()) }",
                ),
            )

        private fun passedHandedOnRenderers(): List<Arguments> =
            listOf(
                clean(
                    "a class that takes a composition context",
                    "class Hosted(parent: androidx.compose.runtime.CompositionContext) : DefaultTableCellRenderer()",
                ),
                clean(
                    "a class that takes composable content in a state",
                    "abstract class Hosted(\n" +
                        "    content: androidx.compose.runtime.State<@Composable () -> Unit>,\n" +
                        ") : ListCellRenderer<String>",
                ),
                clean(
                    "an install of a class that hosts a composition",
                    "abstract class Hosted(parent: androidx.compose.runtime.CompositionContext) : TableCellRenderer\n" +
                        "fun install(column: TableColumn, r: Hosted) { column.cellRenderer = r }",
                ),
                clean(
                    "a write lambda of the property descriptor",
                    """
                    val renderer = $DESCRIPTOR<JList<String>, ListCellRenderer<in String>?>(
                        "r",
                        read = { it.cellRenderer },
                        write = { list, r -> list.cellRenderer = r },
                    )
                    """.trimIndent(),
                ),
                clean(
                    "a write lambda of an accessor of the property descriptor",
                    """
                    val renderer = $DESCRIPTOR(
                        "r",
                        $DESCRIPTOR.accessor<JComboBox<Any?>, ListCellRenderer<in Any?>?>(
                            read = { it.renderer },
                            write = { combo, r -> combo.renderer = r },
                        ),
                    )
                    """.trimIndent(),
                ),
            )
    }
}
