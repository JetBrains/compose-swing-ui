// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier.accessibility

import org.jetbrains.compose.swing.test.InProcessCompilerHarness
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class AccessibleTextCaptureCompilationTest {
    @Test
    fun declaredAccessibleTextIsInternalApi() {
        val result =
            InProcessCompilerHarness.compileSnippet(
                "CaptureSnippet.kt",
                """
                import javax.accessibility.AccessibleContext
                import org.jetbrains.compose.swing.modifier.accessibility.declaredAccessibleDescription
                import org.jetbrains.compose.swing.modifier.accessibility.declaredAccessibleName

                fun name(context: AccessibleContext): String? = context.declaredAccessibleName()

                fun description(context: AccessibleContext): String? = context.declaredAccessibleDescription()
                """.trimIndent(),
            )

        result.assertRejected(
            listOf("internal Swing-UI runtime declaration", "internal Swing-UI runtime declaration"),
        )
    }

    private companion object {
        @JvmStatic
        @BeforeAll
        fun verifyComposePluginClasspathAvailable() {
            InProcessCompilerHarness.resolveComposePluginClasspath()
        }
    }
}
