// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.api.Finding
import dev.detekt.api.RuleName
import dev.detekt.test.TestConfig
import java.util.regex.PatternSyntaxException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MissingLicenseHeaderTest {
    private fun lint(
        source: String,
        vararg templates: String,
    ): List<Finding> {
        val config = if (templates.isEmpty()) Config.empty else TestConfig("licenseTemplates" to templates.toList())
        val factory =
            ComposeSwingInternalRuleSetProvider()
                .instance()
                .rules
                .getValue(RuleName("MissingLicenseHeader"))
        return factory(config).lint(source)
    }

    private fun Finding.line(): Int = entity.location.source.line

    private fun assertNoHeader(findings: List<Finding>) {
        val finding = findings.single()
        assertEquals(1, finding.line())
        assertEquals(
            "This file has no license header. Without one, the file's terms are unclear to anyone who " +
                "copies it. Add a license header from the configured templates as the first lines " +
                "of the file.",
            finding.message,
        )
    }

    private fun assertWrongHeader(findings: List<Finding>) {
        val finding = findings.single()
        assertEquals(1, finding.line())
        assertEquals(
            "This file's leading comment is not one of the license headers the project accepts. " +
                "Anyone who copies the file reads terms the project did not choose. " +
                "Replace the comment with a license header that matches a configured template.",
            finding.message,
        )
    }

    @Test
    fun `reports a file with no comment at the start`() {
        assertNoHeader(
            lint(
                """
                package sample

                class Demo

                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `reports an empty file`() {
        assertNoHeader(lint(""))
    }

    @Test
    fun `accepts a header containing Copyright under the default template`() {
        assertEquals(
            emptyList(),
            lint(
                """
                // Copyright 2026 Someone
                package sample

                class Demo

                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `reports a header without Copyright under the default template`() {
        assertWrongHeader(
            lint(
                """
                // Licensed to nobody
                package sample

                class Demo

                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `reports a header that contains Copyright only inside another word`() {
        assertWrongHeader(
            lint(
                """
                // Not Copyrighted
                package sample

                class Demo

                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `accepts a header that matches the configured template`() {
        assertEquals(emptyList(), lint("// Copyright 2026 Acme\npackage sample\n", "// Copyright \\d{4} Acme"))
    }

    @Test
    fun `reports a header that matches no configured template`() {
        assertWrongHeader(lint("// Copyright 2026 Other\npackage sample\n", "// Copyright \\d{4} Acme"))
    }

    @Test
    fun `a configured template replaces the default one`() {
        assertWrongHeader(lint("// Copyright 2026 Other\npackage sample\n", "// SPDX-License-Identifier: .*"))
    }

    @Test
    fun `accepts a header that matches any of the templates`() {
        assertEquals(
            emptyList(),
            lint(
                "// SPDX-License-Identifier: MIT\npackage sample\n",
                "// Copyright .*",
                "// SPDX-License-Identifier: MIT",
            ),
        )
    }

    @Test
    fun `fails when a configured template is an invalid regex`() {
        val invalidTemplate = "// Copyright ["

        val failure =
            assertFailsWith<PatternSyntaxException> {
                lint("// Copyright 2026 Acme\npackage sample\n", "// Copyright .*", invalidTemplate)
            }
        assertContains(failure.message.orEmpty(), invalidTemplate)
    }

    @Test
    fun `matches the whole header, not a part of it`() {
        assertWrongHeader(lint("// Copyright 2026 Acme and others\npackage sample\n", "// Copyright 2026 Acme"))
    }

    @Test
    fun `reads a block comment and line comments together as one header`() {
        val source =
            """
            /*
             * Copyright 2020 Acme
             */
            // Adapted from upstream.
            package sample
            """.trimIndent()

        assertEquals(
            emptyList(),
            lint(
                source,
                """
                /\*
                 \* Copyright 2020 Acme
                 \*/
                // Adapted from upstream\.
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `keeps a blank line between header comments`() {
        val source =
            """
            // Copyright 2026 Acme

            // Note.
            package sample

            """.trimIndent()

        assertEquals(
            emptyList(),
            lint(
                source,
                """
                // Copyright 2026 Acme

                // Note\.
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `accepts a template whose dot matches a line break in the header`() {
        val source =
            """
            // Copyright 2026 Acme
            // Note.
            package sample

            """.trimIndent()

        assertEquals(emptyList(), lint(source, """// Copyright 2026 Acme.// Note\."""))
    }

    @Test
    fun `ends the header before file annotations`() {
        val source =
            """
            // Copyright 2026 Acme
            @file:JvmName("Demo")
            // Not part of the header
            package sample

            """.trimIndent()

        assertEquals(emptyList(), lint(source, "// Copyright 2026 Acme"))
    }

    @Test
    fun `reports a file whose first comment follows its file annotations`() {
        val source =
            """
            @file:JvmName("Demo")
            // Copyright 2026 Acme
            package sample

            """.trimIndent()

        assertNoHeader(lint(source))
    }

    @Test
    fun `reads the header of a file with no package directive`() {
        assertEquals(
            emptyList(),
            lint(
                """
                // Copyright 2026 Acme

                class Demo

                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `does not take the documentation of the first declaration for a header`() {
        assertNoHeader(
            lint(
                """
                package sample

                /** Copyright 2026 Acme */
                class Demo

                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `does not take a documentation comment of a file with no package directive for a header`() {
        assertNoHeader(lint("/** Copyright 2026 Acme */\nclass Demo\n"))
    }

    @Test
    fun `ignores blank lines before the header`() {
        assertEquals(
            emptyList(),
            lint(
                """


                // Copyright 2026 Acme
                package sample

                """.trimIndent(),
                "// Copyright 2026 Acme",
            ),
        )
    }
}
