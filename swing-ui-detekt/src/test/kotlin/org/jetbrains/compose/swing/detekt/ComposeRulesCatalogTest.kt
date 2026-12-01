// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.test.TestConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleSets
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ComposeRulesCatalogTest {
    @ParameterizedTest
    @ValueSource(
        strings = [
            "ComposableAnnotationNaming",
            "ComposableNestingDepth",
            "ComposableParamOrder",
            "CompositionLocalAllowlist",
            "ComputedStateNeverEqualPolicy",
            "ContentEmitterReturningValues",
            "ContentSlotReused",
            "ContentTrailingLambda",
            "DefaultsVisibility",
            "LambdaParameterEventTrailing",
            "LambdaParameterInRestartableEffect",
            "ModifierNotUsedAtRoot",
            "ModifierReused",
            "MultipleEmitters",
            "MutableParams",
            "MutableStateParam",
            "ParameterNaming",
            "PreviewAnnotationNaming",
            "PreviewNaming",
            "PreviewPublic",
            "RememberContentMissing",
            "StateParam",
            "UnstableCollections",
        ],
    )
    fun `every adapted rule reports through its provider`(ruleId: String) {
        val rule = detektRuleFactory(ruleId)(TestConfig("active" to true))
        val findings = rule.lint(sources.getValue(ruleId))

        assertEquals(if (ruleId == "ModifierReused") 2 else 1, findings.size, ruleId)
        findings.forEach { finding ->
            assertTrue(finding.message.isNotBlank(), ruleId)
            assertFalse("http://" in finding.message || "https://" in finding.message, ruleId)
            expectedMessages[ruleId]?.let { assertEquals(it, finding.message, ruleId) }
        }
        val catalogRule =
            ComposeSwingRuleSets.ruleSets.values
                .flatten()
                .single { it.id == ruleId }
        assertFalse(catalogRule.requiresAnalysisApi, ruleId)
        assertEquals(
            ruleId !in setOf("ComposableNestingDepth", "PreviewNaming", "UnstableCollections"),
            catalogRule.activeByDefault,
            ruleId,
        )
    }

    @Test
    fun `adapted rules accept compliant code through their provider`() {
        compliantSources.forEach { (ruleId, source) ->
            assertEquals(0, detektRuleFactory(ruleId)(TestConfig("active" to true)).lint(source).size, ruleId)
        }
    }

    @Test
    fun `defaults visibility checks the declaration used by the parameter`() {
        val source =
            """
            package sample

            import androidx.compose.runtime.Composable

            private object BannerDefaults { const val text = "top" }
            object Theme { object BannerDefaults { const val text = "theme" } }

            @Composable fun Banner(text: String = Theme.BannerDefaults.text) {}
            @Composable fun Banner(BannerDefaults: String, size: Int = BannerDefaults.length) {}

            object Other {
                private object BannerDefaults { const val text = "other" }
                @Composable fun Banner(text: String = BannerDefaults.text) {}
            }
            """.trimIndent()
        val rule = detektRuleFactory("DefaultsVisibility")(TestConfig())

        val findings = rule.lint(source)
        assertEquals(
            listOf(source.indexOf("BannerDefaults", source.indexOf("object Other"))),
            findings.map { it.entity.location.text.start },
        )
    }

    @Test
    fun `defaults visibility recognizes a qualified reference to the private declaration`() {
        val source =
            """
            package sample

            import androidx.compose.runtime.Composable

            private object BannerDefaults { const val text = "top" }
            @Composable fun Banner(text: String = sample.BannerDefaults.text) {}
            """.trimIndent()

        assertEquals(
            listOf("BannerDefaults"),
            detektRuleFactory("DefaultsVisibility")(TestConfig()).lint(source).textsIn(source),
        )
    }

    @Test
    fun `counts real Swing emitters and local wrappers at the root`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.Label as Caption
            import org.jetbrains.compose.swing.components.layout.*

            @Composable private fun Leaf() = Caption("leaf")
            @Composable private fun Relay() { Leaf() }

            @Composable fun Imported() {
                Panel {}
                Caption("second")
            }

            @Composable fun Qualified() {
                org.jetbrains.compose.swing.components.Label("first")
                Relay()
            }

            @Composable fun NestedContent() {
                Panel {
                    Caption("first")
                    Caption("second")
                }
            }

            @Composable fun Returning(): Int {
                Relay()
                return 1
            }
            """.trimIndent()

        assertEquals(listOf("Imported", "Qualified"), findings("MultipleEmitters", source))
        assertEquals(listOf("Returning"), findings("ContentEmitterReturningValues", source))
        assertEquals(listOf("Imported", "Qualified", "NestedContent"), findings("ModifierMissing", source))
    }

    @Test
    fun `counts a virtual group once and permits menu fragments`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.annotations.SwingMenuComposable as MenuContent
            import org.jetbrains.compose.swing.components.Label
            import org.jetbrains.compose.swing.components.menu.Menu
            import org.jetbrains.compose.swing.node.VirtualSwingNode

            annotation class SwingMenuComposable

            @Composable fun Group() {
                VirtualSwingNode { Label("first"); Label("second") }
            }

            @Composable fun Sibling() {
                VirtualSwingNode { Label("first"); Label("second") }
                Label("third")
            }

            @MenuContent @Composable fun ActualMenuFragment() { Menu("File"); Menu("Edit") }
            @SwingMenuComposable @Composable fun Namesake() { Menu("File"); Menu("Edit") }
            """.trimIndent()

        assertEquals(listOf("Sibling", "Namesake"), findings("MultipleEmitters", source))
    }

    @Test
    fun `counts emissions on the same path and follows immediate content`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import androidx.compose.runtime.key
            import org.jetbrains.compose.swing.components.Label

            @Composable fun Alternatives(flag: Boolean) {
                if (flag) Label("first") else Label("other")
            }

            @Composable fun EarlyReturn(flag: Boolean) {
                if (flag) {
                    Label("first")
                    return
                }
                Label("other")
            }

            @Composable fun Repeated(items: List<String>) {
                for (item in items) Label(item)
            }

            @Composable fun UnderKey() {
                key(1) { Label("first") }
                Label("second")
            }

            @Composable fun ConditionalWithSibling(flag: Boolean) {
                if (flag) Label("first")
                Label("second")
            }

            @Composable fun ReturningFromBranch(flag: Boolean): Int {
                if (flag) {
                    Label("first")
                    return 1
                }
                return 0
            }
            """.trimIndent()

        assertEquals(listOf("Repeated", "UnderKey", "ConditionalWithSibling"), findings("MultipleEmitters", source))
        assertEquals(listOf("ReturningFromBranch"), findings("ContentEmitterReturningValues", source))
    }

    @Test
    fun `ignores namesakes shadowed references callbacks and separate roots`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.Label
            import org.jetbrains.compose.swing.window.Window
            import org.jetbrains.compose.swing.components.menu.PopupMenu
            import org.jetbrains.compose.swing.components.menu.rememberPopupAnchor
            import androidx.compose.runtime.remember
            import elsewhere.WebView

            @Composable private fun EmptyCycle() { OtherCycle() }
            @Composable private fun OtherCycle() { EmptyCycle() }

            @Composable fun Namesakes(): Int {
                fun Label(text: String) {}
                Label("first")
                elsewhere.Panel()
                WebView()
                WebView()
                return 1
            }

            @Composable fun Deferred() {
                remember { { Label("deferred") } }
                enqueue { Label("deferred") }
                @Composable fun Local() { Label("uncalled") }
                EmptyCycle()
            }

            @Composable fun SeparateRoots() {
                Window(onCloseRequest = {}) { Label("separate") }
                PopupMenu(anchor = rememberPopupAnchor(), expanded = true, onDismiss = {}) { Label("separate") }
            }

            private fun enqueue(block: @Composable () -> Unit) {}
            """.trimIndent()
        val elsewhere =
            """
            package elsewhere
            import androidx.compose.runtime.Composable
            @Composable fun Panel() {}
            @Composable fun WebView() {}
            """.trimIndent()

        assertEquals(emptyList(), findings("MultipleEmitters", source, TestConfig(), elsewhere))
        assertEquals(emptyList(), findings("ContentEmitterReturningValues", source, TestConfig(), elsewhere))
        val allVisibilities = TestConfig("checkModifiersForVisibility" to "all")
        assertEquals(listOf("Local"), findings("ModifierMissing", source, allVisibilities, elsewhere))
    }

    @Test
    fun `revisits a wrapper when the earlier result depended on an active caller`() {
        val source =
            """
            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.Label

            @Composable private fun First(recur: Boolean) {
                if (recur) Second(false) else Label("first")
            }

            @Composable private fun Second(recur: Boolean) {
                if (recur) First(false)
            }

            @Composable fun Example() {
                First(false)
                Second(true)
            }
            """.trimIndent()

        assertEquals(listOf("Example"), findings("MultipleEmitters", source))
    }

    @Test
    fun `configured qualified emitters support aliases and the denylist takes precedence`() {
        val source =
            """
            package custom

            import androidx.compose.runtime.Composable
            import org.jetbrains.compose.swing.components.Label as Caption
            import custom.Node as Custom

            class Node

            @Composable fun Example() {
                Caption("first")
                Custom()
                Custom()
            }
            """.trimIndent()
        val allowed = TestConfig("contentEmitters" to listOf("custom.Node"))
        val denied =
            TestConfig(
                "contentEmitters" to listOf("custom.Node"),
                "contentEmittersDenylist" to listOf("custom.Node"),
            )

        assertEquals(listOf("Example"), findings("MultipleEmitters", source, allowed))
        assertEquals(emptyList(), findings("MultipleEmitters", source, denied))
    }

    private fun findings(
        rule: String,
        source: String,
        config: TestConfig = TestConfig(),
        vararg dependencies: String,
    ): List<String> =
        detektRuleFactory(rule)(config)
            .lint(source, dependencyContents = dependencies)
            .map { (it.entity.ktElement as KtNamedFunction).name.orEmpty() }

    private val expectedMessages =
        mapOf(
            "DefaultsVisibility" to
                (
                    "`ExampleDefaults` has private visibility. The most visible `Example` " +
                        "composable that uses it is public, so some callers cannot access its defaults. " +
                        "Make `ExampleDefaults` public."
                ),
            "ComposableParamOrder" to
                (
                    "The parameters of this composable are out of order. Consistent ordering makes composable " +
                        "calls easier to read. Put required parameters first, followed by defaulted modifiers and " +
                        "other defaulted parameters. Keep any trailing lambda last. " +
                        "Use this order: required, optional."
                ),
            "ModifierReused" to
                (
                    "This modifier parameter is applied to more than one component. " +
                        "Each component receives the caller's customizations " +
                        "even when its chain adds other elements. " +
                        "Apply the parameter once to the root component and start a fresh modifier chain for each child."
                ),
            "StateParam" to
                (
                    "This composable takes a `State` object. That ties the component's inputs to how the caller " +
                        "stores its state. Pass the current value and use callbacks to request changes."
                ),
        )

    private val compliantSources =
        mapOf(
            "DefaultsVisibility" to
                """
                import androidx.compose.runtime.Composable

                internal object ExampleDefaults { val value = 1 }
                private fun Render(label: String, value: Int) {}
                @Composable internal fun Example(value: Int = ExampleDefaults.value) {}
                @Composable fun Example(label: String) { Render(label, ExampleDefaults.value) }
                """.trimIndent(),
            "ModifierReused" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.Label
                import org.jetbrains.compose.swing.modifier.SwingModifier

                @Composable fun Example(modifier: SwingModifier) { Label("only", modifier) }
                """.trimIndent(),
            "MultipleEmitters" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.Label

                @Composable fun Example() { Label("text") }
                """.trimIndent(),
            "MutableParams" to
                """
                import androidx.compose.runtime.Composable

                @Composable fun Example(items: List<String>) {}
                """.trimIndent(),
            "MutableStateParam" to
                """
                import androidx.compose.runtime.Composable

                @Composable fun Example(value: String) {}
                """.trimIndent(),
            "ParameterNaming" to
                """
                import androidx.compose.runtime.Composable

                @Composable fun Example(onClick: () -> Unit) {}
                """.trimIndent(),
            "PreviewAnnotationNaming" to
                """
                import org.jetbrains.compose.swing.tooling.Preview

                @Preview annotation class PreviewExample
                """.trimIndent(),
            "PreviewNaming" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.tooling.Preview

                @Preview @Composable private fun ExamplePreview() {}
                """.trimIndent(),
            "PreviewPublic" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.tooling.Preview

                @Preview @Composable private fun ExamplePreview() {}
                """.trimIndent(),
            "RememberContentMissing" to
                """
                import androidx.compose.runtime.Composable
                import androidx.compose.runtime.movableContentOf
                import androidx.compose.runtime.remember
                import org.jetbrains.compose.swing.components.layout.Panel

                @Composable fun Example() { val content = remember { movableContentOf { Panel {} } } }
                """.trimIndent(),
            "StateParam" to
                """
                import androidx.compose.runtime.Composable

                @Composable fun Example(value: String) {}
                """.trimIndent(),
            "UnstableCollections" to
                """
                import androidx.compose.runtime.Composable

                interface ImmutableList<out E> : List<E>

                @Composable fun Example(items: ImmutableList<String>) {}
                """.trimIndent(),
        )

    private val sources =
        mapOf(
            "ComposableAnnotationNaming" to
                """
                import androidx.compose.runtime.ComposableTargetMarker

                @ComposableTargetMarker(description = "Example") annotation class Example
                """.trimIndent(),
            "ComposableNestingDepth" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.layout.Panel

                @Composable fun Example() {
                    Panel {
                        Panel {
                            Panel { Panel { Panel {} } }
                        }
                    }
                }
                """.trimIndent(),
            "ComposableParamOrder" to
                """
                import androidx.compose.runtime.Composable

                @Composable fun Example(optional: Int = 0, required: Int) {}
                """.trimIndent(),
            "CompositionLocalAllowlist" to
                """
                import androidx.compose.runtime.compositionLocalOf

                val LocalForbidden = compositionLocalOf { 0 }
                """.trimIndent(),
            "ComputedStateNeverEqualPolicy" to
                """
                import androidx.compose.runtime.computedStateOf
                import androidx.compose.runtime.neverEqualPolicy

                val example = computedStateOf(neverEqualPolicy()) { 1 }
                """.trimIndent(),
            "ContentEmitterReturningValues" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.Label

                @Composable fun Example(): Int { Label("text"); return 1 }
                """.trimIndent(),
            "ContentSlotReused" to
                """
                import androidx.compose.runtime.Composable

                @Composable fun Example(content: @Composable () -> Unit) { content(); content() }
                """.trimIndent(),
            "ContentTrailingLambda" to
                """
                import androidx.compose.runtime.Composable

                @Composable fun Example(content: @Composable () -> Unit, value: Int) {}
                """.trimIndent(),
            "DefaultsVisibility" to
                """
                import androidx.compose.runtime.Composable

                private object ExampleDefaults { val value = 1 }
                private fun Render(label: String, value: Int) {}
                @Composable internal fun Example(label: String) { Render(label, ExampleDefaults.value) }
                @Composable fun Example(value: Int = ExampleDefaults.value) {}
                """.trimIndent(),
            "LambdaParameterEventTrailing" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.Label
                import org.jetbrains.compose.swing.modifier.SwingModifier

                @Composable fun Example(modifier: SwingModifier = SwingModifier, onClick: () -> Unit) { Label("text") }
                """.trimIndent(),
            "LambdaParameterInRestartableEffect" to
                """
                import androidx.compose.runtime.Composable
                import androidx.compose.runtime.LaunchedEffect

                @Composable fun Example(onChange: () -> Unit) { LaunchedEffect(Unit) { onChange() } }
                """.trimIndent(),
            "ModifierNotUsedAtRoot" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.Label
                import org.jetbrains.compose.swing.components.layout.Panel
                import org.jetbrains.compose.swing.modifier.SwingModifier

                @Composable fun Example(modifier: SwingModifier) {
                    Panel { Label("child", modifier) }
                }
                """.trimIndent(),
            "ModifierReused" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.Label
                import org.jetbrains.compose.swing.modifier.SwingModifier

                @Composable fun Example(modifier: SwingModifier) { Label("first", modifier); Label("second", modifier) }
                """.trimIndent(),
            "MultipleEmitters" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.components.Label

                @Composable fun Example() { Label("first"); Label("second") }
                """.trimIndent(),
            "MutableParams" to
                """
                import androidx.compose.runtime.Composable as Render

                @Render fun Example(items: MutableList<String>) {}
                """.trimIndent(),
            "MutableStateParam" to
                """
                import androidx.compose.runtime.Composable
                import androidx.compose.runtime.MutableState

                @Composable fun Example(state: MutableState<String>) {}
                """.trimIndent(),
            "ParameterNaming" to
                """
                import androidx.compose.runtime.Composable

                @Composable fun Example(onClicked: () -> Unit) {}
                """.trimIndent(),
            "PreviewAnnotationNaming" to
                """
                import org.jetbrains.compose.swing.tooling.Preview

                @Preview annotation class Example
                """.trimIndent(),
            "PreviewNaming" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.tooling.Preview

                @Preview @Composable private fun Example() {}
                """.trimIndent(),
            "PreviewPublic" to
                """
                import androidx.compose.runtime.Composable
                import org.jetbrains.compose.swing.tooling.Preview

                @Preview @Composable fun ExamplePreview() {}
                """.trimIndent(),
            "RememberContentMissing" to
                """
                import androidx.compose.runtime.Composable
                import androidx.compose.runtime.movableContentOf
                import org.jetbrains.compose.swing.components.layout.Panel

                @Composable fun Example() { val content = movableContentOf { Panel {} } }
                """.trimIndent(),
            "StateParam" to
                """
                import androidx.compose.runtime.Composable
                import androidx.compose.runtime.State

                @Composable fun Example(state: State<String>) {}
                """.trimIndent(),
            "UnstableCollections" to
                """
                import androidx.compose.runtime.Composable

                @Composable fun Example(items: List<String>) {}
                """.trimIndent(),
        )
}
