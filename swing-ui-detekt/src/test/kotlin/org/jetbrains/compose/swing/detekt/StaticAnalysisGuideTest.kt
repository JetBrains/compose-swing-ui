// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import org.jetbrains.compose.swing.rules.ComposeSwingRuleSets
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StaticAnalysisGuideTest {
    private val ruleSets =
        ComposeSwingRuleSets.ruleSets
            .filterKeys { it != "compose-swing-internal" }
            .map { (ruleSetId, rules) -> ruleSetId to rules.map { it.id } }
    private val guide =
        File(assertNotNull(System.getProperty("staticAnalysisGuide"), "staticAnalysisGuide")).readLines()

    @Test
    fun `guide lists every rule under its rule-set ID in catalog order`() {
        val ruleSetId = Regex("""Rule-set ID `(.+)`\.""")
        val sections = mutableListOf<Pair<String, MutableList<String>>>()
        guide.forEach { line ->
            ruleSetId.matchEntire(line)?.let { sections += it.groupValues[1] to mutableListOf() }
            if (line.startsWith("### ")) sections.last().second += line.removePrefix("### ")
        }

        assertEquals(ruleSets, sections, "guide rule-set ids, rule ids and their order differ from the catalog")
    }

    @Test
    fun `guide fences are balanced and hold no table or Knit marker`() {
        assertEquals(emptyList(), fenceProblems(guide), "guide has a stray or unclosed code fence")
    }

    @Test
    fun `example imports belong in the shared Knit include`() {
        val sharedImports = guide.indexOf("<!--- INCLUDE .*")
        val end = guide.indices.first { it > sharedImports && guide[it] == "-->" }
        val misplaced =
            guide.filterIndexed { index, line ->
                line.trimStart().startsWith("import ") && index !in (sharedImports + 1) until end
            }
        assertEquals(emptyList(), misplaced, "move example imports to the shared Knit include")
    }

    @Test
    fun `a stray bare fence before a table is reported`() {
        assertEquals(
            listOf("line 3 opens inside a fence", "line 5 opens inside a fence"),
            fenceProblems(listOf("Text.", "```", "<table>", "More text.", "<!--- KNIT a.kt -->", "```")),
        )
        assertTrue(fenceProblems(listOf("```", "x", "```", "<table>")).isEmpty())
        assertEquals(listOf("fence opened at line 2 is never closed"), fenceProblems(listOf("Text.", "```kotlin")))
    }

    private fun fenceProblems(lines: List<String>): List<String> {
        val problems = mutableListOf<String>()
        var openedAt = 0
        lines.forEachIndexed { index, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                if (openedAt == 0) {
                    openedAt = index + 1
                } else if (trimmed == "```") {
                    openedAt = 0
                }
            } else if (openedAt != 0 && (line.startsWith("<table>") || line.startsWith("<!---"))) {
                problems += "line ${index + 1} opens inside a fence"
            }
        }
        if (openedAt != 0) problems += "fence opened at line $openedAt is never closed"
        return problems
    }
}
