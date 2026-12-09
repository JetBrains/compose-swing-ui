// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.components.selection

import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/**
 * The editor declarations a table column and a tree refuse, each of which would leave a cell nothing sensible
 * to show or run, and how column editors are compared.
 */
class ColumnEditorRefusalTest {
    private val people = listOf(Person("Ada", 36))

    @TestFactory
    fun declarationsThatLeaveACellNothingToShowOrRunAreRefused(): List<DynamicTest> = listOf(
        RefusedDeclaration("Table: a Default editor beside cell content", "Swing's text field would cover the cell") {
            Table(
                rows = people,
                columns = {
                    column("Name", value = { it.name }, editor = ColumnEditor.Default { _, _, _ -> }) { row ->
                        Label(row.name)
                    }
                },
            )
        },
        RefusedDeclaration("Table: a Content editor with nothing to run", "nothing would run live") {
            Table(rows = people, columns = { column("Name", value = { it.name }, editor = ColumnEditor.Content()) })
        },
        RefusedDeclaration("Tree: a Default editor beside node content", "Swing's text field would cover the node") {
            Tree(root = "root", children = { emptyList() }, editor = NodeEditor.Default { _, _, _ -> }) { Label(it) }
        },
        RefusedDeclaration("Tree: a Content editor with nothing to run", "nothing would run live") {
            Tree(root = "root", children = { emptyList<String>() }, editor = NodeEditor.Content())
        },
    ).map { case ->
        dynamicTest(case.name) {
            runComposeSwingTest {
                assertFailsWith<IllegalArgumentException>(case.message) {
                    setContent { case.content() }
                    awaitIdle()
                }
            }
        }
    }

    @Test
    fun editorsAreComparedByTheirFieldsEachByIdentity() {
        val admits: (Person, Int) -> Boolean = { _, _ -> true }
        val commit: (Person, Int, String?) -> Unit = { _, _, _ -> }
        val content: @Composable TableCellScope.(Person) -> Unit = {}
        val default = ColumnEditor.Default<Person, String>(admits, commit)
        val live = ColumnEditor.Content<Person, String>(admits, content)

        assertEquals(default, ColumnEditor.Default<Person, String>(admits, commit))
        assertNotEquals(default, ColumnEditor.Default<Person, String>(admits) { _, _, _ -> })
        assertNotEquals(default, ColumnEditor.Default<Person, String>(onValueChange = commit))
        assertEquals(live, ColumnEditor.Content<Person, String>(admits, content))
        assertNotEquals(live, ColumnEditor.Content<Person, String>(admits) {})
        assertNotEquals(live, ColumnEditor.Content<Person, String>(content = content))
        assertNotEquals<ColumnEditor<Person, String>>(ColumnEditor.Content(), default)
    }

    @Test
    fun editorsHoldingEqualValuedPredicatesAreDifferentEditors() {
        val commit: (Person, Int, String?) -> Unit = { _, _, _ -> }
        val content: @Composable TableCellScope.(Person) -> Unit = {}

        assertNotEquals(
            ColumnEditor.Default<Person, String>(EditableRows(true), commit),
            ColumnEditor.Default<Person, String>(EditableRows(true), commit),
        )
        assertNotEquals(
            ColumnEditor.Content<Person, String>(EditableRows(true), content),
            ColumnEditor.Content<Person, String>(EditableRows(true), content),
        )
    }
}

private data class EditableRows(
    val editable: Boolean,
) : (Person, Int) -> Boolean {
    override fun invoke(
        row: Person,
        rowIndex: Int,
    ): Boolean = editable
}

private class RefusedDeclaration(
    val name: String,
    val message: String,
    val content: @Composable () -> Unit,
)
