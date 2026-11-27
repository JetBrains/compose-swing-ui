// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.createEnvironment
import org.jetbrains.compose.swing.rules.animation.UnusedAnimatedContentTargetState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UnusedAnimatedContentTargetStateTest {
    private fun lint(source: String) = composeSwingRule("UnusedAnimatedContentTargetState").lint(source)

    private fun assertReported(source: String) =
        assertEquals(1, lint(source).size, "expected one finding for:\n$source")

    private fun assertClean(source: String) =
        assertEquals(emptyList(), lint(source), "expected no finding for:\n$source")

    @Test
    fun `reports content that ignores the state it is handed`() {
        assertReported(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent

            fun show() {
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

            fun show() {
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

                fun show() {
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

                fun show() {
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

            fun show() {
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

            fun show() {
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

            fun show() {
                AnimatedContent(page, contentKey = { it.id }) { Label(it.title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a lambda taking more than one value`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent

            fun show() {
                AnimatedContent(page) { first, second -> Label(title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a content key that is not a lambda`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent

            fun show() {
                AnimatedContent(page, contentKey = ::identity) { Label(it.title) }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a call that takes no content`() {
        assertClean(
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent

            fun show() {
                AnimatedContent(page)
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `passes over a call to something else`() {
        assertClean(
            """
            package sample

            fun show() {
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

            fun show() {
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

            fun show(transition: Transition<State>) {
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

            fun show(transition: Transition<State>) {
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

            fun show() {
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

            fun show(transition: Transition<State>) {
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

            fun show() {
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

            fun show() {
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

            fun show() {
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
            import org.jetbrains.compose.swing.animation.*

            fun AnimatedContent(content: () -> Unit) = content()
            class Slideshow {
                fun Crossfade(content: () -> Unit) = content()
            }
            fun show(slides: Slideshow) {
                AnimatedContent { println("header") }
                slides.Crossfade { println("photo") }
            }
            """.trimIndent()
        assertClean(source)
        assertEquals(emptyList(), analysisRule.lintWithContext(environment, source, animationApi))
    }

    @Test
    fun `reports imported and fully qualified animation content`() {
        val source =
            """
            package sample
            import org.jetbrains.compose.swing.animation.AnimatedContent as Pages

            fun show() {
                Pages(true) { println("header") }
                org.jetbrains.compose.swing.animation.Crossfade(true) { println("photo") }
            }
            """.trimIndent()
        assertEquals(2, lint(source).size)
        assertEquals(2, analysisRule.lintWithContext(environment, source, animationApi).size)
    }

    @Test
    fun `reports a transition crossfade content key that ignores the state with type resolution`() {
        val source =
            """
            package sample
            import org.jetbrains.compose.swing.animation.Crossfade
            import org.jetbrains.compose.swing.animation.core.Transition

            fun show(transition: Transition<Int>) {
                transition.Crossfade(contentKey = { Unit }) { println(it) }
            }
            """.trimIndent()
        val findings =
            analysisRule.lintWithContext(environment, source, animationApi, transitionApi, transitionCrossfadeApi)
        val location = findings.single().entity.location
        assertEquals(source.indexOf("{ Unit }"), location.text.start)
    }

    private companion object {
        val environment = createEnvironment()
        val analysisRule get() = AnalysisComposeSwingRuleAdapter(Config.empty, UnusedAnimatedContentTargetState)

        val animationApi =
            """
            package org.jetbrains.compose.swing.animation
            fun <T> AnimatedContent(targetState: T, content: (T) -> Unit) = content(targetState)
            fun <T> Crossfade(targetState: T, content: (T) -> Unit) = content(targetState)
            """.trimIndent()

        val transitionApi =
            """
            package org.jetbrains.compose.swing.animation.core
            class Transition<S>(val currentState: S)
            """.trimIndent()

        val transitionCrossfadeApi =
            """
            package org.jetbrains.compose.swing.animation
            import org.jetbrains.compose.swing.animation.core.Transition
            fun <S> Transition<S>.Crossfade(
                contentKey: (S) -> Any = { it as Any },
                content: (S) -> Unit,
            ) = content(currentState)
            """.trimIndent()
    }
}
