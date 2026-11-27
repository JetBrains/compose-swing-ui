// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class JdkOriginRulesTest {
    @Test
    fun `a container call a library class declares itself is not a child change`() {
        val code = source("panel.remove(\"card\")")

        assertEquals(emptyList(), lint("SwingComponentTreeChangedInComposition", code).textsIn(code))
    }

    @Test
    fun `a container call a library class overrides from the JDK is still a child change`() {
        val code = source("panel.removeAll()")

        assertEquals(listOf("removeAll()"), lint("SwingComponentTreeChangedInComposition", code).textsIn(code))
    }

    @Test
    fun `a request a library class declares itself is not an invalidation`() {
        val code = source("panel.validate(\"card\")")

        assertEquals(emptyList(), lint("SwingInvalidationInComposition", code).textsIn(code))
    }

    @Test
    fun `a request a library class overrides from the JDK is still an invalidation`() {
        val code = source("panel.validate()")

        assertEquals(listOf("validate()"), lint("SwingInvalidationInComposition", code).textsIn(code))
    }

    @Test
    fun `an install a library list declares itself is not a renderer install`() {
        val code = listSource("list.setCellRenderer(\"card\")")

        assertEquals(emptyList(), lintCells(code).textsIn(code))
    }

    @Test
    fun `an install a library list overrides from the JDK is still a renderer install`() {
        val code = listSource("list.setCellRenderer(renderer)")

        assertEquals(listOf("setCellRenderer(renderer)"), lintCells(code).textsIn(code))
    }

    private fun lintCells(code: String) =
        assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule("PreferComposableCells"))
            .lintWithContext(environment, code)

    private fun listSource(body: String): String =
        """
        package sample

        import javax.swing.ListCellRenderer
        import org.jetbrains.compose.swing.detekt.fixture.LibraryList

        fun install(list: LibraryList, renderer: ListCellRenderer<String>) {
            $body
        }
        """.trimIndent()

    private fun lint(
        ruleId: String,
        code: String,
    ) = assertIs<AnalysisComposeSwingRuleAdapter>(composeSwingRule(ruleId))
        .lintWithContext(environment, code, COMPOSABLE_STUBS, NODE_UPDATER_STUBS, UPDATING_NODE_STUBS)

    private fun source(body: String): String =
        """
        package sample

        import androidx.compose.runtime.Composable
        import org.jetbrains.compose.swing.detekt.fixture.LibraryPanel

        @Composable
        fun show(panel: LibraryPanel) {
            $body
        }
        """.trimIndent()

    private companion object {
        private val environment = createEnvironment()
    }
}
