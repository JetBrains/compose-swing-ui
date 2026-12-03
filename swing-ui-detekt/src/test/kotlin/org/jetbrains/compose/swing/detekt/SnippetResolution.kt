// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
// This wrapper is the only caller of detekt's unchecked lint, and every test reaches it through the wrapper.
// Kotlin allows no annotation on an import, so the suppression is file-level and covers only that one import.
@file:Suppress("ForbiddenImport/tests")

package org.jetbrains.compose.swing.detekt

import com.intellij.psi.PsiErrorElement
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import dev.detekt.api.RuleName
import dev.detekt.test.FakeLanguageVersionSettings
import dev.detekt.test.utils.KotlinAnalysisApiEngine
import dev.detekt.test.utils.KotlinEnvironmentContainer
import dev.detekt.test.utils.createEnvironment
import org.intellij.lang.annotations.Language
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.config.LanguageVersionSettings
import org.jetbrains.kotlin.config.LanguageVersionSettingsImpl
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import java.nio.file.Path
import dev.detekt.test.lint as detektLint

/** Fails with each syntax error and each resolution error of the file, without generating code. */
internal fun KtFile.requireResolves() = requireResolves("Snippet")

private fun KtFile.requireResolves(name: String) {
    val file = this

    fun position(offset: Int): String {
        val line = file.text.take(offset).count { char -> char == '\n' } + 1
        val column = offset - file.text.lastIndexOf('\n', offset - 1)
        return "$line:$column"
    }
    val syntaxErrors =
        file.collectDescendantsOfType<PsiErrorElement>().map {
            "SYNTAX_ERROR: ${it.errorDescription} at ${position(it.textOffset)}"
        }
    val resolutionErrors =
        analyze(file) {
            file
                .collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                .filter { it.severity == KaSeverity.ERROR }
                .map { "${it.factoryName}: ${it.defaultMessage} at ${position(it.psi.textOffset)}" }
        }
    val errors = syntaxErrors + resolutionErrors
    check(errors.isEmpty()) { errors.joinToString("\n", "$name does not resolve:\n") }
}

/**
 * Compiles [code] and [dependencyCodes] without failing, then fails unless the primary file and each dependency file
 * resolve. The engine returns only the file of its `code` argument, so each dependency is compiled as the primary file
 * of its own run, with [code] and the other dependencies as its dependency files.
 */
private fun KotlinAnalysisApiEngine.compileChecked(
    code: String,
    dependencyCodes: List<String>,
    javaSourceRoots: List<Path>,
    jvmClasspathRoots: List<Path>,
    languageVersionSettings: LanguageVersionSettings,
): KtFile {
    fun compileSnippet(
        snippet: String,
        others: List<String>,
    ) = compile(
        code = snippet,
        dependencyCodes = others,
        javaSourceRoots = javaSourceRoots,
        jvmClasspathRoots = jvmClasspathRoots,
        languageVersionSettings = languageVersionSettings,
        allowCompilationErrors = true,
    )
    dependencyCodes.forEachIndexed { index, dependency ->
        val others = listOf(code) + dependencyCodes.filterIndexed { other, _ -> other != index }
        compileSnippet(dependency, others).requireResolves("Dependency snippet ${index + 1}")
    }
    return compileSnippet(code, dependencyCodes).also { it.requireResolves() }
}

/**
 * Compiles the snippet like `compile` and fails unless it and each of [dependencyCodes] resolve, or unless
 * [allowCompilationErrors].
 */
internal fun KotlinAnalysisApiEngine.compileResolved(
    @Language("kotlin") code: String,
    dependencyCodes: List<String> = emptyList(),
    jvmClasspathRoots: List<Path>,
    allowCompilationErrors: Boolean = false,
): KtFile =
    if (allowCompilationErrors) {
        compile(
            code = code,
            dependencyCodes = dependencyCodes,
            jvmClasspathRoots = jvmClasspathRoots,
            allowCompilationErrors = true,
        )
    } else {
        compileChecked(code, dependencyCodes, emptyList(), jvmClasspathRoots, LanguageVersionSettingsImpl.DEFAULT)
    }

/**
 * Lints with detekt's `lint` after failing unless the snippet and each of [dependencyContents] resolve, or unless
 * [allowCompilationErrors]. [dependencyContents] declare what the snippet refers to, such as a namesake in another
 * package; detekt's `lint` reads the snippet alone, so they serve the resolution check only.
 */
internal fun Rule.lint(
    @Language("kotlin") content: String,
    languageVersionSettings: LanguageVersionSettings = FakeLanguageVersionSettings(),
    allowCompilationErrors: Boolean = false,
    @Language("kotlin") vararg dependencyContents: String,
): List<Finding> {
    if (!allowCompilationErrors) {
        KotlinAnalysisApiEngine().use { engine ->
            engine.compileChecked(
                code = content,
                dependencyCodes = dependencyContents.toList(),
                javaSourceRoots = emptyList(),
                jvmClasspathRoots = createEnvironment().jvmClasspathRoots,
                languageVersionSettings = languageVersionSettings,
            )
        }
    }
    return detektLint(content, languageVersionSettings, compile = false)
}

/**
 * Lints the snippet with [dependencyContents] in scope and filters suppressed findings.
 * The rule visits the same file used to check resolution. Unless [allowCompilationErrors] is set, the snippet and
 * every dependency must resolve.
 */
internal fun <T> T.lintWithContext(
    environment: KotlinEnvironmentContainer,
    @Language("kotlin") content: String,
    @Language("kotlin") vararg dependencyContents: String,
    allowCompilationErrors: Boolean = false,
    languageVersionSettings: LanguageVersionSettings = LanguageVersionSettingsImpl.DEFAULT,
): List<Finding> where T : Rule, T : RequiresAnalysisApi =
    KotlinAnalysisApiEngine().use { engine ->
        val dependencyCodes = dependencyContents.toList()
        val ktFile =
            if (allowCompilationErrors) {
                engine.compile(
                    code = content,
                    dependencyCodes = dependencyCodes,
                    javaSourceRoots = environment.javaSourceRoots,
                    jvmClasspathRoots = environment.jvmClasspathRoots,
                    languageVersionSettings = languageVersionSettings,
                    allowCompilationErrors = true,
                )
            } else {
                engine.compileChecked(
                    code = content,
                    dependencyCodes = dependencyCodes,
                    javaSourceRoots = environment.javaSourceRoots,
                    jvmClasspathRoots = environment.jvmClasspathRoots,
                    languageVersionSettings = languageVersionSettings,
                )
            }
        visitFile(ktFile, languageVersionSettings).filterSuppressed(this)
    }

// Mirrors detekt-test's private filter for lintWithContext so the findings match.
private fun List<Finding>.filterSuppressed(rule: Rule): List<Finding> =
    filterNot { it.entity.ktElement.isSuppressedBy(rule.ruleName) }

private fun KtElement.isSuppressedBy(id: RuleName): Boolean {
    if (id.value == "ForbiddenSuppress") return false

    fun KtElement.allAnnotationEntries(): Sequence<KtAnnotationEntry> {
        val element = this
        return sequence {
            if (element is KtAnnotated) {
                yieldAll(element.annotationEntries)
            }

            element.getStrictParentOfType<KtAnnotated>()?.let { yieldAll(it.allAnnotationEntries()) }
        }
    }

    return allAnnotationEntries()
        .filter { it.typeReference?.text == "Suppress" }
        .flatMap { it.valueArguments }
        .mapNotNull { it.getArgumentExpression()?.text }
        .map { it.replace("\"", "") }
        .any { it == id.value }
}
