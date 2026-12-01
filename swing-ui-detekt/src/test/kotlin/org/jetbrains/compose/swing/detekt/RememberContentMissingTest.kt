// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.FakeLanguageVersionSettings
import dev.detekt.test.utils.KotlinAnalysisApiEngine
import dev.detekt.test.utils.createEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals

class RememberContentMissingTest {
    private val rule = detektRuleFactory("RememberContentMissing")(Config.empty)
    private val environment = createEnvironment()

    @Test
    fun `PSI reports movable content in composition and excludes identifiable callbacks and namesakes`() {
        val vendor =
            """
            package vendor
            import androidx.compose.runtime.Composable
            @Composable fun ExternalSlot(content: @Composable () -> Unit) { content() }
            """.trimIndent()
        val source =
            """
            import androidx.compose.runtime.*
            import vendor.ExternalSlot

            fun movableContentOf(block: () -> Unit) = block
            fun deferred(action: () -> Unit) {}
            @Composable fun Slot(content: @Composable () -> Unit) { content() }
            @Composable fun Demo() {
                movableContentOf {}
                androidx.compose.runtime.movableContentOf {}
                deferred { androidx.compose.runtime.movableContentOf {} }
                val callback = { androidx.compose.runtime.movableContentOf {} }
                Slot { androidx.compose.runtime.movableContentOf {} }
                ExternalSlot { androidx.compose.runtime.movableContentOf {} }
                movableContentWithReceiverOf<String> { length }
                remember { androidx.compose.runtime.movableContentOf {} }
            }
            """.trimIndent()

        val findings = rule.lint(source, dependencyContents = arrayOf(vendor))
        assertEquals(listOf(9, 12, 13, 14), findings.map { it.entity.location.source.line }.sorted())
    }

    @Test
    fun `a different local overload keeps the runtime factory visible without type resolution`() {
        val source =
            """
            import androidx.compose.runtime.*
            fun movableContentOf(index: Int) = index
            @Composable fun Demo() { movableContentOf {} }
            """.trimIndent()

        assertEquals(1, rule.lint(source).size)
    }

    @Test
    fun `resolved calls distinguish external callbacks and composable slots`() {
        val vendor =
            """
            package vendor
            import androidx.compose.runtime.Composable
            fun deferred(action: () -> Unit) {}
            @Composable fun Slot(content: @Composable () -> Unit) { content() }
            fun movableContentOf(block: () -> Unit) = block
            """.trimIndent()
        val source =
            """
            package sample
            import androidx.compose.runtime.*
            import vendor.Slot
            import vendor.deferred
            @Composable fun Demo() {
                vendor.movableContentOf {}
                deferred { movableContentOf {} }
                Slot { movableContentOf {} }
            }
            """.trimIndent()

        KotlinAnalysisApiEngine().use { engine ->
            val file =
                engine.compileResolved(
                    source,
                    dependencyCodes = listOf(vendor),
                    jvmClasspathRoots = environment.jvmClasspathRoots,
                )
            val findings = rule.visitFile(file, FakeLanguageVersionSettings())
            assertEquals(listOf(8), findings.map { it.entity.location.source.line })
        }
    }
}
