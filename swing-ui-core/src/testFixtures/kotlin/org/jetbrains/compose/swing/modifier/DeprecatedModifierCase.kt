// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.modifier

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.modifier.appearance.testTag
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.SwingStyleScope
import org.jetbrains.compose.swing.test.interaction.assertIsOfType
import org.jetbrains.compose.swing.test.interaction.assertProperty
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.jetbrains.compose.swing.underMetal
import javax.swing.JComponent

internal abstract class DeprecatedModifierCase<S : SwingStyleScope>(
    val name: String,
    val expected: Any?,
    val read: (JComponent) -> Any?,
    val style: SwingStyle<S>,
    val host: @Composable DeprecatedDeclarationScope<S>.() -> Unit,
) {
    abstract fun SwingModifier.applyDeprecatedModifier(): SwingModifier

    override fun toString(): String = name
}

internal enum class Declared { None, Modifier, Style }

/** Exposes the case's modifier or style during the corresponding phase of the test. */
internal class DeprecatedDeclarationScope<S : SwingStyleScope>(
    private val case: DeprecatedModifierCase<S>,
    private val tag: String,
    private val declared: Declared,
) {
    val style: SwingStyle<S> get() = if (declared == Declared.Style) case.style else SwingStyle

    /** Tags the target before applying the case's modifier. */
    fun SwingModifier.declared(): SwingModifier =
        if (declared == Declared.Modifier) with(case) { testTag(tag).applyDeprecatedModifier() } else testTag(tag)
}

internal fun <S : SwingStyleScope> runDeprecatedModifierCase(case: DeprecatedModifierCase<S>) =
    runComposeSwingTest {
        underMetal {
            val targetTag = "target"
            var declared by mutableStateOf(Declared.None)
            setContent {
                case.host(DeprecatedDeclarationScope(case, targetTag, declared))
            }
            val component = onNodeWithTag(targetTag).assertIsOfType<JComponent>()

            var original: Any? = null
            component.assertProperty(Unit) { original = case.read(this) }

            declared = Declared.Modifier
            awaitIdle()
            component.assertProperty(
                case.expected,
                "${case.name}: the modifier writes the literal value",
            ) { case.read(this) }

            declared = Declared.None
            awaitIdle()
            component.assertProperty(original) { case.read(this) }

            declared = Declared.Style
            awaitIdle()
            component.assertProperty(
                case.expected,
                "${case.name}: the style setter writes the literal value",
            ) { case.read(this) }

            declared = Declared.None
            awaitIdle()
            component.assertProperty(original) { case.read(this) }
        }
    }
