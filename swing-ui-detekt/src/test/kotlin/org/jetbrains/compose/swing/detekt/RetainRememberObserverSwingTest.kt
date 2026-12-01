// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import kotlin.test.Test
import kotlin.test.assertEquals

class RetainRememberObserverSwingTest {
    @Test
    fun testRetainObject_genericRememberObserver() {
        val source =
            """
            import androidx.compose.runtime.RememberObserver
            import androidx.compose.runtime.retain.retain

            class Box<T> : RememberObserver {
                override fun onRemembered() {}
                override fun onForgotten() {}
                override fun onAbandoned() {}
            }

            fun test() { retain { Box<String>() } }
            """.trimIndent()
        val findings = RuntimeRuleLint.lint("RetainRememberObserver", source)
        assertEquals(1, findings.size)
        assertEquals(
            "Declared retained type `Box<kotlin.String>` implements `RememberObserver` " +
                "but not `RetainObserver`.",
            findings.single().message,
        )
    }

    @Test
    fun testRetainObject_unresolvedTypeArgument() {
        val source =
            """
            import androidx.compose.runtime.RememberObserver
            import androidx.compose.runtime.retain.retain

            class Box<T> : RememberObserver {
                override fun onRemembered() {}
                override fun onForgotten() {}
                override fun onAbandoned() {}
            }

            fun test() { retain { Box<Missing>() } }
            """.trimIndent()
        assertEquals(
            0,
            RuntimeRuleLint.lint("RetainRememberObserver", source, allowCompilationErrors = true).size,
        )
    }

    @Test
    fun testRetainObject_typeArgumentThatCannotBeNamed() {
        val source =
            """
            import androidx.compose.runtime.RememberObserver
            import androidx.compose.runtime.retain.retain

            class Box<T> : RememberObserver {
                override fun onRemembered() {}
                override fun onForgotten() {}
                override fun onAbandoned() {}
            }

            fun <T> test() { retain { Box<T & Any>() } }
            """.trimIndent()
        assertEquals(
            listOf("Declared retained type `Box<_>` implements `RememberObserver` but not `RetainObserver`."),
            RuntimeRuleLint.lint("RetainRememberObserver", source).map { it.message },
        )
    }
}
