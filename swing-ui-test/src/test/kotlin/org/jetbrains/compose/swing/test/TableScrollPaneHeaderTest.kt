// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.test

import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.components.selection.Table
import org.jetbrains.compose.swing.components.selection.column
import javax.swing.JScrollPane
import javax.swing.JTable
import kotlin.test.Test
import kotlin.test.assertSame

class TableScrollPaneHeaderTest {
    @Test
    fun aTableInAScrollPaneGetsItsHeaderInstalledAsTheColumnHeader() = runComposeSwingTest {
        setContent {
            ScrollPane {
                Viewport {
                    Table(rows = listOf("Ada"), columns = { column("Name", value = { it }) })
                }
            }
        }

        assertSame(
            onNodeOfType<JTable>().fetch().tableHeader,
            onNodeOfType<JScrollPane>().fetch().columnHeader?.view,
        )
    }
}
