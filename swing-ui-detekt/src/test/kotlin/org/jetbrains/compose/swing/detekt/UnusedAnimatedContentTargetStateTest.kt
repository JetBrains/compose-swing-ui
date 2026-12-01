// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.animation.UnusedAnimatedContentTargetState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UnusedAnimatedContentTargetStateTest {
    private fun lint(
        source: String,
        allowCompilationErrors: Boolean = false,
    ) = composeSwingRule("UnusedAnimatedContentTargetState")
        .lint(source, allowCompilationErrors = allowCompilationErrors)

    private fun assertReported(source: String) =
        assertEquals(1, lint(source).size, "expected one finding for:\n$source")

    private fun assertClean(
        source: String,
        allowCompilationErrors: Boolean = false,
    ) = assertEquals(emptyList(), lint(source, allowCompilationErrors), "expected no finding for:\n$source")

    @Test
    fun `reports content that ignores the state it is handed`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent
            import org.jetbrains.compose.swing.components.Label

            class Page(val title: String)

            fun show(page: Page, title: String) {
                AnimatedContent(page) { Label(title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports content passed under its name`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent
            import org.jetbrains.compose.swing.components.Label

            class Page(val title: String)

            fun show(page: Page, title: String) {
                AnimatedContent(page, content = { Label(title) })
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a content key that ignores the state it is handed`() {
        val findings =
            lint(
                """
                package sample
                import org.jetbrains.compose.swing.animation.AnimatedContent
                import org.jetbrains.compose.swing.components.Label

                class Page(val title: String)

                fun show(page: Page, current: Page) {
                    AnimatedContent(page, contentKey = { current }) { Label(it.title) }
                }
                """.trimIndent(),
            )

        assertEquals(1, findings.size)
        assertTrue(findings.single().message.contains("States with equal keys keep the same content"))
    }

    @Test
    fun `reports content and its key separately`() {
        assertEquals(
            2,
            lint(
                """
                package sample
                import org.jetbrains.compose.swing.animation.AnimatedContent
                import org.jetbrains.compose.swing.components.Label

                class Page(val title: String)

                fun show(page: Page, current: Page, title: String) {
                    AnimatedContent(page, contentKey = { current }) { Label(title) }
                }
                """.trimIndent(),
            ).size,
        )
    }

    @Test
    fun `passes over content that reads the state through it`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent
            import org.jetbrains.compose.swing.components.Label

            class Page(val title: String)

            fun show(page: Page) {
                AnimatedContent(page) { Label(it.title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over content that reads the state by name`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent
            import org.jetbrains.compose.swing.components.Label

            class Page(val title: String)

            fun show(page: Page) {
                AnimatedContent(page) { target -> Label(target.title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a content key that reads the state`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent
            import org.jetbrains.compose.swing.components.Label

            class Page(val id: Int, val title: String)

            fun show(page: Page) {
                AnimatedContent(page, contentKey = { it.id }) { Label(it.title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a lambda taking more than one value`() {
        // Deliberately invalid: AnimatedContent's content takes one value, so the snippet is not meant to resolve.
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent

            fun show() {
                AnimatedContent(page) { first, second -> Label(title) }
            }
            """.trimIndent(),
            allowCompilationErrors = true,
        )
    }

    @Test
    fun `passes over a content key that is not a lambda`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent
            import org.jetbrains.compose.swing.components.Label

            class Page(val id: Int, val title: String)

            fun identity(page: Page): Any? = page

            fun show(page: Page) {
                AnimatedContent(page, contentKey = ::identity) { Label(it.title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a call that takes no content`() {
        // Deliberately invalid: the call omits the required content lambda, so the snippet is not meant to resolve.
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent

            fun show() {
                AnimatedContent(page)
            }
            """.trimIndent(),
            allowCompilationErrors = true,
        )
    }

    @Test
    fun `passes over a call to something else`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedVisibility
            import org.jetbrains.compose.swing.components.Label

            fun show(visible: Boolean, title: String) {
                AnimatedVisibility(visible) { Label(title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a crossfade whose content ignores the state`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.Crossfade
            import org.jetbrains.compose.swing.components.Label

            class Page(val title: String)

            fun show(page: Page, title: String) {
                Crossfade(page) { Label(title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a transition crossfade whose content ignores the state`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.Crossfade
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.components.Label

            class Page(val title: String)

            fun show(transition: Transition<Page>, title: String) {
                transition.Crossfade { Label(title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports a transition crossfade whose content key ignores the state`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.Crossfade
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.components.Label

            class Page(val title: String)

            fun show(transition: Transition<Page>, current: Page) {
                transition.Crossfade(contentKey = { current }) { Label(it.title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a crossfade that reads the state`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.Crossfade
            import org.jetbrains.compose.swing.components.Label

            class Page(val title: String)

            fun show(page: Page) {
                Crossfade(page) { Label(it.title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a transition crossfade that reads the state`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.Crossfade
            import org.jetbrains.compose.swing.animation.core.Transition
            import org.jetbrains.compose.swing.components.Label

            class Page(val title: String)

            fun show(transition: Transition<Page>) {
                transition.Crossfade { page -> Label(page.title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over content that reads it only inside a nested lambda`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent

            class Page(val title: String)

            fun use(value: String) {}

            fun show(page: Page, items: List<String>) {
                AnimatedContent(page) { items.forEach { use(it) } }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over an animated content whose nested content lambda reads the state`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent
            import org.jetbrains.compose.swing.components.Label
            import org.jetbrains.compose.swing.foundation.layout.Row

            class Page(val title: String)

            fun show(page: Page) {
                AnimatedContent(page) { Row { Label(it.title) } }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a crossfade whose nested content lambda reads the state`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.Crossfade
            import org.jetbrains.compose.swing.components.Label
            import org.jetbrains.compose.swing.components.layout.Panel

            class Page(val title: String)

            fun show(page: Page) {
                Crossfade(page) { Panel { Label(it.title) } }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over unrelated content functions with animation names`() {
        val source =
            """
            package sample
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.animation.*

            fun AnimatedContent(content: () -> Unit) = content()
            class Slideshow {
                fun Crossfade(content: () -> Unit) = content()
            }
            @Composable
            fun show(slides: Slideshow) {
                AnimatedContent { println("header") }
                slides.Crossfade { println("photo") }
            }
            """.trimIndent()
        assertClean(source)
        assertEquals(emptyList(), analysisRule.lintWithContext(environment, source))
    }

    @Test
    fun `reports imported and fully qualified animation content`() {
        val source =
            """
            package sample
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.animation.AnimatedContent as Pages

            @Composable
            fun show() {
                Pages(true) { println("header") }
                org.jetbrains.compose.swing.animation.Crossfade(true) { println("photo") }
            }
            """.trimIndent()
        assertEquals(2, lint(source).size)
        assertEquals(2, analysisRule.lintWithContext(environment, source).size)
    }

    @Test
    fun `reports a transition crossfade content key that ignores the state with type resolution`() {
        val source =
            """
            package sample
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.animation.Crossfade
            import org.jetbrains.compose.swing.animation.core.Transition

            @Composable
            fun show(transition: Transition<Int>) {
                transition.Crossfade(contentKey = { Unit }) { println(it) }
            }
            """.trimIndent()
        val findings =
            analysisRule.lintWithContext(environment, source)
        val location = findings.single().entity.location
        assertEquals(source.indexOf("{ Unit }"), location.text.start)
    }

    private companion object {
        val environment = createEnvironment()
        val analysisRule get() = AnalysisComposeSwingRuleAdapter(Config.empty, UnusedAnimatedContentTargetState)
    }
}
