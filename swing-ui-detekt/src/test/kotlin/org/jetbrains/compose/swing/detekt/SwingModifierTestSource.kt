// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import dev.detekt.api.Config
import dev.detekt.api.Finding

private const val LIBRARY_SWING_MODIFIER_IMPORT =
    "import org.jetbrains.compose.swing.modifier.SwingModifier"

internal fun sourceWithLibrarySwingModifierImport(source: String): String =
    if (
        source.lineSequence().any { it.importsSwingModifierName() } ||
        source.contains("import org.jetbrains.compose.swing.modifier.*") ||
        source.contains("package org.jetbrains.compose.swing.modifier")
    ) {
        source
    } else {
        source.replaceFirst("package sample", "package sample\n\n$LIBRARY_SWING_MODIFIER_IMPORT")
    }

private fun String.importsSwingModifierName(): Boolean {
    val directive = trim().removePrefix("import ")
    if (directive == trim()) return false
    val path = directive.substringBefore(" as ")
    val alias = directive.substringAfter(" as ", missingDelimiterValue = "")
    val importedName = alias.ifEmpty { path.substringAfterLast('.') }
    return path == "org.jetbrains.compose.swing.modifier.SwingModifier" || importedName == "SwingModifier"
}

/**
 * Lints [source] with the factory rule [ruleId], resolving swing-ui types against the library classpath.
 */
internal fun lintFactoryRule(
    ruleId: String,
    source: String,
    allowCompilationErrors: Boolean = false,
): List<Finding> =
    ComposeSwingRuleLint.lint(
        ruleId,
        sourceWithLibrarySwingModifierImport(source),
        Config.empty,
        """
        package consumer

        interface SwingModifier {
            companion object : SwingModifier
        }
        """.trimIndent(),
        """
        package sample

        import java.awt.Container
        import org.jetbrains.compose.swing.layout.ParentDataModifier
        import org.jetbrains.compose.swing.layout.ParentProtocol
        import org.jetbrains.compose.swing.layout.parentProtocolOf
        import org.jetbrains.compose.swing.modifier.SwingModifier

        class Highlight : SwingModifier.Element

        class PadElement : SwingModifier.Element

        class Placement : ParentDataModifier {
            override val parentProtocol: ParentProtocol<*> = parentProtocolOf<Container>("placement")

            override fun modifyParentData(parentData: Any?): Any? = parentData
        }
        """.trimIndent(),
        """
        package sample.elements

        class Highlight : org.jetbrains.compose.swing.modifier.SwingModifier.Element
        """.trimIndent(),
        """
        package sample.modifier

        interface SwingModifier
        """.trimIndent(),
        allowCompilationErrors = allowCompilationErrors,
    )
