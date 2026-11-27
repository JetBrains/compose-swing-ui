// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.internal

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.compose.swing.rules.ComposeSwingRule
import org.jetbrains.compose.swing.rules.ComposeSwingRuleConfig
import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtVisitorVoid

/**
 * Reports a Kotlin file that does not start with a license header matching one of the configured templates.
 *
 * The header is the file's leading comment text: every comment before the package directive, the file
 * annotations or the first declaration, from the first comment to the last, blank lines and all. A
 * comment after any of those, or a KDoc, which documents the declaration that follows it, is not part of it.
 *
 * `licenseTemplates` lists regular expressions, each matched against the whole header with `.` also matching a
 * line break. The file passes when any template matches. The default template asks only for the word `Copyright`
 * in the header. An invalid regular expression makes the rule fail.
 *
 * A file with no leading comment, or one whose header matches no template, is reported once, at the start of the
 * file. Template matching uses the header text as the sole source for the year and author.
 */
internal object MissingLicenseHeader : ComposeSwingRule {
    override val id: String = "MissingLicenseHeader"
    override val description: String =
        "A file should start with a license header that matches one of the configured templates."
    override val severity: ComposeSwingRule.Severity = ComposeSwingRule.Severity.Info
    override val activeByDefault: Boolean = false
    override val requiresAnalysisApi: Boolean = false

    override fun createVisitor(
        reporter: ComposeSwingRuleReporter,
        config: ComposeSwingRuleConfig,
    ): KtVisitorVoid {
        val templates =
            config
                .valueOrDefault("licenseTemplates", listOf(""".*\bCopyright\b.*"""))
                .map { Regex(it, setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL)) }
        return object : KtVisitorVoid() {
            override fun visitKtFile(file: KtFile) {
                val header = file.leadingComments()
                if (header.isEmpty()) {
                    reporter.report(file, MISSING_HEADER_MESSAGE)
                } else if (templates.none { it.matches(header) }) {
                    reporter.report(file, UNRECOGNIZED_HEADER_MESSAGE)
                }
            }
        }
    }
}

private fun KtFile.leadingComments(): String {
    val header = StringBuilder()
    var pending = StringBuilder()
    var element: PsiElement? = findElementAt(0)
    while (element is PsiWhiteSpace || element is PsiComment) {
        if (element is PsiComment) {
            if (header.isNotEmpty()) header.append(pending)
            header.append(element.text)
            pending = StringBuilder()
        } else {
            pending.append(element.text)
        }
        element = PsiTreeUtil.nextLeaf(element)
    }
    return header.toString()
}

private const val MISSING_HEADER_MESSAGE =
    "This file has no license header. Without one, the file's terms are unclear to anyone who " +
        "copies it. Add a license header from the configured templates as the first lines " +
        "of the file."

private const val UNRECOGNIZED_HEADER_MESSAGE =
    "This file's leading comment is not one of the license headers the project accepts. " +
        "Anyone who copies the file reads terms the project did not choose. " +
        "Replace the comment with a license header that matches a configured template."
